package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.*;
import org.junit.Test;

public class CsvVaultTest {
  @Test
  public void nordPassColumnsMapCardsAndLogins() throws Exception {
    List<Note> n =
        CsvVault.read(
            "name,url,username,password,cardnumber,cvc\n"
                + "Login,https://example.test,user,secret,,\n"
                + "Card,,,,4242424242424242,123\n");
    assertEquals("login", n.get(0).type);
    assertEquals("secret", n.get(0).field("password"));
    assertEquals("card", n.get(1).type);
    assertEquals("123", n.get(1).field("cvc"));
  }

  @Test
  public void quotesNewlinesAndBomRoundTrip() throws Exception {
    List<Note> n =
        CsvVault.read(
            "\ufeffname,note,password\r\n\"A, B\",\"line1\nline2 \"\"quoted\"\"\",secret\r\n");
    assertEquals("A, B", n.get(0).title);
    assertEquals("line1\nline2 \"quoted\"", n.get(0).body);
    List<Note> x = CsvVault.read(CsvVault.write(n));
    assertEquals(n.get(0).body, x.get(0).body);
  }

  @Test
  public void duplicateHeadersRejected() {
    assertThrows(IOException.class, () -> CsvVault.read("name,password,password\nx,a,b"));
  }

  @Test
  public void inconsistentColumnsRejected() {
    assertThrows(IOException.class, () -> CsvVault.read("name,password\nx,a,b"));
  }

  @Test
  public void malformedQuotesRejected() {
    for (String s : Arrays.asList("name\n\"open", "name\na\"b", "name\n\"a\"b"))
      assertThrows(IOException.class, () -> CsvVault.read(s));
  }

  @Test
  public void unknownFieldsHiddenAndAppBindingsIgnored() throws Exception {
    Note n =
        CsvVault.read(
                "name,password,token,android_package,android_signer\nA,pass,abc,app.fake,deadbeef")
            .get(0);
    assertEquals("abc", n.field("secret:token"));
    assertEquals("", n.field("android_package"));
    assertEquals("", n.field("android_signer"));
  }

  @Test
  public void exportExcludesTrashHistoryAttachmentsAndBindings() throws Exception {
    Note a = new Note(), b = new Note();
    a.title = "Live";
    a.fields.put("android_package", "app.fake");
    a.fields.put("password", "current");
    a.history.add(new Note.Revision("previous-secret", 1));
    a.attachments.add(
        new Note.Attachment(
            UUID.randomUUID().toString(), "secret-filename", "bin", new byte[] {1}));
    b.title = "Deleted";
    b.trashedAt = 1;
    String csv = CsvVault.write(Arrays.asList(a, b));
    for (String s : Arrays.asList("app.fake", "previous-secret", "secret-filename", "Deleted"))
      assertFalse(csv.contains(s));
    assertTrue(csv.contains("current"));
  }

  @Test
  public void customFieldVisibilityAndLiteralFormulasPreserved() throws Exception {
    Note n = CsvVault.read("name,type,text:ref,secret:token\n=1+1,custom,visible,hidden").get(0);
    assertEquals("=1+1", n.title);
    Note x = CsvVault.read(CsvVault.write(Collections.singletonList(n))).get(0);
    assertEquals("visible", x.field("text:ref"));
    assertEquals("hidden", x.field("secret:token"));
  }

  @Test
  public void sizeBoundEnforced() {
    assertThrows(
        IOException.class,
        () -> CsvVault.parse(String.join("", Collections.nCopies(4 * 1024 * 1024 + 1, "x"))));
  }
}
