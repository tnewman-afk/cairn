package app.cairn.notes;

import static app.cairn.notes.Passkeys.require;
import static java.nio.charset.StandardCharsets.UTF_8;
import android.content.Context;
import androidx.credentials.provider.CallingAppInfo;
import java.io.*;
import java.net.*;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

final class PasskeyCaller {
  private static String read(InputStream stream, int limit) throws IOException {
    try (InputStream in = stream) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int n;
      while ((n = in.read(buffer)) != -1) {
        require(out.size()+n <= limit);
        out.write(buffer,0,n);
      }
      return out.toString("UTF-8");
    }
  }

  static void registrable(InputStream list, String rp) throws Exception {
    Passkeys.domain(rp);
    String parent = rp.substring(rp.indexOf('.')+1);
    boolean wildcard = false, exception = false;
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(list,UTF_8))) {
      String line;
      while ((line=reader.readLine()) != null) {
        if (line.isEmpty() || line.startsWith("//")) continue;
        if (line.startsWith("!")) {
          if (line.substring(1).equals(rp)) exception = true;
        } else if (line.startsWith("*.")) {
          String suffix = line.substring(2);
          require(!suffix.equals(rp));
          if (suffix.equals(parent)) wildcard = true;
        } else require(!line.equals(rp));
      }
    }
    require(!wildcard || exception);
  }

  static void web(String origin, String rp) throws Exception {
    URI u = new URI(origin);
    String host = u.getHost();
    require("https".equals(u.getScheme()) && host != null && u.getRawUserInfo()==null
        && u.getRawQuery()==null && u.getRawFragment()==null && u.getRawPath().isEmpty()
        && (host.equals(rp) || host.endsWith("."+rp)));
  }

  static boolean linked(String json, String packageName, Set<String> fingerprints) throws Exception {
    JSONArray statements = new JSONArray(json);
    for (int i=0; i<statements.length(); i++) {
      JSONObject statement = statements.getJSONObject(i);
      JSONObject target = statement.optJSONObject("target");
      JSONArray relations = statement.optJSONArray("relation");
      if (target==null || relations==null || !"android_app".equals(target.optString("namespace"))
          || !packageName.equals(target.optString("package_name"))) continue;
      JSONArray hashes = target.getJSONArray("sha256_cert_fingerprints");
      for (int k=0; k<relations.length(); k++)
        if ("delegate_permission/common.get_login_creds".equals(relations.getString(k)))
          for (int h=0; h<hashes.length(); h++)
            if (fingerprints.contains(hashes.getString(h).toUpperCase(Locale.ROOT))) return true;
    }
    return false;
  }

  @androidx.annotation.RequiresApi(34)
  static String verify(Context ctx, CallingAppInfo info, String rp, byte[] supplied) throws Exception {
    registrable(ctx.getAssets().open("public_suffix_list.dat"),rp);
    String origin = info.getOrigin(read(ctx.getAssets().open("passkey_browsers.json"),65536));
    if (origin != null) {
      web(origin,rp);
      require(supplied != null && supplied.length == 32);
      return origin;
    }
    require(supplied == null && !info.getSigningInfo().hasMultipleSigners());
    Set<String> fingerprints = new HashSet<>();
    for (var signer : info.getSigningInfo().getSigningCertificateHistory()) {
      StringBuilder hex = new StringBuilder();
      for (byte b : WebAuthn.hash(signer.toByteArray())) {
        if (hex.length() != 0) hex.append(':');
        hex.append(String.format(Locale.ROOT,"%02X",b));
      }
      fingerprints.add(hex.toString());
    }
    for (InetAddress addr : InetAddress.getAllByName(rp))
      require(!addr.isAnyLocalAddress() && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()
          && !addr.isSiteLocalAddress() && !addr.isMulticastAddress());
    HttpsURLConnection https = (HttpsURLConnection)
        new URL("https://"+rp+"/.well-known/assetlinks.json").openConnection();
    https.setInstanceFollowRedirects(false);
    https.setConnectTimeout(5000);
    https.setReadTimeout(5000);
    https.setUseCaches(false);
    try {
      require(https.getResponseCode()==200 && https.getContentType()!=null
          && "application/json".equalsIgnoreCase(https.getContentType().split(";")[0].trim()));
      require(linked(read(https.getInputStream(),524288),info.getPackageName(),fingerprints));
    } finally { https.disconnect(); }
    return "android:apk-key-hash:"+WebAuthn.b64(WebAuthn.hash(
        info.getSigningInfo().getApkContentsSigners()[0].toByteArray()));
  }
}
