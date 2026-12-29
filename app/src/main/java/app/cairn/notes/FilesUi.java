package app.cairn.notes;

import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Files on a record: adding, previewing, saving and removing. Previews are decrypted in memory;
 * nothing readable is written to storage unless the person saves a copy.
 */
final class FilesUi {
  private static final int PREVIEW_IMAGE = 60 * 1024 * 1024, PREVIEW_TEXT = 1024 * 1024;

  private final MainActivity h;
  private final PasswordSuite suite;
  private HandlerThread reader;
  private PdfRenderer pdf;
  private ParcelFileDescriptor pdfFile;
  private Bitmap picture;

  FilesUi(MainActivity h, PasswordSuite suite) {
    this.h = h;
    this.suite = suite;
  }

  static String extension(String name) {
    int dot = name.lastIndexOf('.');
    return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  static String kind(Note.Attachment a) {
    String e = extension(a.name), m = a.mime;
    if (m.startsWith("image/") || Arrays.asList("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif").contains(e))
      return "image";
    if (m.equals("application/pdf") || e.equals("pdf")) return "pdf";
    if (m.startsWith("text/")
        || Arrays.asList("txt", "md", "csv", "json", "xml", "log", "yml", "yaml", "ini", "conf", "pem", "pub").contains(e))
      return "text";
    return "other";
  }

  private static boolean present(MainActivity h, Note.Attachment a) {
    FileVault.Ref r = FileVault.ref(a);
    return r == null || h.files.has(r);
  }

  void section(LinearLayout page, Note n) {
    if (!n.attachments.isEmpty()) {
      h.sectionLabel(page, n.attachments.size() == 1 ? "1 FILE" : n.attachments.size() + " FILES");
      for (Note.Attachment a : n.attachments) row(page, n, a);
    }
    h.gap(page, 6);
    Button add = h.button("Add files", false, () -> suite.pickFiles(n.id));
    Symbols.leading(h, add, R.drawable.ic_attach, 19);
    page.addView(add, new LinearLayout.LayoutParams(-1, -2));
    h.gap(page, 8);
  }

  private void row(LinearLayout page, Note n, Note.Attachment a) {
    FileVault.Ref r = FileVault.ref(a);
    boolean here = present(h, a);
    String detail = FileVault.readable(FileVault.size(a));
    if (!here) {
      int got = h.files.received(r) * 100 / r.chunks();
      detail += got > 0 ? " · receiving, " + got + "%" : " · on your other device, waiting to sync";
    }
    LinearLayout row = h.actionRow(page, a.name, detail, () -> menu(n, a));
    int icon = kind(a).equals("image") ? R.drawable.ic_image : kind(a).equals("other") ? R.drawable.ic_attach : R.drawable.ic_document;
    row.addView(Symbols.badge(h, icon, Palette.tile(here ? "document" : "all")), 0);
  }

  private void menu(Note n, Note.Attachment a) {
    if (!present(h, a)) {
      new Sheet(h, a.name)
          .add(R.drawable.ic_sync, "Open sync", "This file arrives when your other device is connected", h::openSync)
          .danger(R.drawable.ic_trash, "Remove file", "Removes it from this record on all devices", () -> remove(n.id, a.id))
          .show();
      return;
    }
    Sheet sheet = new Sheet(h, a.name);
    if (!kind(a).equals("other")) sheet.add(R.drawable.ic_eye, "View", "Opens inside Cairn", () -> open(n.id + "/" + a.id));
    sheet
        .add(R.drawable.ic_export, "Save a copy", "Writes an unencrypted file where you choose", () -> export(n.id, a))
        .add(R.drawable.ic_edit, "Rename", "", () -> rename(n.id, a))
        .danger(R.drawable.ic_trash, "Remove file", "", () -> remove(n.id, a.id))
        .show();
  }

  void export(String id, Note.Attachment a) {
    h.verifyMaster("Save a readable copy", () -> suite.pickExport(id, a.id, a.name));
  }

  private void rename(String id, Note.Attachment a) {
    suite.askText("Rename file", "File name", a.name, name -> replace(id, a.id, name.replaceAll("[\\\\/\\p{Cntrl}]", "_")));
  }

  /** Stores a new name, or removes the file when {@code name} is null. */
  private boolean replace(String id, String file, String name) {
    Note n = suite.find(id);
    if (n == null) return false;
    Note c = n.copy();
    for (int i = 0; i < c.attachments.size(); i++) {
      Note.Attachment x = c.attachments.get(i);
      if (!x.id.equals(file)) continue;
      if (name == null) c.attachments.remove(i);
      else c.attachments.set(i, new Note.Attachment(x.id, name.substring(0, Math.min(240, name.length())), x.mime, x.data));
      break;
    }
    c.modified = System.currentTimeMillis();
    if (!suite.storeCandidate(c)) {
      suite.saveFailed();
      return false;
    }
    suite.open(id);
    return true;
  }

  private void remove(String id, String file) {
    Note n = suite.find(id);
    if (n == null) return;
    Note.Attachment gone = null;
    for (Note.Attachment a : n.attachments)
      if (a.id.equals(file)) gone = new Note.Attachment(a.id, a.name, a.mime, a.data.clone());
    if (gone == null || !replace(id, file, null)) return;
    Note.Attachment kept = gone;
    Feedback.tick(h.windowRoot);
    // The stored file itself is only deleted after the next unlock, so Undo always works.
    h.feedback.show(
        "File removed",
        "Undo",
        () -> {
          Note now = suite.find(id);
          if (now == null) return;
          Note c = now.copy();
          c.attachments.add(kept);
          c.modified = System.currentTimeMillis();
          if (suite.storeCandidate(c)) suite.open(id);
        });
  }

  // Adding

  private static final class Source {
    final Uri uri;
    final String name, mime;
    final long size;

    Source(Uri uri, String name, String mime, long size) {
      this.uri = uri;
      this.name = name;
      this.mime = mime;
      this.size = size;
    }
  }

  private Source describe(Uri uri) {
    String name = null, mime = null;
    long size = 0;
    try (Cursor c =
        h.getContentResolver()
            .query(uri, new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
      if (c != null && c.moveToFirst()) {
        name = c.getString(0);
        if (!c.isNull(1)) size = Math.max(0, c.getLong(1));
      }
      mime = h.getContentResolver().getType(uri);
    } catch (RuntimeException ignored) {
      // The provider may not describe its files. The contents still count.
    }
    if (name == null || name.trim().isEmpty()) name = "file";
    name = name.replaceAll("[\\\\/\\p{Cntrl}]", "_");
    return new Source(
        uri, name.substring(0, Math.min(240, name.length())), mime == null ? "" : mime.substring(0, Math.min(240, mime.length())), size);
  }

  void add(String id, List<Uri> uris) {
    Note n = suite.find(id);
    if (n == null || n.trashedAt != 0) {
      h.notice("Could not add files", "This item is no longer available.");
      return;
    }
    if (n.attachments.size() + uris.size() > NoteCodec.MAX_ATTACHMENTS) {
      h.notice("Too many files", "An item can hold up to " + NoteCodec.MAX_ATTACHMENTS + " files.");
      return;
    }
    List<Source> sources = new ArrayList<>();
    long total = 0;
    for (Uri uri : uris) {
      Source s = describe(uri);
      sources.add(s);
      total += s.size;
      if (s.size > FileVault.MAX_SIZE) {
        h.notice("File is too large", s.name + " is larger than 16 GB.");
        return;
      }
    }
    if (total > h.files.freeSpace() - 32L * 1024 * 1024) {
      h.notice(
          "Not enough space",
          "Cairn keeps its own encrypted copy, so this needs "
              + FileVault.readable(total)
              + " free on this phone. "
              + FileVault.readable(Math.max(0, h.files.freeSpace()))
              + " is available.");
      return;
    }
    List<Note.Attachment> made = Collections.synchronizedList(new ArrayList<>());
    h.tasks.run(
        sources.size() == 1 ? "Encrypting " + sources.get(0).name : "Encrypting " + sources.size() + " files",
        total,
        progress -> {
          long before = 0;
          try {
            for (Source s : sources) {
              long base = before;
              try (InputStream in = h.getContentResolver().openInputStream(s.uri)) {
                if (in == null) throw new FileNotFoundException(s.name);
                FileVault.Ref r = h.files.add(in, done -> progress.accept(base + done));
                made.add(FileVault.attachment(r, s.name, s.mime));
                before += r.size;
              }
            }
          } catch (Exception e) {
            for (Note.Attachment a : made) h.files.delete(a.id);
            throw e;
          }
        },
        () -> {
          Note now = suite.find(id);
          if (now == null) return;
          Note c = now.copy();
          c.attachments.addAll(made);
          c.modified = System.currentTimeMillis();
          if (!suite.storeCandidate(c)) {
            for (Note.Attachment a : made) h.files.delete(a.id);
            suite.saveFailed();
            return;
          }
          suite.open(id);
          Feedback.confirm(h.windowRoot);
          h.feedback.show(made.size() == 1 ? made.get(0).name + " added" : made.size() + " files added", null, null);
        },
        e -> {
          Feedback.reject(h.windowRoot);
          h.notice("Files not added", FileTasks.explain(e) + " Nothing was changed.");
        });
  }

  void save(String id, String file, Uri to) {
    Note n = suite.find(id);
    Note.Attachment found = null;
    if (n != null) for (Note.Attachment a : n.attachments) if (a.id.equals(file)) found = a;
    if (found == null) {
      h.notice("Could not save", "This file is no longer in the vault.");
      return;
    }
    FileVault.Ref r = FileVault.ref(found);
    byte[] small = r == null ? found.data.clone() : null;
    h.tasks.run(
        "Saving " + found.name,
        FileVault.size(found),
        progress -> {
          try (OutputStream out = h.getContentResolver().openOutputStream(to, "wt")) {
            if (out == null) throw new IOException("Destination unavailable");
            if (r != null) h.files.export(r, out, progress);
            else out.write(small);
          }
        },
        () -> {
          suite.open(id);
          Feedback.confirm(h.windowRoot);
          h.feedback.show("Saved. That copy is not encrypted.", null, null);
        },
        e ->
            h.notice(
                "File not saved",
                FileTasks.explain(e) + " The destination may contain an incomplete file."));
  }

  // Previews

  /** Closes whatever the last preview held. */
  void close() {
    if (pdf != null) pdf.close();
    pdf = null;
    if (pdfFile != null)
      try {
        pdfFile.close();
      } catch (IOException ignored) {
        // Already closed by the renderer.
      }
    pdfFile = null;
    if (reader != null) reader.quitSafely();
    reader = null;
    if (picture != null) picture.recycle();
    picture = null;
  }

  /** {@code address} is a record ID and a file ID, separated by a slash. */
  void open(String address) {
    String[] ids = address.split("/", 2);
    Note n = suite.find(ids[0]);
    Note.Attachment found = null;
    if (n != null && ids.length == 2)
      for (Note.Attachment a : n.attachments) if (a.id.equals(ids[1])) found = a;
    if (found == null || !present(h, found)) {
      suite.show();
      return;
    }
    Note.Attachment a = found;
    h.visit("file", address);
    h.managerMode();
    h.startPage();
    h.pageHeading(h.root, a.name);
    TextView about = h.text(FileVault.readable(FileVault.size(a)) + " · " + suite.displayName(n), 13, Palette.MUTED);
    h.root.addView(about);
    h.gap(h.root, 10);
    FrameLayout stage = new FrameLayout(h);
    stage.setBackground(h.shape(Palette.WHITE, 0, 16));
    h.root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
    TextView wait = h.text("Decrypting…", 15, Palette.MUTED);
    stage.addView(wait, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
    h.gap(h.root, 10);
    LinearLayout foot = h.row();
    h.root.addView(foot);
    foot.addView(new View(h), new LinearLayout.LayoutParams(0, 1, 1));
    foot.addView(h.compact("Save a copy", () -> export(n.id, a)));
    FileTasks.Failed failed =
        e -> {
          stage.removeAllViews();
          TextView t = h.text("This file cannot be shown here. You can still save a copy.", 15, Palette.MUTED);
          t.setGravity(Gravity.CENTER);
          t.setPadding(h.dp(24), 0, h.dp(24), 0);
          stage.addView(t, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        };
    switch (kind(a)) {
      case "image": image(stage, a, failed); break;
      case "pdf": pdf(stage, foot, a, failed); break;
      default: text(stage, a, failed);
    }
  }

  private byte[] contents(Note.Attachment a, int max) throws IOException {
    FileVault.Ref r = FileVault.ref(a);
    return r == null ? a.data.clone() : h.files.contents(r, max);
  }

  private void image(FrameLayout stage, Note.Attachment a, FileTasks.Failed failed) {
    Bitmap[] out = {null};
    h.tasks.run(
        "Opening picture",
        0,
        progress -> {
          byte[] b = contents(a, PREVIEW_IMAGE);
          try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(b, 0, b.length, o);
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 3000) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            Bitmap raw = BitmapFactory.decodeByteArray(b, 0, b.length, o);
            if (raw == null) throw new IOException("Not a picture");
            int turn = 0;
            try {
              switch (new android.media.ExifInterface(new ByteArrayInputStream(b)).getAttributeInt("Orientation", 1)) {
                case 3: turn = 180; break;
                case 6: turn = 90; break;
                case 8: turn = 270; break;
                default:
              }
            } catch (IOException ignored) {
              // No orientation to read.
            }
            if (turn != 0) {
              Matrix m = new Matrix();
              m.postRotate(turn);
              Bitmap turned = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), m, true);
              if (turned != raw) raw.recycle();
              raw = turned;
            }
            out[0] = raw;
          } finally {
            Arrays.fill(b, (byte) 0);
          }
        },
        () -> {
          picture = out[0];
          stage.removeAllViews();
          ZoomImage view = new ZoomImage(h);
          view.setImageBitmap(picture);
          view.setContentDescription(a.name + ". Double tap to zoom");
          stage.addView(view, new FrameLayout.LayoutParams(-1, -1));
        },
        failed);
  }

