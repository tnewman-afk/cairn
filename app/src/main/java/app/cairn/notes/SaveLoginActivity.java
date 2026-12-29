package app.cairn.notes;

import static app.cairn.notes.Palette.*;

import android.os.Bundle;
import android.widget.*;
import java.util.*;

/** Shows a login that was just typed into another app and stores it only when the person says so. */
public final class SaveLoginActivity extends MainActivity {
  static final String TICKET = "ticket";

  private CapturedLogin login;

  @Override
  protected boolean oneTask() {
    return true;
  }

  @Override
  public void onCreate(Bundle state) {
    login = (CapturedLogin) getLastNonConfigurationInstance();
    if (login == null) login = CapturedLogin.take(getIntent().getStringExtra(TICKET));
    super.onCreate(null);
    if (login == null || !new VaultStore(this).exists() || !trusted()) leave("That login is no longer available. Add it in Cairn.");
  }

  /** Keeps the login across a rotation without writing it anywhere. */
  @Override
  public Object onRetainNonConfigurationInstance() {
    return login;
  }

  @Override
  public void onBackPressed() {
    finish();
  }

  /** The app is still the one the login was typed into, and still counts as a browser or not. */
  private boolean trusted() {
    return !login.signer.isEmpty()
        && login.signer.equals(AutofillTargets.signer(this, login.packageName))
        && AutofillTargets.browser(this, login.packageName, login.signer) == (login.host == null ? 0 : 1);
  }

  private void leave(String message) {
    Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
    finish();
  }

  /** How a captured login relates to what the vault already holds. */
  static final class Plan {
    /** Already stored for this app or website with the same password. */
    Note same;

    /** Stored for this app or website with another password. */
    final List<Note> update = new ArrayList<>();

    /** The same username and password, stored without an app or website. */
    final List<Note> link = new ArrayList<>();

    static Plan of(List<Note> notes, CapturedLogin login) {
      Plan plan = new Plan();
      for (Note n : notes) {
        if (!n.type.equals("login") || n.trashedAt != 0) continue;
        boolean here = login.host != null
            ? AutofillTargets.website(n, login.host)
            : AutofillTargets.matches(n, login.packageName, login.signer);
        String name = n.field("username").trim();
        boolean account = name.equalsIgnoreCase(login.username);
        boolean password = login.password.equals(n.field("password"));
        if (here && password && (account || login.username.isEmpty())) {
          plan.same = n;
          return plan;
        }
        if (here && (account || login.username.isEmpty() || name.isEmpty())) plan.update.add(n);
        else if (!here && password && account && !name.isEmpty()
            && n.field(login.host != null ? "url" : "android_package").trim().isEmpty()) plan.link.add(n);
      }
      return plan;
    }
  }

  /** The app's own name, or the website without its "www". */
  private String place() {
    if (login.host != null) return login.host.startsWith("www.") ? login.host.substring(4) : login.host;
    try {
      String label = String.valueOf(getPackageManager().getApplicationLabel(
          getPackageManager().getApplicationInfo(login.packageName, 0))).trim();
      if (!label.isEmpty()) return label.length() > 100 ? label.substring(0, 100) : label;
    } catch (android.content.pm.PackageManager.NameNotFoundException hidden) {
      // The package name still identifies it.
    }
    return login.packageName;
  }

