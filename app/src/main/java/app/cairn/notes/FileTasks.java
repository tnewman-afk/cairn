package app.cairn.notes;

import android.app.AlertDialog;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;
import java.util.concurrent.*;
import java.util.function.LongConsumer;

/** Long file work off the interface thread, with progress, Cancel and nothing left half done. */
final class FileTasks {
  interface Work {
    void run(LongConsumer progress) throws Exception;
  }

  interface Failed {
    void show(Exception problem);
  }

  private final MainActivity h;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private Future<?> running;
  private int ticket;

  FileTasks(MainActivity h) {
    this.h = h;
  }

  boolean busy() {
    return running != null;
  }

  /** Stops the current work. It cleans up after itself. Called when the vault locks. */
  void cancel() {
    ticket++;
    if (running != null) running.cancel(true);
    running = null;
    h.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  void destroy() {
    cancel();
    worker.shutdownNow();
  }

  /** Runs before any file work asked for later. */
  void first(Runnable housekeeping) {
    worker.execute(housekeeping);
  }

  /** {@code total} is the expected number of bytes, or 0 when it is not known. */
  void run(String title, long total, Work work, Runnable done, Failed failed) {
    cancel();
    int mine = ticket;
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), h.dp(14), h.dp(24), h.dp(4));
    ProgressBar bar = new ProgressBar(h, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(1000);
    bar.setIndeterminate(true);
    bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Palette.GREEN));
    bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Palette.GREEN));
    TextView amount = h.text("Starting…", 14, Palette.MUTED);
    panel.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    h.gap(panel, 8);
    panel.addView(amount);
    AlertDialog dialog =
        new AlertDialog.Builder(h)
            .setTitle(title)
            .setView(panel)
            .setCancelable(false)
            .setNegativeButton("Cancel", (d, w) -> cancel())
            .create();
    // Quick work finishes without a dialog flashing past.
    main.postDelayed(
        () -> {
          if (mine == ticket && running != null) h.secureDialog(dialog);
        },
        350);
    h.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    long[] shown = {0};
    LongConsumer progress =
        bytes -> {
          long now = SystemClock.elapsedRealtime();
          if (now - shown[0] < 90) return;
          shown[0] = now;
          main.post(
              () -> {
                if (mine != ticket) return;
                h.stayAwake();
                if (total > 0) {
                  bar.setIndeterminate(false);
                  bar.setProgress((int) Math.min(1000, bytes * 1000 / total));
                  amount.setText(FileVault.readable(bytes) + " of " + FileVault.readable(total));
                } else amount.setText(FileVault.readable(bytes));
              });
        };
    running =
        worker.submit(
            () -> {
              Exception problem = null;
              try {
                work.run(progress);
              } catch (Exception e) {
                problem = e;
              }
              Exception result = problem;
              main.post(
                  () -> {
                    if (mine != ticket) return;
                    running = null;
                    ticket++;
                    h.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    if (dialog.isShowing()) dialog.dismiss();
                    if (result == null) done.run();
                    else failed.show(result);
                  });
            });
  }

  /** A plain explanation of what went wrong. */
  static String explain(Exception e) {
    String m = String.valueOf(e.getMessage());
    if (m.contains("ENOSPC") || m.contains("No space")) return "There is not enough free space.";
    if (e instanceof java.io.FileNotFoundException || e instanceof SecurityException)
      return "The file could not be opened. It may have been moved or deleted.";
    return e.getMessage() == null || m.length() > 120 ? "Please try again." : m + ".";
  }
}