  private void text(FrameLayout stage, Note.Attachment a, FileTasks.Failed failed) {
    String[] out = {null};
    h.tasks.run(
        "Opening file",
        0,
        progress -> {
          byte[] b = contents(a, PREVIEW_TEXT);
          out[0] = new String(b, StandardCharsets.UTF_8);
          Arrays.fill(b, (byte) 0);
        },
        () -> {
          stage.removeAllViews();
          ScrollView scroll = UiStyle.scrollArea(new ScrollView(h));
          TextView view = h.noteDisplay(out[0]);
          view.setTypeface(Typeface.MONOSPACE);
          view.setTextSize(13);
          view.setPadding(h.dp(16), h.dp(14), h.dp(16), h.dp(14));
          scroll.addView(view);
          stage.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        },
        failed);
  }

  /** Serves decrypted parts of a file on request, so a PDF never touches storage unencrypted. */
  private final class Decrypted extends ProxyFileDescriptorCallback {
    final Note.Attachment a;
    final FileVault.Ref r;
    int index = -1;
    byte[] chunk = new byte[0];

    Decrypted(Note.Attachment a) {
      this.a = a;
      r = FileVault.ref(a);
    }

    @Override
    public long onGetSize() {
      return FileVault.size(a);
    }

    @Override
    public int onRead(long offset, int size, byte[] data) throws ErrnoException {
      int done = 0;
      try {
        while (done < size && offset + done < onGetSize()) {
          long at = offset + done;
          byte[] from = a.data;
          int start = (int) at;
          if (r != null) {
            int want = (int) (at / FileVault.CHUNK);
            if (want != index) {
              Arrays.fill(chunk, (byte) 0);
              chunk = h.files.chunk(r, want);
              index = want;
            }
            from = chunk;
            start = (int) (at % FileVault.CHUNK);
          }
          int n = Math.min(size - done, from.length - start);
          System.arraycopy(from, start, data, done, n);
          done += n;
        }
        return done;
      } catch (IOException e) {
        throw new ErrnoException("read", OsConstants.EIO);
      }
    }

