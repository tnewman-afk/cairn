package app.cairn.notes;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.assist.AssistStructure;
import android.content.*;
import android.os.Looper;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public class AutofillSaveTest {
  private static final int TEXT = InputType.TYPE_CLASS_TEXT;
  private static final int SECRET = TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;

  private Activity activity;
  private LinearLayout page;

  @Before
  public void open() {
    activity = Robolectric.buildActivity(Activity.class).setup().get();
    page = new LinearLayout(activity);
    activity.setContentView(page);
  }

  private void field(int type, String value, String... hints) {
    EditText e = new EditText(activity);
    e.setInputType(type);
    e.setText(value);
    if (hints.length > 0) e.setAutofillHints(hints);
    page.addView(e);
  }

  /** The structure Android would hand to the service for what is on screen now. */
  private AutofillTargets form() {
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    AssistStructure s = ReflectionHelpers.callConstructor(AssistStructure.class,
        ClassParameter.from(Activity.class, activity), ClassParameter.from(boolean.class, true),
        ClassParameter.from(int.class, 0));
    return AutofillTargets.form(s);
  }

  @Test
  public void signInFormFillsAndSaves() {
    field(TEXT, "sam@example.test", View.AUTOFILL_HINT_USERNAME);
    field(SECRET, "harbour-9", View.AUTOFILL_HINT_PASSWORD);
    AutofillTargets t = form();
    assertTrue(t.fillable());
    assertEquals("sam@example.test", t.captured().username);
    assertEquals("harbour-9", t.captured().password);
    assertNotNull(t.saveInfo());
  }

  @Test
  public void unlabelledNameBeforeThePasswordIsTheAccount() {
    TextView label = new TextView(activity);
    label.setText("Welcome back");
    page.addView(label);
    field(TEXT, " sam ");
    field(SECRET, "harbour-9");
    AutofillTargets t = form();
    assertTrue(t.fillable());
    assertEquals(page.getChildAt(1).getAutofillId(), t.username);
    assertNotEquals(t.username, t.password);
    assertEquals("sam", t.captured().username);
  }

  @Test
  public void textAfterThePasswordIsNotTheAccount() {
    field(SECRET, "harbour-9");
    field(TEXT, "Remember this phone as");
    AutofillTargets t = form();
    assertTrue(t.fillable());
    assertNull(t.username);
    assertEquals("", t.captured().username);
  }

  @Test
  public void signUpFormSavesButGetsNoSuggestions() {
    field(TEXT, "sam@example.test", View.AUTOFILL_HINT_EMAIL_ADDRESS);
    field(SECRET, "new-harbour-9", "newPassword");
    field(SECRET, "new-harbour-9", "newPassword");
    AutofillTargets t = form();
    assertFalse(t.fillable());
    assertEquals("new-harbour-9", t.captured().password);
    assertEquals("sam@example.test", t.captured().username);
  }

  @Test
  public void changePasswordFormSavesTheNewOne() {
    field(SECRET, "old", View.AUTOFILL_HINT_PASSWORD);
    field(SECRET, "new", "newPassword");
    field(SECRET, "new", "newPassword");
    AutofillTargets t = form();
    assertFalse(t.fillable());
    assertEquals("new", t.captured().password);
    assertEquals("", t.captured().username);
  }

  @Test
  public void unclearPasswordsAreNotGuessed() {
    assertNull(AutofillTargets.choose(List.of()));
    assertEquals("a", AutofillTargets.choose(List.of("a")));
    assertEquals("a", AutofillTargets.choose(List.of("a", "a")));
    assertNull(AutofillTargets.choose(List.of("a", "b")));
    assertEquals("b", AutofillTargets.choose(List.of("a", "b", "b")));
    assertNull(AutofillTargets.choose(List.of("a", "b", "c")));
    assertNull(AutofillTargets.choose(List.of("a", "a", "b")));
    field(TEXT, "sam", View.AUTOFILL_HINT_USERNAME);
    field(SECRET, "one", "newPassword");
    field(SECRET, "two", "newPassword");
    assertNull("A mistyped repeat is not saved", form().captured());
  }

  @Test
  public void pinsHiddenFieldsAndEmptyPasswordsAreIgnored() {
    field(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, "1234");
    assertNull(form());
    field(SECRET, "");
    assertNull(form().captured());
    page.getChildAt(1).setVisibility(View.GONE);
    assertNull(form());
  }

  /** Reports a page the way browsers do. */
  private final class Browser extends View {
    final List<String[]> inputs = new ArrayList<>();
    final String scheme, domain;

    Browser(String scheme, String domain) {
      super(activity);
      this.scheme = scheme;
      this.domain = domain;
      setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_YES);
    }

    @Override
    public void onProvideAutofillVirtualStructure(ViewStructure root, int flags) {
      root.setClassName("android.webkit.WebView");
      int at = root.addChildCount(inputs.size());
      for (int i = 0; i < inputs.size(); i++) {
        String[] input = inputs.get(i);
        ViewStructure node = root.newChild(at + i);
        node.setAutofillId(root.getAutofillId(), i + 1);
        node.setVisibility(View.VISIBLE);
        node.setAutofillType(View.AUTOFILL_TYPE_TEXT);
        node.setAutofillValue(android.view.autofill.AutofillValue.forText(input[2]));
        node.setWebDomain(scheme + "://" + (input.length > 3 ? input[3] : domain));
        node.setHtmlInfo(node.newHtmlInfoBuilder("input").addAttribute("type", input[0])
            .addAttribute("autocomplete", input[1]).build());
      }
    }
  }

  private AutofillTargets web(String scheme, String[]... inputs) {
    page.removeAllViews();
    Browser b = new Browser(scheme, "accounts.example.test");
    b.inputs.addAll(Arrays.asList(inputs));
    page.addView(b, 200, 200);
    return form();
  }

  @Test
  public void websitesNeedOneSecureAddress() {
    String[] user = {"text", "username", "sam"}, pass = {"password", "current-password", "harbour-9"};
    AutofillTargets t = web("https", user, pass);
    assertEquals("accounts.example.test", t.host);
    assertTrue(t.fillable());
    assertEquals("harbour-9", t.captured().password);
    assertNull("Not over http", web("http", user, pass));
    assertNull("Not across two sites", web("https", user, new String[] {"password", "", "x", "evil.test"}));
    t = web("https", new String[] {"email", "", "sam@example.test"}, new String[] {"password", "new-password", "n"});
    assertFalse(t.fillable());
    assertEquals("n", t.captured().password);
    assertNull("One-time codes are left alone",
        web("https", user, pass, new String[] {"password", "one-time-code", "123456"}));
    t = web("https", new String[] {"search", "", "shoes"}, pass);
    assertEquals("A search box is not a username", "", t.captured().username);
    assertNull(t.username);
  }

  private static Note login(String title, String user, String password, String... more) {
    Note n = new Note();
    n.type = "login";
    n.title = title;
    n.fields.put("username", user);
    n.fields.put("password", password);
    for (int i = 0; i < more.length; i += 2) n.fields.put(more[i], more[i + 1]);
    return n;
  }

  private static CapturedLogin typed(String host, String user, String password) {
    return new CapturedLogin("app.example", "abc", host, user, password);
  }

  @Test
  public void planFindsSameUpdatedAndLinkableLogins() {
    Note site = login("Site", "Sam", "old", "url", "https://example.test/login");
    Note second = login("Second", "alex", "old", "url", "https://example.test");
    Note loose = login("Loose", "sam", "new");
    Note app = login("App", "sam", "old", "android_package", "app.example", "android_signer", "abc");
    Note binned = login("Binned", "sam", "new", "url", "https://example.test");
    binned.trashedAt = 1;
    List<Note> all = List.of(site, second, loose, app, binned);

    SaveLoginActivity.Plan p = SaveLoginActivity.Plan.of(all, typed("example.test", "sam", "new"));
    assertNull(p.same);
    assertEquals(List.of(site), p.update);
    assertEquals("Nothing says which site it is for yet", List.of(loose), p.link);

    p = SaveLoginActivity.Plan.of(all, typed("example.test", "SAM", "old"));
    assertSame(site, p.same);

    p = SaveLoginActivity.Plan.of(all, typed("example.test", "", "new"));
    assertEquals("Without a username the person chooses", List.of(site, second), p.update);

    p = SaveLoginActivity.Plan.of(all, typed(null, "sam", "new"));
    assertEquals(List.of(app), p.update);
    assertEquals(List.of(loose), p.link);

    p = SaveLoginActivity.Plan.of(all, typed("other.test", "sam", "third"));
    assertNull(p.same);
    assertTrue(p.update.isEmpty() && p.link.isEmpty());
    Note imposter = login("Imposter", "sam", "old", "android_package", "app.example", "android_signer", "zzz");
    p = SaveLoginActivity.Plan.of(List.of(imposter), typed(null, "sam", "new"));
    assertTrue("Another signer never matches", p.update.isEmpty() && p.link.isEmpty());
  }

  @Test
  public void capturedLoginIsCollectedOnceAndExpires() {
    CapturedLogin l = typed(null, "sam", "p");
    String ticket = CapturedLogin.offer(l);
    assertNull(CapturedLogin.take(null));
    assertNull(CapturedLogin.take("guess"));
    assertSame(l, CapturedLogin.take(ticket));
    assertNull(CapturedLogin.take(ticket));
    ticket = CapturedLogin.offer(l);
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(CapturedLogin.WAIT_MS + 1, TimeUnit.MILLISECONDS);
    assertNull("Forgotten if nobody collects it", CapturedLogin.take(ticket));
  }

  @Test
  public void saveScreenIsPrivateAndLeavesWithoutATicket() throws Exception {
    Context c = RuntimeEnvironment.getApplication();
    assertFalse(c.getPackageManager()
        .getActivityInfo(new ComponentName(c, SaveLoginActivity.class), 0).exported);
    Shadows.shadowOf((android.app.Application) c)
        .grantPermissions(android.Manifest.permission.HIDE_OVERLAY_WINDOWS);
    Activity a = Robolectric.buildActivity(SaveLoginActivity.class,
        new Intent().putExtra(SaveLoginActivity.TICKET, "guess")).create().get();
    assertTrue(a.isFinishing());
    assertEquals("That login is no longer available. Add it in Cairn.",
        org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
  }
}
