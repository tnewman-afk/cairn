package app.cairn.notes;

import android.app.assist.AssistStructure;
import android.content.*;
import android.content.pm.*;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillValue;
import java.security.*;
import java.util.*;

final class AutofillTargets {
  String packageName, signer;
  AutofillId username, password;
  boolean web, ambiguous;
  String host;
  private boolean scopedUser, scopedPassword;
  private int visited;

  /** A form that sets a password, or has more fields than filling can be sure about. */
  private boolean unusual;
  private final List<Field> passwords = new ArrayList<>(), usernames = new ArrayList<>();
  private Field textBefore;

  private static final class Field {
    AutofillId id;
    boolean fresh, scoped;
    String value = "";
  }

  /** The form if Cairn can fill it, or null. */
  static AutofillTargets parse(Context context, AssistStructure structure) {
    AutofillTargets t = read(context, structure);
    return t != null && t.fillable() ? t : null;
  }

  /** Any sign-in, sign-up or change-password form whose app or website can be identified. */
  static AutofillTargets read(Context context, AssistStructure structure) {
    ComponentName component = structure.getActivityComponent();
    if (component == null) return null;
    String signer = signer(context, component.getPackageName());
    if (signer.isEmpty() || component.getPackageName().equals(context.getPackageName())) return null;
    AutofillTargets t = form(structure);
    if (t == null) return null;
    t.packageName = component.getPackageName();
    t.signer = signer;
    return browser(context, t.packageName, signer) == (t.web ? 1 : 0) ? t : null;
  }

  /** The password form on screen, before asking whose it is. Null when it cannot be read safely. */
  static AutofillTargets form(AssistStructure structure) {
    AutofillTargets t = new AutofillTargets();
    for (int i = 0; i < structure.getWindowNodeCount(); i++)
      t.walk(structure.getWindowNodeAt(i).getRootViewNode(), 0, null);
    if (t.ambiguous || t.passwords.isEmpty() || t.passwords.size() > 3) return null;
    if (t.web && t.host == null) return null;
    for (Field f : t.passwords) if (t.web && !f.scoped) return null;
    if (t.username == null) {
      // Many forms do not label the account field. It only ever receives the username.
      Field name = t.account(false);
      if (name != null) {
        t.username = name.id;
        t.scopedUser = name.scoped;
      }
    }
    return t;
  }

  boolean fillable() {
    return !unusual && password != null && !password.equals(username)
        && (!web || scopedPassword && (username == null || scopedUser));
  }

  /** The labelled account field, or else the text box just before the password. */
  private Field account(boolean typed) {
    List<Field> all = new ArrayList<>(usernames);
    if (textBefore != null) all.add(textBefore);
    for (Field f : all) {
      boolean isPassword = false;
      for (Field p : passwords) isPassword |= p.id.equals(f.id);
      if (!isPassword && (!web || f.scoped) && (!typed || !f.value.trim().isEmpty())) return f;
    }
    return null;
  }

  /** Asks Android to offer saving once the password has been typed and the form is done. */
  android.service.autofill.SaveInfo saveInfo() {
    Field name = account(false);
    int kind = android.service.autofill.SaveInfo.SAVE_DATA_TYPE_PASSWORD
        | (name == null ? 0 : android.service.autofill.SaveInfo.SAVE_DATA_TYPE_USERNAME);
    Field main = passwords.get(0);
    for (Field f : passwords) if (f.fresh && !main.fresh) main = f;
    var info = new android.service.autofill.SaveInfo.Builder(kind, new AutofillId[] {main.id});
    List<AutofillId> others = new ArrayList<>();
    if (name != null) others.add(name.id);
    for (Field f : passwords) if (f != main) others.add(f.id);
    if (!others.isEmpty()) info.setOptionalIds(others.toArray(new AutofillId[0]));
    // Many apps keep one screen and swap its contents after signing in. Browsers say when a form is sent.
    if (!web) info.setFlags(android.service.autofill.SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE);
    return info.build();
  }

