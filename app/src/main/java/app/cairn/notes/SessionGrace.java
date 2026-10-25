package app.cairn.notes;

import android.app.KeyguardManager;
import android.content.*;
import android.os.*;
import java.util.Arrays;

/**
 * Keeps the vault key in memory for a short, user-adjustable window after authentication so
 * back-to-back autofills or quick app switches do not prompt again. Cleared at the deadline, on
 * screen-off, when the device is locked, and on any explicit or idle lock.
 */
final class SessionGrace {
  static final int DEFAULT_SECONDS = 45;
  static final int[] CHOICES = {0, 15, 30, 45, 60, 120};
  private static final String PREFS = "cairn_session";
  private static final String SECONDS = "grace_seconds";
  private static final Handler handler = new Handler(Looper.getMainLooper());
  private static final Runnable expire = SessionGrace::clear;
  private static byte[] key, salt;
  private static long deadline;
  private static BroadcastReceiver receiver;

  private SessionGrace() {}

  static int seconds(Context c) {
    return c.getApplicationContext()
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getInt(SECONDS, DEFAULT_SECONDS);
  }

  static void setSeconds(Context c, int seconds) {
    c.getApplicationContext()
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .edit()
        .putInt(SECONDS, seconds)
        .apply();
    clear();
  }

  static synchronized void remember(Context c, byte[] vaultKey, byte[] vaultSalt) {
    clear();
    int seconds = seconds(c);
    if (seconds <= 0 || vaultKey == null || vaultSalt == null) return;
    Context app = c.getApplicationContext();
    key = vaultKey.clone();
    salt = vaultSalt.clone();
    deadline = SystemClock.elapsedRealtime() + seconds * 1000L;
    if (receiver == null) {
      receiver =
          new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
              clear();
            }
          };
      IntentFilter off = new IntentFilter(Intent.ACTION_SCREEN_OFF);
      if (Build.VERSION.SDK_INT >= 33)
        app.registerReceiver(receiver, off, Context.RECEIVER_NOT_EXPORTED);
      else app.registerReceiver(receiver, off);
    }
    handler.postDelayed(expire, seconds * 1000L);
  }

  /** Returns {key, salt} copies while the grace window is open and the phone is unlocked. */
  static synchronized byte[][] take(Context c) {
    if (key == null) return null;
    KeyguardManager k = c.getSystemService(KeyguardManager.class);
    if (SystemClock.elapsedRealtime() >= deadline || k == null || k.isDeviceLocked()) {
      clear();
      return null;
    }
    return new byte[][] {key.clone(), salt.clone()};
  }

  static synchronized void clear() {
    handler.removeCallbacks(expire);
    if (key != null) Arrays.fill(key, (byte) 0);
    key = null;
    salt = null;
    deadline = 0;
  }
}