  @Override
  protected void afterUnlock() {
    if (!isUnlocked() || login == null || !trusted()) {
      finish();
      return;
    }
    Plan plan = Plan.of(notes, login);
    startPage();
    scrollPage();
    brand(page, "SAVE A LOGIN");
    page.addView(heading(plan.same != null ? "Already in Cairn" : "Save this login?", 32));
    gap(page, 6);
    page.addView(text(login.host != null ? "https://" + login.host : place(), 17, INK));
    if (login.host == null && !place().equals(login.packageName)) page.addView(text(login.packageName, 14, MUTED));
    gap(page, 14);
    if (plan.same != null) {
      page.addView(text(suite.displayName(plan.same) + " already has this password. Nothing needs to change.", 15, MUTED));
      gap(page, 18);
      fullButton(page, "Done", true, this::finish);
      return;
    }
    for (Note n : plan.link)
      offer("Use " + suite.displayName(n), "Same username and password. Cairn will fill it here next time.", n, false);
    if (!plan.update.isEmpty()) {
      sectionLabel(page, plan.update.size() == 1 ? "UPDATE THE PASSWORD" : "CHOOSE WHICH TO UPDATE");
      for (Note n : plan.update) {
        String user = n.field("username").trim();
        offer("Update " + suite.displayName(n),
            (user.isEmpty() ? "" : user + ". ") + "The old password stays in its history.", n, true);
      }
    }
    boolean other = !plan.link.isEmpty() || !plan.update.isEmpty();
    if (other) sectionLabel(page, "OR SAVE A NEW LOGIN");
    EditText name = input("Name", false, NoteCodec.MAX_TITLE);
    EditText user = input("Username or email", false, 1024);
    EditText password = input("Password", true, NoteCodec.MAX_FIELD);
    field("Name", name, name);
    field("Username or email", user, user);
    field("Password", password, revealable(password, null));
    name.setSingleLine(true);
    user.setSingleLine(true);
    password.setSingleLine(true);
    name.setText(place());
    user.setText(login.username);
    password.setText(login.password);
    gap(page, 8);
    page.addView(text(
        login.host != null
            ? "Cairn will offer it on this exact website."
            : "Cairn will offer it in this app, as long as it is signed by the same developer.",
        14, MUTED));
    gap(page, 14);
    fullButton(page, other ? "Save as new" : "Save login", !other, () -> {
      if (password.length() == 0) {
        notice("Add a password", "A login needs a password before Cairn can fill it.");
        return;
      }
      Note n = new Note();
      n.type = "login";
      n.title = name.getText().toString().trim();
      n.fields.put("username", user.getText().toString().trim());
      n.changePassword(password.getText().toString());
      store(n, "Saved in Cairn");
    });
    fullButton(page, "Not now", false, this::finish);
  }

  private void field(String label, EditText input, android.view.View line) {
    TextView caption = text(label, 13, MUTED);
    page.addView(caption);
    gap(page, 4);
    input.setContentDescription(label);
    page.addView(line, new LinearLayout.LayoutParams(-1, -2));
    gap(page, 12);
  }

  private void offer(String title, String detail, Note stored, boolean password) {
    LinearLayout row = actionRow(page, title, detail, () -> {
      Note n = stored.copy();
      if (password) n.changePassword(login.password);
      if (n.field("username").trim().isEmpty()) n.fields.put("username", login.username);
      store(n, password ? "Password updated" : "Cairn will fill it here next time");
    });
    row.addView(Symbols.avatar(this, "login", suite.displayName(stored)), 0);
  }

  /** Adds or replaces one login and records where it belongs. The vault is left as it was on failure. */
  private void store(Note n, String done) {
    if (!isUnlocked() || !trusted()) {
      finish();
      return;
    }
    if (login.host == null) {
      n.fields.put("android_package", login.packageName);
      n.fields.put("android_signer", login.signer);
    } else if (n.field("url").trim().isEmpty()) n.fields.put("url", "https://" + login.host);
    n.modified = System.currentTimeMillis();
    int at = -1;
    for (int i = 0; i < notes.size(); i++) if (notes.get(i).id.equals(n.id)) at = i;
    Note before = at < 0 ? null : notes.get(at);
    if (at < 0) notes.add(n);
    else notes.set(at, n);
    try {
      persist();
    } catch (Exception failed) {
      if (before == null) notes.remove(n);
      else notes.set(at, before);
      notice("Could not save", "Check storage and try again. Nothing was changed.");
      return;
    }
    Feedback.confirm(getWindow().getDecorView());
    leave(done);
  }
}
