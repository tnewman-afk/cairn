package app.cairn.notes;

import static app.cairn.notes.Passkeys.require;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.io.*;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import org.json.*;

/** Discoverable, backup eligible ES256 credentials. No attestation or signature counter. */
final class WebAuthn {
  final boolean create;
  final String rp, challenge, account;
  final byte[] handle;
  final List<byte[]> ids = new ArrayList<>();
  private byte[] client, digest;

  static byte[] hash(byte[] data) throws Exception {
    return MessageDigest.getInstance("SHA-256").digest(data);
  }

  static String b64(byte[] data) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
  }

  private static byte[] bytes(String value) {
    require(value.matches("[a-zA-Z0-9_-]+={0,2}"));
    byte[] data = Base64.getUrlDecoder().decode(value);
    require(b64(data).equals(value.replace("=","")));
    return data;
  }

  WebAuthn(boolean create, String request) throws Exception {
    require(request.length() <= 131072);
    this.create = create;
    JSONObject opts = new JSONObject(request);
    rp = Passkeys.domain(create ? opts.getJSONObject("rp").getString("id") : opts.getString("rpId"));
    byte[] random = bytes(opts.getString("challenge"));
    require(random.length >= 16 && random.length <= 4096);
    challenge = b64(random);
    if (create) {
      JSONObject user = opts.getJSONObject("user");
      handle = bytes(user.getString("id"));
      require(handle.length >= 1 && handle.length <= 64);
      account = Passkeys.name(user.getString("name"));
      JSONArray algs = opts.getJSONArray("pubKeyCredParams");
      boolean es256 = false;
      for (int i=0; i<algs.length(); i++) {
        JSONObject alg = algs.getJSONObject(i);
        if ("public-key".equals(alg.optString("type")) && alg.optInt("alg")==-7) es256 = true;
      }
      require(es256);
      JSONObject selection = opts.optJSONObject("authenticatorSelection");
      require(selection==null || !"cross-platform".equals(selection.optString("authenticatorAttachment")));
    } else {
      handle = null;
      account = null;
    }
    String field = create ? "excludeCredentials" : "allowCredentials";
    if (opts.has(field)) {
      JSONArray descriptors = opts.getJSONArray(field);
      require(descriptors.length() <= 1024);
      for (int i=0; i<descriptors.length(); i++) {
        JSONObject item = descriptors.getJSONObject(i);
        require("public-key".equals(item.getString("type")));
        ids.add(bytes(item.getString("id")));
      }
    }
  }

  void bind(String origin, byte[] supplied) throws Exception {
    if (supplied != null) {
      require(supplied.length==32 && origin.startsWith("https://"));
      digest = supplied.clone();
      client = new byte[0];
    } else {
      require(origin.startsWith("android:apk-key-hash:"));
      client = new JSONObject().put("type",create ? "webauthn.create" : "webauthn.get")
          .put("challenge",challenge).put("origin",origin).put("crossOrigin",false)
          .toString().getBytes(UTF_8);
      digest = hash(client);
    }
  }

  boolean matches(Passkeys.Entry e) {
    if (!rp.equals(e.rp)) return false;
    for (byte[] id : ids) if (Arrays.equals(id,e.id)) return true;
    return ids.isEmpty() && !create;
  }

  private byte[] data(Passkeys.Entry e, ECPublicKey key) throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    out.write(hash(rp.getBytes(UTF_8)));
    out.writeByte(1 | 4 | 8 | (e.backed ? 16 : 0) | (create ? 64 : 0));
    out.writeInt(0);
    if (create) {
      out.write(new byte[16]);
      out.writeShort(e.id.length);
      out.write(e.id);
      // COSE EC2, ES256, P-256, fixed width X and Y.
      out.write(new byte[]{(byte)0xa5,1,2,3,0x26,0x20,1,0x21,0x58,32});
      out.write(Passkeys.fixed(key.getW().getAffineX()));
      out.write(new byte[]{0x22,0x58,32});
      out.write(Passkeys.fixed(key.getW().getAffineY()));
    }
    return bytes.toByteArray();
  }

  private String response(Passkeys.Entry e, JSONObject result) throws Exception {
    result.put("clientDataJSON",b64(client));
    return new JSONObject().put("id",b64(e.id)).put("rawId",b64(e.id))
        .put("type","public-key").put("authenticatorAttachment","platform")
        .put("clientExtensionResults",new JSONObject()).put("response",result).toString();
  }

  String register(Passkeys keys) throws Exception {
    require(create && digest != null);
    for (var existing : keys.entries) require(!matches(existing));
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    KeyPair pair = generator.generateKeyPair();
    Passkeys.Entry e = keys.add(rp,account,handle,pair);
    byte[] auth = data(e,(ECPublicKey)pair.getPublic());
    ByteArrayOutputStream att = new ByteArrayOutputStream();
    att.write(0xa3);
    att.write("cfmtdnonegattStmt".getBytes(UTF_8));
    att.write(0xa0);
    att.write("hauthData".getBytes(UTF_8));
    att.write(0x58);
    att.write(auth.length);
    att.write(auth);
    return response(e,new JSONObject().put("attestationObject",b64(att.toByteArray()))
        .put("publicKey",b64(pair.getPublic().getEncoded())).put("publicKeyAlgorithm",-7)
        .put("authenticatorData",b64(auth)).put("transports",new JSONArray().put("internal")));
  }

  String assertWith(Passkeys.Entry e) throws Exception {
    require(!create && digest != null && matches(e));
    byte[] auth = data(e,null);
    return response(e,new JSONObject().put("authenticatorData",b64(auth))
        .put("signature",b64(e.sign(auth,digest))).put("userHandle",b64(e.user)));
  }
}
