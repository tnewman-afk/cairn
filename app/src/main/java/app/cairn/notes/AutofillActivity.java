package app.cairn.notes;

import android.content.*;
import android.os.Bundle;
import android.service.autofill.*;
import android.view.autofill.*;
import android.widget.*;

public final class AutofillActivity extends MainActivity {
  @Override
  public void onBackPressed() {
    setResult(RESULT_CANCELED);
    finish();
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
    page.addView(heading(host == null ? "Fill in app" : "Fill on website", 36));
    if (host != null) page.addView(text("https://" + host, 20, INK));
    gap(page, 12);
    page.addView(text(targetPackage, 16, INK));
    gap(page, 8);
    page.addView(
        text(
            host != null ? "Only logins saved for this exact HTTPS site appear here." :
            "Only logins linked to this exact package and signing certificate fill directly. Link a"
                + " login only if you trust this app.",
            14,
            MUTED));
    gap(page, 24);
    int count = 0;
    for (Note n : notes)
      if (n.type.equals("login") && n.trashedAt == 0 && !n.field("password").isEmpty()) {
        if (host != null && !AutofillTargets.website(n, host)) continue;
        boolean linked = host != null || AutofillTargets.matches(n, targetPackage, targetSigner);
        if (!linked && !n.field("android_package").isEmpty()) continue;
        count++;
        fullButton(
            page,
            (linked ? "Fill " : "Link and fill ") + n.title
                + (n.field("username").isEmpty() ? "" : "\n" + n.field("username")),
            false,
            () -> {
              if (linked) fill(n);
              else
                secureDialog(
                    new android.app.AlertDialog.Builder(this)
                        .setTitle("Link this login?")
                        .setMessage(
                            "Allow "
                                + n.title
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
            });
      }
    if (count == 0) page.addView(text(host == null ? "No available logins."
        : "No matching logins. Save the full HTTPS address in your Cairn login.", 16, MUTED));
    fullButton(
        page,
        "Cancel autofill",
        false,
        () -> {
          setResult(RESULT_CANCELED);
          finish();
        });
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
    setResult(
        RESULT_OK,
        new Intent()
            .putExtra(
                AutofillManager.EXTRA_AUTHENTICATION_RESULT,
                data.build()));
    finish();
  }
}
