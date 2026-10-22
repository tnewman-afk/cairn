package app.cairn.notes;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.Camera;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Camera frames are decoded in memory. No camera images are saved. */
@SuppressWarnings("deprecation")
public final class ScanActivity extends Activity implements TextureView.SurfaceTextureListener {
  private final QrTransfer.Collector collector = new QrTransfer.Collector();
  private final ExecutorService decoder = Executors.newSingleThreadExecutor();
  private final Handler handler = new Handler(Looper.getMainLooper());
  private TextureView preview;
  private TextView status;
  private ProgressBar progress;
  private Camera camera;
  private boolean decoding, completed, resumed;
  private int lifecycle;
  private long lastFrame;

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(null);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    if (Build.VERSION.SDK_INT >= 31) getWindow().setHideOverlayWindows(true);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(0xfff5f3ec);
    root.setPadding(24, 24, 24, 24);
    root.setFitsSystemWindows(true);
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          v.setPadding(
              24 + insets.getSystemWindowInsetLeft(),
              24 + insets.getSystemWindowInsetTop(),
              24 + insets.getSystemWindowInsetRight(),
              24 + insets.getSystemWindowInsetBottom());
          return insets.consumeSystemWindowInsets();
        });
    TextView title = new TextView(this);
    title.setText("Receive notebook");
    title.setTextSize(30);
    title.setTextColor(0xff222b25);
    title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
    root.addView(title);
    status = new TextView(this);
    status.setText("Point the camera at the first Cairn transfer code.");
    status.setTextSize(16);
    status.setTextColor(0xff686e65);
    status.setPadding(0, 18, 0, 24);
    root.addView(status);
    preview = new TextureView(this);
    preview.setSurfaceTextureListener(this);
    root.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
    progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    progress.setMax(1);
    root.addView(progress);
    TextView help = new TextView(this);
    help.setText(
        "Each code only needs to be scanned once. On the old phone, tap Next when the count"
            + " increases.");
    help.setTextColor(0xff686e65);
    help.setPadding(0, 18, 0, 18);
    root.addView(help);
    Button cancel = new Button(this);
    UiStyle.flatControl(cancel);
    cancel.setText("Cancel transfer");
    cancel.setAllCaps(false);
    cancel.setOnClickListener(v -> finish());
    root.addView(cancel);
    setContentView(root);
    new File(getNoBackupFilesDir(), "scan.pending").delete();
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
      requestPermissions(new String[] {Manifest.permission.CAMERA}, 1);
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {}

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    openCamera();
  }

  @Override
  protected void onPause() {
    resumed = false;
    lifecycle++;
    closeCamera();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    decoder.shutdownNow();
    handler.removeCallbacksAndMessages(null);
    collector.reset();
    super.onDestroy();
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
    super.onRequestPermissionsResult(code, permissions, grants);
    if (code == 1 && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED)
      openCamera();
    else
      status.setText(
          "Camera permission is needed to scan codes. You can cancel and open an encrypted backup"
              + " file instead.");
  }

  private void openCamera() {
    if (!resumed
        || completed
        || camera != null
        || !preview.isAvailable()
        || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
      return;
    try {
      int id = -1;
      Camera.CameraInfo info = new Camera.CameraInfo();
      for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
        Camera.getCameraInfo(i, info);
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
          id = i;
          break;
        }
      }
      if (id < 0) throw new IOException("No rear camera");
      camera = Camera.open(id);
      Camera.getCameraInfo(id, info);
      Camera.Parameters params = camera.getParameters();
      Camera.Size chosen =
          params.getSupportedPreviewSizes().stream()
              .filter(s -> s.width <= 1920 && s.height <= 1080)
              .min(Comparator.comparingInt(s -> Math.abs(s.width * s.height - 1280 * 720)))
              .orElse(params.getPreviewSize());
      params.setPreviewSize(chosen.width, chosen.height);
      params.setPreviewFormat(ImageFormat.NV21);
      if (params.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
        params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
      camera.setParameters(params);
      int degrees = getWindowManager().getDefaultDisplay().getRotation() * 90;
      camera.setDisplayOrientation((info.orientation - degrees + 360) % 360);
      // Centre-crop instead of stretching the preview. Decoder uses the full unrotated frame.
      float viewRatio = preview.getWidth() / (float) preview.getHeight();
      float cameraRatio = chosen.height / (float) chosen.width;
      Matrix transform = new Matrix();
      if (viewRatio > cameraRatio)
        transform.setScale(
            1, viewRatio / cameraRatio, preview.getWidth() / 2f, preview.getHeight() / 2f);
      else
        transform.setScale(
            cameraRatio / viewRatio, 1, preview.getWidth() / 2f, preview.getHeight() / 2f);
      preview.setTransform(transform);
      camera.setPreviewTexture(preview.getSurfaceTexture());
      camera.setPreviewCallback(
          (data, device) -> {
            if (decoding
                || completed
                || !resumed
                || SystemClock.elapsedRealtime() - lastFrame < 220) return;
            decoding = true;
            lastFrame = SystemClock.elapsedRealtime();
            final int ticket = lifecycle;
            Camera.Size size = device.getParameters().getPreviewSize();
            byte[] frame = data.clone();
            decoder.execute(
                () -> {
                  String value = null;
                  try {
                    PlanarYUVLuminanceSource source =
                        new PlanarYUVLuminanceSource(
                            frame, size.width, size.height, 0, 0, size.width, size.height, false);
                    MultiFormatReader reader = new MultiFormatReader();
                    Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
                    hints.put(
                        DecodeHintType.POSSIBLE_FORMATS,
                        Collections.singletonList(BarcodeFormat.QR_CODE));
                    hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
                    value =
                        reader
                            .decode(new BinaryBitmap(new HybridBinarizer(source)), hints)
                            .getText();
                  } catch (ReaderException ignored) {
                  } finally {
                    Arrays.fill(frame, (byte) 0);
                  }
                  String decoded = value;
                  handler.post(
                      () -> {
                        decoding = false;
                        if (resumed && !completed && ticket == lifecycle && decoded != null)
                          accept(decoded);
                      });
                });
          });
      camera.startPreview();
    } catch (Exception e) {
      closeCamera();
      status.setText(
          "Could not open the camera. Cancel and use an encrypted backup file, or reopen the"
              + " scanner.");
    }
  }

  private void accept(String value) {
    try {
      byte[] encrypted = collector.accept(value);
      progress.setMax(collector.total());
      progress.setProgress(collector.received());
      status.setText(
          "Scanned "
              + collector.received()
              + " of "
              + collector.total()
              + " codes. Advance the old phone to the next code.");
      if (encrypted != null) {
        File pending = new File(getNoBackupFilesDir(), "scan.pending");
        try (FileOutputStream out = new FileOutputStream(pending)) {
          out.write(encrypted);
          out.getFD().sync();
        }
        completed = true;
        closeCamera();
        setResult(RESULT_OK);
        finish();
      }
    } catch (IOException e) {
      status.setText(e.getMessage());
    }
  }

  private void closeCamera() {
    Camera current = camera;
    camera = null;
    if (current != null) {
      try {
        current.setPreviewCallback(null);
        current.stopPreview();
      } catch (RuntimeException ignored) {
        /* The OS may already have revoked the camera. */
      } finally {
        current.release();
      }
    }
  }

  public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
    openCamera();
  }

  public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {}

  public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
    closeCamera();
    return true;
  }

  public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
}
