package app.cairn.notes;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.credentials.CredentialManager;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.autofill.AutofillManager;
import java.util.function.BooleanSupplier;

/** Read only Cairn's own registrations. A failed query is not a negative answer. */
@androidx.annotation.RequiresApi(34)
final class ProviderSetup {
  enum State {
    ON("On"), OFF("Off"), UNKNOWN("Couldn’t check");
    final String label;
    State(String label) { this.label = label; }
  }

  static State check(BooleanSupplier query) {
    try {
      return query.getAsBoolean() ? State.ON : State.OFF;
    } catch (RuntimeException unavailable) {
      return State.UNKNOWN;
    }
  }

  static State passkeys(Context context) {
    return check(() -> context.getSystemService(CredentialManager.class)
        .isEnabledCredentialProviderService(new ComponentName(context, CairnProvider.class)));
  }

  static State autofill(Context context) {
    return check(() -> context.getSystemService(AutofillManager.class).hasEnabledAutofillServices());
  }

  static Intent settings(Context context) {
    return new Intent(Settings.ACTION_CREDENTIAL_PROVIDER,
        Uri.fromParts("package", context.getPackageName(), null));
  }

  static String advice(State keys, State fill, boolean returned) {
    if (keys == State.ON)
      return "Android has enabled Cairn for passkeys. If another manager opens, check whether the request reaches Cairn.";
    if (keys == State.UNKNOWN)
      return "Android didn’t return a passkey status. Try checking again, or search phone settings for Passkeys.";
    if (returned)
      return "Android still reports passkeys off. If only autofill appears in settings, this phone may limit which apps can save passkeys.";
    return fill == State.ON
        ? "Cairn can fill passwords. Android hasn’t enabled it to save or use passkeys."
        : "Choose Cairn in Android’s provider settings. If it’s already selected, look under Additional services.";
  }

  // Deliberately opt-in and process-local. No request data, origin, caller or account is retained.
  enum Stage { IDLE, WAITING, OFFERED, CHOSEN, MISSED }
  static final class Probe {
    private long until;
    private Stage status = Stage.IDLE;

    synchronized void begin(long now) {
      until = now + 120_000;
      status = Stage.WAITING;
    }

    synchronized void stop() {
      until = 0;
      status = Stage.IDLE;
    }

    synchronized Stage stage(long now) {
      if (now >= until + 120_000) stop();
      else if (status == Stage.WAITING && now >= until) status = Stage.MISSED;
      return status;
    }

    synchronized void event(Stage event, long now) {
      if (now >= until) return;
      if (status == Stage.WAITING && event == Stage.OFFERED) status = Stage.OFFERED;
      if (status == Stage.OFFERED && event == Stage.CHOSEN) status = Stage.CHOSEN;
    }
  }

  static final Probe probe = new Probe();

  static void offered() { probe.event(Stage.OFFERED, SystemClock.elapsedRealtime()); }
  static void chosen() { probe.event(Stage.CHOSEN, SystemClock.elapsedRealtime()); }
}
