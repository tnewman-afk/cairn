package app.cairn.notes;

import static app.cairn.notes.Palette.*;

import android.content.*;
import android.os.Bundle;
import android.service.autofill.*;
import android.view.autofill.*;
import android.widget.*;
import java.util.*;

public final class AutofillActivity extends MainActivity {
  @Override
  public void onBackPressed() {
    setResult(RESULT_CANCELED);
    finish();
  }

  @Override
  protected boolean oneTask() {
    return true;
  }

  private String targetPackage, targetSigner, host;
  private AutofillId passwordId, usernameId;

  @Override
  public void onCreate(Bundle state) {
    targetPackage = getIntent().getStringExtra("package");
    targetSigner = getIntent().getStringExtra("signer");
    host = getIntent().getStringExtra("host");
    passwordId = getIntent().getParcelableExtra("passwordId");
    usernameId = getIntent().getParcelableExtra("usernameId");
    super.onCreate(null);
    if (targetPackage == null
        || targetSigner == null
        || passwordId == null
        || !targetSigner.equals(AutofillTargets.signer(this, targetPackage))) {
      setResult(RESULT_CANCELED);
      finish();
    }
  }

  private boolean trustedTarget() {
    return targetPackage != null && targetSigner != null && !targetSigner.isEmpty()
        && targetSigner.equals(AutofillTargets.signer(this, targetPackage))
        && AutofillTargets.browser(this, targetPackage, targetSigner) == (host == null ? 0 : 1);
  }

  @Override
  protected void afterUnlock() {
    if (!isUnlocked() || !trustedTarget()) {
      setResult(RESULT_CANCELED);
      finish();
      return;
    }
    startPage();
    scrollPage();
    brand(page, "CHOOSE A LOGIN");
    page.addView(heading(host == null ? "Fill in app" : "Fill on website", 32));
    gap(page, 6);
    page.addView(text(host != null ? "https://" + host : targetPackage, 17, INK));
    gap(page, 6);
    page.addView(
        text(
            host != null
                ? "Only logins saved for this exact HTTPS site appear here."
                : "Linked logins fill directly. Link another only if you trust this app.",
            14,
            MUTED));
    gap(page, 18);
    List<Note> ready = new ArrayList<>(), other = new ArrayList<>();
    for (Note n : notes) {
      if (!n.type.equals("login") || n.trashedAt != 0 || n.field("password").isEmpty()) continue;
      if (host != null && !AutofillTargets.website(n, host)) continue;
      boolean linked = host != null || AutofillTargets.matches(n, targetPackage, targetSigner);
      if (linked) ready.add(n);
      else if (n.field("android_package").isEmpty()) other.add(n);
    }
    Comparator<Note> order = Comparator.comparing(suite::displayName, String.CASE_INSENSITIVE_ORDER);
    ready.sort(order);
    other.sort(order);
    for (Note n : ready) login(page, n, () -> fill(n));
    if (!other.isEmpty()) {
      sectionLabel(page, ready.isEmpty() ? "CHOOSE A LOGIN TO LINK" : "LINK ANOTHER LOGIN");
      LinearLayout rows = column();
      Runnable[] render = {null};
      EditText search = input("Search logins", false, 240);
      search.setSingleLine(true);
      if (other.size() > 6) {
        searchRow(page, search);
        gap(page, 8);
      }
      render[0] =
          () -> {
            rows.removeAllViews();
            String[] terms = Search.terms(search.getText().toString());
            int shown = 0;
            for (Note n : other)
              if (Search.matches(suite.searchText(n), terms) && ++shown <= 40) login(rows, n, () -> confirmLink(n));
            if (shown == 0) rows.addView(text("No matching logins", 15, MUTED));
          };
      search.addTextChangedListener(
          new SimpleWatcher() {
            public void afterTextChanged(android.text.Editable e) {
              if (isUnlocked()) render[0].run();
            }
          });
      page.addView(rows);
      render[0].run();
    }
    if (ready.isEmpty() && other.isEmpty())
      page.addView(
          text(
              host == null
                  ? "No available logins."
                  : "No matching logins. Save the full HTTPS address in your Cairn login.",
              16,
              MUTED));
    gap(page, 12);
    fullButton(
        page,
        "Cancel autofill",
        false,
        () -> {
          setResult(RESULT_CANCELED);
          finish();
        });
  }

  private void login(LinearLayout into, Note n, Runnable choose) {
    String name = suite.displayName(n);
    LinearLayout row = actionRow(into, name, n.field("username"), choose);
    row.addView(Symbols.avatar(this, "login", name), 0);
    if (code(n) != null) row.addView(Symbols.mark(this, R.drawable.ic_code, GREEN, 18), row.getChildCount() - 1);
  }

  /** The current login code saved with or linked to a login, or null. */
  private String code(Note n) {
    Note from = n;
    if (n.field("totp").isEmpty()) {
      List<Note> linked = suite.codes.linkedTo(n.id);
      if (linked.size() != 1) return null;
      from = linked.get(0);
    }
    try {
      return new Totp(from.field("totp")).code(System.currentTimeMillis() / 1000);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private void confirmLink(Note n) {
    secureDialog(
        new android.app.AlertDialog.Builder(this)
            .setTitle("Link this login?")
            .setMessage(
                "Allow "
                    + suite.displayName(n)
                    + " to fill in "
                    + targetPackage
                    + "?\n\nApp certificate:\n"
                    + targetSigner
                    + "\n\nCairn has not verified a website association for this app.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton(
                "Link and fill",
                (d, w) -> {
                  n.fields.put("android_package", targetPackage);
                  n.fields.put("android_signer", targetSigner);
                  try {
                    persist();
                    fill(n);
                  } catch (Exception e) {
                    n.fields.remove("android_package");
                    n.fields.remove("android_signer");
                    notice("Could not save app link", "Check storage and try again.");
                  }
                })
            .create());
  }

  private void fill(Note n) {
    if (!isUnlocked() || !trustedTarget()
        || !(host == null ? AutofillTargets.matches(n, targetPackage, targetSigner)
                          : AutofillTargets.website(n, host))) {
      setResult(RESULT_CANCELED);
      finish();
      return;
    }
    RemoteViews view = new RemoteViews(getPackageName(), android.R.layout.simple_list_item_1);
    view.setTextViewText(android.R.id.text1, n.title);
    Dataset.Builder data =
        new Dataset.Builder(view).setValue(passwordId, AutofillValue.forText(n.field("password")));
    if (usernameId != null) data.setValue(usernameId, AutofillValue.forText(n.field("username")));
    // The code is usually asked for on the next screen, so have it ready to paste.
    String code = code(n);
    if (code != null) {
      copyQuietly(code);
      Toast.makeText(getApplicationContext(), "Login code copied for the next step", Toast.LENGTH_LONG).show();
    }
    setResult(
        RESULT_OK,
        new Intent()
            .putExtra(
                AutofillManager.EXTRA_AUTHENTICATION_RESULT,
                data.build()));
    finish();
  }
}
