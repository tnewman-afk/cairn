package app.cairn.notes;

import android.os.*;
import java.util.UUID;

/**
 * A login typed into another app. It waits in memory for the save screen and is never put in an
 * intent, which would pass through other processes.
 */
final class CapturedLogin {
  static final long WAIT_MS = 120_000;

  final String packageName, signer, host, username, password;

  private static CapturedLogin waiting;
  private static String ticket;

  CapturedLogin(String packageName, String signer, String host, String username, String password) {
    this.packageName = packageName;
    this.signer = signer;
    this.host = host;
    this.username = username;
    this.password = password;
  }

  /** Holds one login and returns the single-use ticket that collects it. */
  static synchronized String offer(CapturedLogin login) {
    String mine = UUID.randomUUID().toString();
    waiting = login;
    ticket = mine;
    new Handler(Looper.getMainLooper()).postDelayed(() -> take(mine), WAIT_MS);
    return mine;
  }

  static synchronized CapturedLogin take(String wanted) {
    if (wanted == null || !wanted.equals(ticket)) return null;
    CapturedLogin login = waiting;
    waiting = null;
    ticket = null;
    return login;
  }
}