  /** What was typed, or null when it is not clear which password belongs to the account. */
  CapturedLogin captured() {
    List<String> values = new ArrayList<>();
    boolean fresh = false;
    for (Field f : passwords) fresh |= f.fresh && !f.value.isEmpty();
    for (Field f : passwords) if (!f.value.isEmpty() && (!fresh || f.fresh)) values.add(f.value);
    String chosen = choose(values);
    if (chosen == null || chosen.length() > NoteCodec.MAX_FIELD) return null;
    Field name = account(true);
    String user = name == null ? "" : name.value.trim();
    return new CapturedLogin(packageName, signer, host, user.length() > 1024 ? "" : user, chosen);
  }

  /** One password, a password and its repeat, or an old one followed by a new one twice. */
  static String choose(List<String> values) {
    if (values.isEmpty()) return null;
    String last = values.get(values.size() - 1);
    if (new HashSet<>(values).size() == 1) return last;
    return values.size() == 3 && last.equals(values.get(1)) ? last : null;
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
      boolean user = false, pass = false, fresh = false, plain = false;
      String[] hints = node.getAutofillHints();
      if (hints != null)
        for (String hint : hints) {
          if (View.AUTOFILL_HINT_USERNAME.equals(hint)
              || View.AUTOFILL_HINT_EMAIL_ADDRESS.equals(hint)) user = true;
          if (View.AUTOFILL_HINT_PASSWORD.equals(hint)) pass = true;
          if ("newPassword".equals(hint)) pass = fresh = true;
          if ("newUsername".equals(hint)) user = unusual = true;
        }
      var html = node.getHtmlInfo();
      if (html != null && "input".equalsIgnoreCase(html.getTag()) && html.getAttributes() != null) {
        plain = true;
        for (var attr : html.getAttributes()) {
          if ("type".equalsIgnoreCase(attr.first)) {
            pass |= "password".equalsIgnoreCase(attr.second);
            user |= "email".equalsIgnoreCase(attr.second);
            plain = Arrays.asList("text", "email", "tel").contains(String.valueOf(attr.second).toLowerCase(Locale.ROOT));
          }
          if ("autocomplete".equalsIgnoreCase(attr.first) && attr.second != null) {
            for (String token : attr.second.toLowerCase(Locale.ROOT).split("\\s+")) {
              user |= "username".equals(token) || "email".equals(token);
              pass |= "current-password".equals(token);
              fresh |= "new-password".equals(token);
              ambiguous |= "one-time-code".equals(token);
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
      pass |= fresh;
      unusual |= fresh;
      if (html == null)
        plain = node.getAutofillType() == View.AUTOFILL_TYPE_TEXT
            && ((type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                || (type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE);
      if (pass) {
        if (password != null && !password.equals(node.getAutofillId())) unusual = true;
        password = node.getAutofillId();
        scopedPassword = scope != null;
        add(passwords, node, scope, fresh);
      }
      if (user) {
        if (username != null && !username.equals(node.getAutofillId())) unusual = true;
        username = node.getAutofillId();
        scopedUser = scope != null;
        add(usernames, node, scope, false);
      } else if (plain && !pass && passwords.isEmpty()) textBefore = field(node, scope, false);
    }
    for (int i = 0; i < node.getChildCount() && !ambiguous; i++)
      walk(node.getChildAt(i), depth + 1, scope);
  }

  private static void add(List<Field> list, AssistStructure.ViewNode node, String scope, boolean fresh) {
    for (Field f : list) if (f.id.equals(node.getAutofillId())) return;
    list.add(field(node, scope, fresh));
  }

  private static Field field(AssistStructure.ViewNode node, String scope, boolean fresh) {
    Field f = new Field();
    f.id = node.getAutofillId();
    f.fresh = fresh;
    f.scoped = scope != null;
    AutofillValue value = node.getAutofillValue();
    if (value != null && value.isText()) f.value = value.getTextValue().toString();
    return f;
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
