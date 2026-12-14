package app.cairn.notes;

import static org.junit.Assert.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.security.*;
import android.os.Bundle;
import android.os.CancellationSignal;
import androidx.credentials.provider.*;
import java.security.spec.*;
import java.util.*;
import java.io.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PasskeyTest {
  static final String ORIGIN = "android:apk-key-hash:fixture";
  static final String CHALLENGE = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
  static final String CREATE = "{\"rp\":{\"id\":\"example.org\",\"name\":\"Test\"},"
      +"\"user\":{\"name\":\"Alice\",\"displayName\":\"A\",\"id\":\"AQI\"},"
      +"\"pubKeyCredParams\":[{\"type\":\"public-key\",\"alg\":-7}],"
      +"\"challenge\":\""+CHALLENGE+"\"}";
  static final String GET = "{\"rpId\":\"example.org\",\"challenge\":\""+CHALLENGE+"\"}";
  static byte[] decode(String s) { return Base64.getUrlDecoder().decode(s); }

  @Test public void portableSignature() throws Exception {
    char[] password = "only a test fixture".toCharArray();
    WebAuthn registration = new WebAuthn(true,CREATE);
    registration.bind(ORIGIN,null);
    try (Passkeys keys = new Passkeys()) {
      JSONObject created = new JSONObject(registration.register(keys));
      JSONObject response = created.getJSONObject("response");
      byte[] auth = decode(response.getString("authenticatorData"));
      assertEquals(164,auth.length);
      assertEquals(0x4d,auth[32]);
      assertArrayEquals(decode(created.getString("id")),Arrays.copyOfRange(auth,55,87));
      byte[] object = decode(response.getString("attestationObject"));
      assertArrayEquals(auth,Arrays.copyOfRange(object,object.length-auth.length,object.length));
      byte[] file = keys.seal(password);
      assertFalse(new String(file,UTF_8).contains("Alice"));
      assertThrows(Exception.class,()->Passkeys.open(file,"incorrect".toCharArray()));
      try (Passkeys restored = Passkeys.open(file,password); Passkeys target = new Passkeys()) {
        assertEquals(1,target.merge(restored));
        assertEquals(0,target.merge(restored));
        WebAuthn sign = new WebAuthn(false,GET);
        sign.bind(ORIGIN,null);
        var e = target.entries.get(0);
        JSONObject signed = new JSONObject(sign.assertWith(e)).getJSONObject("response");
        assertEquals("AQI",signed.getString("userHandle"));
        byte[] assertion = decode(signed.getString("authenticatorData"));
        assertEquals(0x1d,assertion[32]);
        assertArrayEquals(WebAuthn.hash("example.org".getBytes(UTF_8)),Arrays.copyOf(assertion,32));
        Signature verify = Signature.getInstance("SHA256withECDSA");
        verify.initVerify(KeyFactory.getInstance("EC").generatePublic(
            new X509EncodedKeySpec(decode(response.getString("publicKey")))));
        verify.update(assertion);
        verify.update(WebAuthn.hash(decode(signed.getString("clientDataJSON"))));
        assertTrue(verify.verify(decode(signed.getString("signature"))));
        String list = "[{\"id\":\""+created.getString("id")+"\",\"type\":\"public-key\"}]";
        WebAuthn excluded = new WebAuthn(true,new JSONObject(CREATE)
            .put("excludeCredentials",new JSONArray(list)).toString());
        excluded.bind(ORIGIN,null);
        assertThrows(IllegalArgumentException.class,()->excluded.register(target));
        assertFalse(new WebAuthn(false,GET.replace("example.org","other.org")).matches(e));
        assertFalse(new WebAuthn(false,new JSONObject(GET).put("allowCredentials",
            new JSONArray("[{\"type\":\"public-key\",\"id\":\"AQI\"}]")).toString()).matches(e));
        WebAuthn web = new WebAuthn(false,GET);
        web.bind("https://example.org",new byte[32]);
        var webResponse = new JSONObject(web.assertWith(e)).getJSONObject("response");
        assertEquals("",webResponse.getString("clientDataJSON"));
        verify.update(decode(webResponse.getString("authenticatorData")));
        verify.update(new byte[32]);
        assertTrue(verify.verify(decode(webResponse.getString("signature"))));
        restored.entries.get(0).scalar[0]^=1;
        assertThrows(IllegalArgumentException.class,()->target.merge(restored));
        assertEquals(1,target.entries.size());
      }
      file[file.length-1]^=1;
      assertThrows(Exception.class,()->Passkeys.open(file,password));
    }
  }

  @Test public void setupDistinguishesAutofillAndPasskeys() {
    var fill = ProviderSetup.check(() -> true);
    var keys = ProviderSetup.check(() -> false);
    var unknown = ProviderSetup.check(() -> { throw new SecurityException(); });
    assertEquals(ProviderSetup.State.ON,fill);
    assertEquals(ProviderSetup.State.OFF,keys);
    assertEquals(ProviderSetup.State.UNKNOWN,unknown);
    assertTrue(ProviderSetup.advice(keys,fill,false).contains("can fill passwords"));
    assertTrue(ProviderSetup.advice(keys,fill,true).contains("still reports"));
    assertTrue(ProviderSetup.advice(unknown,fill,true).contains("didn’t return"));
    assertTrue(ProviderSetup.advice(fill,keys,false).contains("enabled Cairn"));
    var context = RuntimeEnvironment.getApplication();
    var intent = ProviderSetup.settings(context);
    assertEquals("android.settings.CREDENTIAL_PROVIDER",intent.getAction());
    assertEquals("package:" + context.getPackageName(),intent.getDataString());
  }

  @Test public void handoffIsOptInBoundedAndCancellable() {
    var check = new ProviderSetup.Probe();
    check.event(ProviderSetup.Stage.OFFERED,100);
    assertEquals(ProviderSetup.Stage.IDLE,check.stage(100));
    check.begin(100);
    assertEquals(ProviderSetup.Stage.WAITING,check.stage(120099));
    check.event(ProviderSetup.Stage.OFFERED,120100);
    assertEquals(ProviderSetup.Stage.MISSED,check.stage(120100));
    assertEquals(ProviderSetup.Stage.IDLE,check.stage(240100));
    check.begin(300000);
    check.event(ProviderSetup.Stage.OFFERED,300005);
    check.event(ProviderSetup.Stage.CHOSEN,300007);
    assertEquals(ProviderSetup.Stage.CHOSEN,check.stage(300008));
    check.stop();
    assertEquals(ProviderSetup.Stage.IDLE,check.stage(300009));
  }

  @Test public void handoffObservesOnlyUncancelledCreation() {
    CairnProvider service = Robolectric.setupService(CairnProvider.class);
    var create = new BeginCreatePublicKeyCredentialRequest(CREATE,null,new Bundle());
    var cancelled = new CancellationSignal();
    cancelled.cancel();
    ProviderSetup.probe.begin(android.os.SystemClock.elapsedRealtime());
    try {
      service.onBeginCreateCredentialRequest(create,cancelled,response -> fail());
      assertEquals(ProviderSetup.Stage.WAITING,
          ProviderSetup.probe.stage(android.os.SystemClock.elapsedRealtime()));
      service.onBeginCreateCredentialRequest(create,new CancellationSignal(),
          response -> assertEquals(1,response.getCreateEntries().size()));
      assertEquals(ProviderSetup.Stage.OFFERED,
          ProviderSetup.probe.stage(android.os.SystemClock.elapsedRealtime()));
    } finally { ProviderSetup.probe.stop(); }
  }

  @Test public void systemQueriesDoNotExposeAccounts() throws Exception {
    CairnProvider service = Robolectric.setupService(CairnProvider.class);
    var create = new BeginCreatePublicKeyCredentialRequest(CREATE,null,new Bundle());
    var signal = new CancellationSignal();
    var creations = new ArrayList<BeginCreateCredentialResponse>();
    service.onBeginCreateCredentialRequest(create,signal,creations::add);
    assertEquals(1,creations.get(0).getCreateEntries().size());
    var option = new BeginGetPublicKeyCredentialOption(new Bundle(),"fixture",GET);
    var query = new BeginGetCredentialRequest(Collections.singletonList(option));
    var results = new ArrayList<BeginGetCredentialResponse>();
    service.onBeginGetCredentialRequest(query,signal,results::add);
    assertTrue(results.get(0).getCredentialEntries().isEmpty());
    try (Passkeys keys = new Passkeys()) {
      WebAuthn registration = new WebAuthn(true,CREATE);
      registration.bind(ORIGIN,null);
      registration.register(keys);
      new VaultStore(service,Passkeys.FILE).write(keys.seal("only a test fixture".toCharArray()));
    }
    service.onBeginGetCredentialRequest(query,signal,results::add);
    var entry = (PublicKeyCredentialEntry)results.get(1).getCredentialEntries().get(0);
    assertFalse(entry.getUsername().toString().contains("Alice"));
    signal.cancel();
    service.onBeginGetCredentialRequest(query,signal,results::add);
    assertEquals(2,results.size());
  }

  @Test public void nativeAndBrowserBoundaries() throws Exception {
    var assets = RuntimeEnvironment.getApplication().getAssets();
    PasskeyCaller.registrable(assets.open("public_suffix_list.dat"),"example.org");
    for (String bad : new String[]{"com","co.uk","github.io","127.0.0.1","user@example.org"})
      assertThrows(IllegalArgumentException.class, () ->
          PasskeyCaller.registrable(assets.open("public_suffix_list.dat"),bad));
    PasskeyCaller.web("https://login.example.org","example.org");
    for (String bad : new String[]{"https://evil-example.org","https://example.org.evil.com",
          "https://evil.com@example.org","http://example.org","https://example.org/path"})
      assertThrows(Exception.class,()->PasskeyCaller.web(bad,"example.org"));
    String json = "[{\"relation\":[\"delegate_permission/common.get_login_creds\"],"
        +"\"target\":{\"package_name\":\"one\",\"namespace\":\"android_app\","
        +"\"sha256_cert_fingerprints\":[\"FF\"]}}]";
    assertTrue(PasskeyCaller.linked(json,"one",Collections.singleton("FF")));
    assertFalse(PasskeyCaller.linked(json,"other",Collections.singleton("FF")));
    assertFalse(PasskeyCaller.linked(json,"one",Collections.singleton("EE")));
    assertFalse(PasskeyCaller.linked(json.replace("get_login_creds","handle_all_urls"),"one",Collections.singleton("FF")));
    assertThrows(Exception.class,()->new WebAuthn(true,CREATE.replace("-7","-257")));
    assertThrows(Exception.class,()->new WebAuthn(false,GET).bind(ORIGIN,new byte[32]));
  }
}
