package app.cairn.notes;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class PasswordToolsTest {
  @Test
  public void selectedGroupsAlwaysRepresented() {
    for (int i = 0; i < 100; i++) {
      String p = PasswordTools.password(24, true, true, true, true, true);
      assertEquals(24, p.length());
      assertTrue(p.matches(".*[a-z].*"));
      assertTrue(p.matches(".*[A-Z].*"));
      assertTrue(p.matches(".*[0-9].*"));
      assertTrue(p.matches(".*[^a-zA-Z0-9].*"));
      assertFalse(p.matches(".*[Il1O0o].*"));
    }
  }

  @Test
  public void digitsOnlyWorks() {
    assertTrue(PasswordTools.password(32, false, false, true, false, false).matches("[0-9]{32}"));
  }

  @Test
  public void emptyGroupsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> PasswordTools.password(24, false, false, false, false, true));
  }

  @Test
  public void lengthLimitsEnforced() {
    assertThrows(
        IllegalArgumentException.class,
        () -> PasswordTools.password(11, true, true, true, true, false));
    assertThrows(
        IllegalArgumentException.class,
        () -> PasswordTools.password(129, true, true, true, true, false));
  }

  @Test
  public void independentCallsDiffer() {
    assertNotEquals(
        PasswordTools.password(64, true, true, true, true, false),
        PasswordTools.password(64, true, true, true, true, false));
  }

  @Test
  public void passphraseUsesBoundedWordList() {
    List<String> w = new ArrayList<>();
    for (int i = 0; i < 7776; i++) w.add("word" + i);
    String s = PasswordTools.passphrase(w, 6);
    assertEquals(6, s.split("-").length);
    assertThrows(IllegalArgumentException.class, () -> PasswordTools.passphrase(w, 5));
    assertThrows(
        IllegalArgumentException.class,
        () -> PasswordTools.passphrase(Collections.singletonList("bad"), 6));
  }

  @Test
  public void reviewFindsReuseButIgnoresTrash() {
    Note a = new Note(), b = new Note();
    a.type = b.type = "login";
    a.changePassword("A-long-unique-test-credential!");
    b.changePassword(a.field("password"));
    assertTrue(PasswordTools.review(Arrays.asList(a, b)).get(a.id).contains("Reused"));
    b.trashedAt = 1;
    assertTrue(PasswordTools.review(Arrays.asList(a, b)).isEmpty());
    assertTrue(PasswordTools.weak("passwordpassword123"));
  }

  @Test
  public void sensitiveFieldsClassified() {
    for (String s :
        Arrays.asList("password", "cardnumber", "cvc", "pin", "idnumber", "totp", "secret:token"))
      assertTrue(PasswordTools.secret(s));
    assertFalse(PasswordTools.secret("username"));
    assertFalse(PasswordTools.secret("text:label"));
  }
}
