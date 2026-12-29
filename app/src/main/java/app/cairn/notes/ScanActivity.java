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

/**
 * Scans Cairn transfer codes, or the setup QR codes that sites show for login codes. Camera frames
 * are decoded in memory and never saved.
 */
@SuppressWarnings("deprecation")
public final class ScanActivity extends Activity implements TextureView.SurfaceTextureListener {
  /** Pass as a boolean extra to scan login-code setup codes. */
  static final String LOGIN_CODES = "login_codes";

  /** What was scanned, handed over in memory: setup codes are secrets and stay out of intents. */
  private static List<OtpAuth.Account> scanned;
  private static int skipped;

  static synchronized List<OtpAuth.Account> take() {
    List<OtpAuth.Account> out = scanned;
    scanned = null;
    return out;
  }

  static synchronized int skipped() {
    return skipped;
  }

  static synchronized void hand(List<OtpAuth.Account> accounts, int notSupported) {
    scanned = accounts;
    skipped = notSupported;
  }

  private boolean loginCodes, torch;
  private ImageButton light;
  private View finder;
  /** Parts of a Google Authenticator export that has several codes, by position. */
  private final Map<Integer, OtpAuth.Migration> parts = new TreeMap<>();
  private String lastRejected = "";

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
    Palette.apply(this);
    super.onCreate(null);
    Palette.window(this);
    loginCodes = getIntent().getBooleanExtra(LOGIN_CODES, false);
    take();
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    if (Build.VERSION.SDK_INT >= 31) getWindow().setHideOverlayWindows(true);
    float d = getResources().getDisplayMetrics().density;
    int edge = (int) (20 * d), small = (int) (12 * d);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Palette.PAPER);
    root.setPadding(edge, edge, edge, edge);
    root.setFitsSystemWindows(true);
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          v.setPadding(
              edge + insets.getSystemWindowInsetLeft(),
              small + insets.getSystemWindowInsetTop(),
              edge + insets.getSystemWindowInsetRight(),
              small + insets.getSystemWindowInsetBottom());
          return insets.consumeSystemWindowInsets();
        });
    TextView title = new TextView(this);
    title.setText(loginCodes ? "Scan QR code" : "Receive notebook");
    title.setTextSize(28);
    title.setTextColor(Palette.INK);
    title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
    if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
    root.addView(title);
    status = new TextView(this);
    status.setText(
        loginCodes
            ? "Point the camera at the QR code the site shows when you turn on two-step login."
            : "Point the camera at the first Cairn transfer code.");
    status.setTextSize(16);
    status.setTextColor(Palette.MUTED);
    status.setPadding(0, small / 2, 0, small);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    root.addView(status);
    FrameLayout frame = new FrameLayout(this);
    frame.setClipToOutline(true);
    frame.setOutlineProvider(
        new ViewOutlineProvider() {
          public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 24 * d);
          }
        });
    preview = new TextureView(this);
    preview.setSurfaceTextureListener(this);
    frame.addView(preview, new FrameLayout.LayoutParams(-1, -1));
    finder = new Finder(this);
    frame.addView(finder, new FrameLayout.LayoutParams(-1, -1));
    light = new ImageButton(this);
    light.setImageResource(R.drawable.ic_flash);
    light.setColorFilter(0xffffffff);
    light.setContentDescription("Turn on light");
    android.graphics.drawable.GradientDrawable round = new android.graphics.drawable.GradientDrawable();
    round.setColor(0x88000000);
    round.setCornerRadius(24 * d);
    light.setBackground(round);
    light.setVisibility(View.GONE);
    light.setOnClickListener(v -> setTorch(!torch));
    FrameLayout.LayoutParams corner =
        new FrameLayout.LayoutParams((int) (48 * d), (int) (48 * d), Gravity.BOTTOM | Gravity.END);
    corner.setMargins(0, 0, small, small);
    frame.addView(light, corner);
    root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
    progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    progress.setMax(1);
    progress.setVisibility(loginCodes ? View.GONE : View.VISIBLE);
    progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Palette.GREEN));
    root.addView(progress);
    TextView help = new TextView(this);
    help.setText(
        loginCodes
            ? "Moving from Google Authenticator? Choose Transfer accounts > Export there and scan"
                + " the codes it shows."
            : "Each code only needs to be scanned once. On the old phone, tap Next when the count"
                + " increases.");
    help.setTextColor(Palette.MUTED);
    help.setPadding(0, small, 0, small);
    root.addView(help);
    Button cancel = new Button(this);
    UiStyle.flatControl(cancel);
    cancel.setText(loginCodes ? "Cancel" : "Cancel transfer");
    cancel.setTextColor(Palette.GREEN);
    cancel.setAllCaps(false);
    android.graphics.drawable.GradientDrawable plain = new android.graphics.drawable.GradientDrawable();
    plain.setCornerRadius(14 * d);
    plain.setStroke((int) d, Palette.LINE);
    cancel.setBackground(plain);
    cancel.setMinHeight((int) (52 * d));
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
          loginCodes
              ? "Camera permission is needed to scan. You can cancel and type the setup key or choose"
                  + " a screenshot instead."
              : "Camera permission is needed to scan codes. You can cancel and open an encrypted backup"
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
      List<String> modes = params.getSupportedFlashModes();
      light.setVisibility(
          modes != null && modes.contains(Camera.Parameters.FLASH_MODE_TORCH) ? View.VISIBLE : View.GONE);
    } catch (Exception e) {
      closeCamera();
      status.setText(
          loginCodes
              ? "Could not open the camera. Cancel and type the setup key instead."
              : "Could not open the camera. Cancel and use an encrypted backup file, or reopen the"
                  + " scanner.");
    }
  }

  private void setTorch(boolean on) {
    if (camera == null) return;
    try {
      Camera.Parameters p = camera.getParameters();
      p.setFlashMode(on ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
      camera.setParameters(p);
      torch = on;
      light.setContentDescription(on ? "Turn off light" : "Turn on light");
      light.setColorFilter(on ? 0xffffd978 : 0xffffffff);
    } catch (RuntimeException unsupported) {
      light.setVisibility(View.GONE);
    }
  }

  private void acceptLoginCode(String value) {
    try {
      List<OtpAuth.Account> found = new ArrayList<>();
      int unsupported = 0;
      if (OtpAuth.isMigration(value)) {
        OtpAuth.Migration m = OtpAuth.migration(value);
        if (!parts.isEmpty() && parts.values().iterator().next().batchId != m.batchId) parts.clear();
        if (parts.put(m.batchIndex, m) == null) Feedback.confirm(finder);
        if (parts.size() < m.batchSize) {
          status.setText(
              "Scanned " + parts.size() + " of " + m.batchSize
                  + ". Show the next code on the other phone.");
          return;
        }
        for (OtpAuth.Migration part : parts.values()) {
          found.addAll(part.accounts);
          unsupported += part.skipped;
        }
      } else if (OtpAuth.isAddress(value)) found.add(OtpAuth.parse(value));
      else throw new IllegalArgumentException("That QR code is not for login codes. Look for one on the site's two-step login page.");
      completed = true;
      Feedback.confirm(finder);
      hand(found, unsupported);
      closeCamera();
      setResult(RESULT_OK);
      finish();
    } catch (IllegalArgumentException e) {
      status.setText(e.getMessage());
      if (!value.equals(lastRejected)) Feedback.reject(finder);
      lastRejected = value;
    }
  }

  /** Decodes a QR code in a picture, for screenshots and saved images. Null when there is none. */
  static String decode(Bitmap picture) {
    int w = picture.getWidth(), height = picture.getHeight();
    int[] pixels = new int[w * height];
    picture.getPixels(pixels, 0, w, 0, 0, w, height);
    // Transparent pictures usually expect a white page behind them.
    for (int i = 0; i < pixels.length; i++) if (pixels[i] >>> 24 < 128) pixels[i] = 0xffffffff;
    LuminanceSource source = new RGBLuminanceSource(w, height, pixels);
    Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
    hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
    hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
    try {
      for (LuminanceSource s : new LuminanceSource[] {source, source.invert()})
        for (Binarizer b : new Binarizer[] {new HybridBinarizer(s), new com.google.zxing.common.GlobalHistogramBinarizer(s)})
          try {
            return new MultiFormatReader().decode(new BinaryBitmap(b), hints).getText();
          } catch (ReaderException next) {
            // Try the next reading of the same picture.
          }
      return null;
    } finally {
      Arrays.fill(pixels, 0);
    }
  }

  /** Corner marks that show where to hold the code. */
  private static final class Finder extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    Finder(Activity a) {
      super(a);
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeCap(Paint.Cap.ROUND);
      paint.setColor(0xffffffff);
    }

    @Override
    protected void onDraw(Canvas c) {
      float d = getResources().getDisplayMetrics().density;
      float side = Math.min(getWidth(), getHeight()) * .72f, x = (getWidth() - side) / 2, y = (getHeight() - side) / 2;
      float arm = side * .14f, r = 18 * d;
      paint.setStrokeWidth(4 * d);
      for (int i = 0; i < 4; i++) {
        c.save();
        c.rotate(90 * i, getWidth() / 2f, getHeight() / 2f);
        Path p = new Path();
        p.moveTo(x, y + r + arm);
        p.lineTo(x, y + r);
        p.quadTo(x, y, x + r, y);
        p.lineTo(x + r + arm, y);
        c.drawPath(p, paint);
        c.restore();
      }
    }
  }

  private void accept(String value) {
    if (loginCodes) {
      acceptLoginCode(value);
      return;
    }
    try {
      int before = collector.received();
      byte[] encrypted = collector.accept(value);
      if (collector.received() > before) Feedback.confirm(finder);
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
    torch = false;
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