    @Override
    public void onRelease() {
      Arrays.fill(chunk, (byte) 0);
    }
  }

  private void pdf(FrameLayout stage, LinearLayout foot, Note.Attachment a, FileTasks.Failed failed) {
    reader = new HandlerThread("cairn-pdf");
    reader.start();
    Handler serving = new Handler(reader.getLooper());
    h.tasks.run(
        "Opening PDF",
        0,
        progress -> {
          pdfFile =
              h.getSystemService(StorageManager.class)
                  .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, new Decrypted(a), serving);
          pdf = new PdfRenderer(pdfFile);
        },
        () -> {
          stage.removeAllViews();
          ZoomImage view = new ZoomImage(h);
          stage.addView(view, new FrameLayout.LayoutParams(-1, -1));
          int[] page = {0};
          TextView count = h.text("", 14, Palette.MUTED);
          Runnable show =
              () -> {
                if (pdf == null) return;
                PdfRenderer.Page p = pdf.openPage(page[0]);
                int width = Math.min(2000, Math.max(900, stage.getWidth() * 3 / 2));
                Bitmap b = Bitmap.createBitmap(width, Math.max(1, Math.min(6000, width * p.getHeight() / p.getWidth())), Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);
                p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                p.close();
                Bitmap old = picture;
                picture = b;
                view.setImageBitmap(b);
                if (old != null) old.recycle();
                String at = "Page " + (page[0] + 1) + " of " + pdf.getPageCount();
                count.setText(at);
                view.setContentDescription(a.name + ", " + at);
              };
          int pages = pdf.getPageCount();
          if (pages > 1) {
            foot.addView(h.compact("Previous", () -> {
              page[0] = (page[0] + pages - 1) % pages;
              show.run();
            }), 0);
            foot.addView(new View(h), 1, new LinearLayout.LayoutParams(h.dp(8), 1));
            foot.addView(h.compact("Next", () -> {
              page[0] = (page[0] + 1) % pages;
              show.run();
            }), 2);
          }
          about(foot, count);
          stage.post(show);
        },
        failed);
  }

  private void about(LinearLayout foot, TextView count) {
    count.setPadding(h.dp(10), 0, 0, 0);
    count.setMaxLines(1);
    count.setEllipsize(TextUtils.TruncateAt.END);
    foot.addView(count, Math.max(0, foot.getChildCount() - 2));
  }

  /** Fits a picture to the space, with pinch, drag and double-tap zoom. */
  private static final class ZoomImage extends ImageView {
    private final ScaleGestureDetector pinch;
    private final GestureDetector touch;
    private float zoom = 1, x, y;

    ZoomImage(MainActivity h) {
      super(h);
      setScaleType(ScaleType.MATRIX);
      pinch =
          new ScaleGestureDetector(
              h,
              new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector d) {
                  zoom(zoom * d.getScaleFactor());
                  return true;
                }
              });
      touch =
          new GestureDetector(
              h,
              new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDown(MotionEvent e) {
                  return true;
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                  zoom(zoom > 1 ? 1 : 2.5f);
                  return true;
                }

                @Override
                public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                  x -= dx;
                  y -= dy;
                  place();
                  return true;
                }
              });
    }

    private void zoom(float to) {
      zoom = Math.max(1, Math.min(6, to));
      place();
    }

    private void place() {
      if (getDrawable() == null || getWidth() == 0) return;
      float w = getDrawable().getIntrinsicWidth(), height = getDrawable().getIntrinsicHeight();
      float scale = Math.min(getWidth() / w, getHeight() / height) * zoom;
      float spareX = Math.max(0, (w * scale - getWidth()) / 2), spareY = Math.max(0, (height * scale - getHeight()) / 2);
      x = Math.max(-spareX, Math.min(spareX, x));
      y = Math.max(-spareY, Math.min(spareY, y));
      Matrix m = new Matrix();
      m.setScale(scale, scale);
      m.postTranslate((getWidth() - w * scale) / 2 + x, (getHeight() - height * scale) / 2 + y);
      setImageMatrix(m);
    }

    @Override
    public void setImageBitmap(Bitmap b) {
      super.setImageBitmap(b);
      zoom = 1;
      x = y = 0;
      place();
    }

    @Override
    protected void onSizeChanged(int w, int height, int oldW, int oldH) {
      super.onSizeChanged(w, height, oldW, oldH);
      place();
    }

    @Override
    public boolean performClick() {
      return super.performClick();
    }

    @Override
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    public boolean onTouchEvent(MotionEvent e) {
      pinch.onTouchEvent(e);
      touch.onTouchEvent(e);
      return true;
    }
  }
}
