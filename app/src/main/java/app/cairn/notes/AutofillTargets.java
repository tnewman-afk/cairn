package app.cairn.notes;

import android.app.assist.AssistStructure;
import android.content.*;
import android.content.pm.*;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.view.autofill.AutofillId;
import java.security.*;
import java.util.*;

final class AutofillTargets {
  String packageName, signer;
  AutofillId username, password;
  boolean web, ambiguous;
  private int visited;

  static AutofillTargets parse(Context context, AssistStructure structure) {
    AutofillTargets t = new AutofillTargets();
    ComponentName component = structure.getActivityComponent();
    if (component == null) return null;
    t.packageName = component.getPackageName();
    t.signer = signer(context, t.packageName);
    if (t.signer.isEmpty() || t.packageName.equals(context.getPackageName())) return null;
    for (int i = 0; i < structure.getWindowNodeCount(); i++)
      t.walk(structure.getWindowNodeAt(i).getRootViewNode(), 0);
    return t.web || t.ambiguous || t.password == null ? null : t;
  }

  private void walk(AssistStructure.ViewNode node, int depth) {
    if (node == null || depth > 30 || ++visited > 2000) {
      ambiguous = true;
      return;
    }
    if (node.getWebDomain() != null || "android.webkit.WebView".equals(node.getClassName()))
      web = true;
    if (node.getAutofillId() != null && node.getVisibility() == View.VISIBLE) {
      boolean user = false, pass = false;
      String[] hints = node.getAutofillHints();
      if (hints != null)
        for (String hint : hints) {
          if (View.AUTOFILL_HINT_USERNAME.equals(hint)
              || View.AUTOFILL_HINT_EMAIL_ADDRESS.equals(hint)) user = true;
          if (View.AUTOFILL_HINT_PASSWORD.equals(hint)) pass = true;
          if ("newPassword".equals(hint) || "newUsername".equals(hint)) ambiguous = true;
        }
      int type = node.getInputType(), variation = type & InputType.TYPE_MASK_VARIATION;
      if ((type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
          && (variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
              || variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)) web = true;
      if ((type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
          && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
              || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) pass = true;
      if (pass) {
        if (password != null && !password.equals(node.getAutofillId())) ambiguous = true;
        password = node.getAutofillId();
      }
      if (user) {
        if (username != null && !username.equals(node.getAutofillId())) ambiguous = true;
        username = node.getAutofillId();
      }
    }
    for (int i = 0; i < node.getChildCount() && !ambiguous && !web; i++)
      walk(node.getChildAt(i), depth + 1);
  }

  @SuppressWarnings("deprecation")
  static String signer(Context c, String packageName) {
    try {
      PackageInfo p =
          c.getPackageManager()
              .getPackageInfo(
                  packageName,
                  Build.VERSION.SDK_INT >= 28
                      ? PackageManager.GET_SIGNING_CERTIFICATES
                      : PackageManager.GET_SIGNATURES);
      android.content.pm.Signature[] s =
          Build.VERSION.SDK_INT >= 28
              ? (p.signingInfo == null ? null : p.signingInfo.getApkContentsSigners())
              : p.signatures;
      if (s == null || s.length != 1) return "";
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(s[0].toByteArray());
      StringBuilder out = new StringBuilder();
      for (byte b : hash) out.append(String.format(Locale.ROOT, "%02x", b & 255));
      return out.toString();
    } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException e) {
      return "";
    }
  }

  static boolean matches(Note n, String packageName, String signer) {
    return !signer.isEmpty()
        && n.type.equals("login")
        && n.trashedAt == 0
        && packageName.equals(n.field("android_package"))
        && signer.equals(n.field("android_signer"));
  }
}
