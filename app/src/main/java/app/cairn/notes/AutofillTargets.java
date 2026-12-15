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
  String host;
  private boolean scopedUser, scopedPassword;
  private int visited;

  static AutofillTargets parse(Context context, AssistStructure structure) {
    AutofillTargets t = new AutofillTargets();
    ComponentName component = structure.getActivityComponent();
    if (component == null) return null;
    t.packageName = component.getPackageName();
    t.signer = signer(context, t.packageName);
    if (t.signer.isEmpty() || t.packageName.equals(context.getPackageName())) return null;
    for (int i = 0; i < structure.getWindowNodeCount(); i++)
      t.walk(structure.getWindowNodeAt(i).getRootViewNode(), 0, null);
    if (t.ambiguous || t.password == null || t.password.equals(t.username)) return null;
    if (!t.web) return browser(context, t.packageName, t.signer) == 0 ? t : null;
    return t.host != null && t.scopedPassword && (t.username == null || t.scopedUser)
        && browser(context, t.packageName, t.signer) == 1 ? t : null;
  }

  // Distinguish native apps (0), pinned browsers (1) and untrusted browser identities (-1).
  static int browser(Context context, String pkg, String signer) {
    try (java.io.InputStream in = context.getAssets().open("passkey_browsers.json");
         Scanner scanner = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
      org.json.JSONArray apps = new org.json.JSONObject(scanner.next()).getJSONArray("apps");
      for (int i = 0; i < apps.length(); i++) {
        org.json.JSONObject info = apps.getJSONObject(i).getJSONObject("info");
        if (!pkg.equals(info.getString("package_name"))) continue;
        if ("com.google.android.gms".equals(pkg)) return -1;
        org.json.JSONArray pins = info.getJSONArray("signatures");
        for (int k = 0; k < pins.length(); k++) {
          org.json.JSONObject pin = pins.getJSONObject(k);
          if ("release".equals(pin.getString("build"))
              && signer.equalsIgnoreCase(pin.getString("cert_fingerprint_sha256").replace(":", "")))
            return 1;
        }
        return -1;
      }
      return 0;
    } catch (Exception unavailable) {
      return -1;
    }
  }

  static boolean website(Note n, String host) {
    if (host == null || !"login".equals(n.type) || n.trashedAt != 0) return false;
    try {
      java.net.URI uri = java.net.URI.create(n.field("url").trim());
      return "https".equalsIgnoreCase(uri.getScheme()) && host.equalsIgnoreCase(uri.getHost())
          && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  private void walk(AssistStructure.ViewNode node, int depth, String scope) {
    if (node == null || depth > 30 || ++visited > 2000) {
      ambiguous = true;
      return;
    }
    if ("android.webkit.WebView".equals(node.getClassName()) || node.getHtmlInfo() != null) web = true;
    if (node.getWebDomain() != null || (Build.VERSION.SDK_INT >= 28 && node.getWebScheme() != null)) {
      web = true;
      if (Build.VERSION.SDK_INT < 28 || !"https".equalsIgnoreCase(node.getWebScheme())
          || node.getWebDomain() == null) {
        ambiguous = true;
        return;
      }
      scope = Passkeys.domain(node.getWebDomain().toLowerCase(Locale.ROOT));
      if (host != null && !host.equals(scope)) {
        ambiguous = true;
        return;
      }
      host = scope;
    }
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
      var html = node.getHtmlInfo();
      if (html != null && "input".equalsIgnoreCase(html.getTag()) && html.getAttributes() != null) {
        for (var attr : html.getAttributes()) {
          if ("type".equalsIgnoreCase(attr.first)) {
            pass |= "password".equalsIgnoreCase(attr.second);
            user |= "email".equalsIgnoreCase(attr.second);
          }
          if ("autocomplete".equalsIgnoreCase(attr.first) && attr.second != null) {
            for (String token : attr.second.toLowerCase(Locale.ROOT).split("\\s+")) {
              user |= "username".equals(token) || "email".equals(token);
              pass |= "current-password".equals(token);
              ambiguous |= "new-password".equals(token) || "one-time-code".equals(token);
            }
          }
        }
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
        scopedPassword = scope != null;
      }
      if (user) {
        if (username != null && !username.equals(node.getAutofillId())) ambiguous = true;
        username = node.getAutofillId();
        scopedUser = scope != null;
      }
    }
    for (int i = 0; i < node.getChildCount() && !ambiguous; i++)
      walk(node.getChildAt(i), depth + 1, scope);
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
