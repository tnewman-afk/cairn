package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.Test;

/** Proves the phone and the Rust desktop app produce identical bytes. Fixtures: desktop/testdata. */
public class SyncVectorsTest {
  static Path testdata() {
    Path p = Paths.get("").toAbsolutePath();
    while (p != null && !Files.isDirectory(p.resolve("desktop/testdata"))) p = p.getParent();
    assertNotNull("desktop/testdata not found", p);
    return p.resolve("desktop/testdata");
  }

  private static Map<String, byte[]> vectors(String name) throws IOException {
    Map<String, byte[]> m = new HashMap<>();
    for (String line : Files.readAllLines(testdata().resolve(name), StandardCharsets.UTF_8)) {
      int eq = line.indexOf('=');
      if (eq > 0) m.put(line.substring(0, eq), hex(line.substring(eq + 1).trim()));
    }
    return m;
  }

  static byte[] hex(String s) {
    byte[] b = new byte[s.length() / 2];
    for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
    return b;
  }

  private static Note sample() {
    Note n = new Note("3f2a6c1e-8b4d-4e7a-9c0f-1d2e3f4a5b6c", "Bank £ 第二 𝄞", "line one\nline two", 1761400000000L, true);
    n.type = "login";
    n.folder = "Work";
    n.tags = "money,urgent";
    n.passwordChanged = 1761300000000L;
    n.fields.put("url", "https://bank.example");
    n.fields.put("username", "me");
    n.fields.put("password", "s3cret");
    n.history.add(new Note.Revision("old", 1700000000000L));
    n.attachments.add(
        new Note.Attachment(
            "0b1c2d3e-4f50-4617-8293-a4b5c6d7e8f9", "a.txt", "text/plain", new byte[] {1, 2, 3, (byte) 250}));
    return n;
  }

  @Test
  public void recordBytesAndHashMatchDesktop() throws Exception {
    Map<String, byte[]> v = vectors("record_vector.txt");
    assertArrayEquals(v.get("record"), NoteCodec.recordBytes(sample()));
    assertArrayEquals(v.get("record_sha256"), SyncMerge.recordHash(sample()));
    Note parsed = NoteCodec.parseRecord(v.get("record"));
    assertEquals("Bank £ 第二 𝄞", parsed.title);
    assertEquals("s3cret", parsed.field("password"));
  }

  @Test
  public void opensVaultWrittenByDesktop() throws Exception {
    byte[] file = Files.readAllBytes(testdata().resolve("vault_vector.cairn"));
    byte[] key = VaultCrypto.derive("correct horse battery staple".toCharArray(), VaultCrypto.salt(file));
    List<Note> notes = NoteCodec.decode(VaultCrypto.decrypt(file, key));
    assertEquals(1, notes.size());
    assertArrayEquals(NoteCodec.recordBytes(sample()), NoteCodec.recordBytes(notes.get(0)));
  }

  @Test
  public void noiseHandshakeMatchesSnow() throws Exception {
    Map<String, byte[]> v = vectors("noise_vectors.txt");
    NoiseXX hs = new NoiseXX(v.get("initiator_static"), v.get("initiator_ephemeral"));
    assertArrayEquals(v.get("message1"), hs.message1());
    byte[] responder = hs.readMessage2(v.get("message2"));
    assertArrayEquals(NoiseXX.publicKey(v.get("responder_static")), responder);
    assertArrayEquals(v.get("message3"), hs.message3());
    assertArrayEquals(v.get("handshake_hash"), hs.handshakeHash());
    byte[][] keys = hs.split();
    byte[] hello = {0, 0, 0, 5, 'h', 'e', 'l', 'l', 'o'};
    assertArrayEquals(
        v.get("initiator_transport_0"), NoiseXX.aead(true, keys[0], 0, new byte[0], hello, 0, hello.length));
    byte[] reply = v.get("responder_transport_0");
    byte[] world = NoiseXX.aead(false, keys[1], 0, new byte[0], reply, 0, reply.length);
    assertEquals("world", new String(world, 4, 5, StandardCharsets.US_ASCII));
  }

  @Test(expected = IOException.class)
  public void tamperedHandshakeIsRejected() throws Exception {
    Map<String, byte[]> v = vectors("noise_vectors.txt");
    NoiseXX hs = new NoiseXX(v.get("initiator_static"), v.get("initiator_ephemeral"));
    hs.message1();
    byte[] m2 = v.get("message2");
    m2[40] ^= 1;
    hs.readMessage2(m2);
  }

  @Test
  public void pairingCodeIsSixDigits() {
    String code = SyncClient.pairingCode(new byte[32], new byte[32], new byte[32]);
    assertTrue(code.matches("\\d{3} \\d{3}"));
  }

  @Test
  public void wireRoundTrip() throws Exception {
    SyncWire.Msg m = SyncWire.decode(SyncWire.hello("Pixel", true));
    assertEquals(SyncWire.PROTOCOL, m.protocol);
    assertEquals("Pixel", m.text);
    assertTrue(m.flag);
    Note n = sample();
    SyncWire.Msg a = SyncWire.decode(SyncWire.apply(4, List.of(n), List.of(n.id)));
    assertEquals(4, a.version);
    assertEquals(n.id, NoteCodec.parseRecord(a.records.get(0)).id);
    assertEquals(List.of(n.id), a.ids);
  }

  @Test
  public void stateRoundTrip() throws Exception {
    SyncState s = SyncState.generate("Phone");
    SyncState.Peer p = new SyncState.Peer();
    p.key = new byte[32];
    p.name = "Desk";
    p.host = "192.168.1.5";
    p.port = 47812;
    p.base.put(UUID.randomUUID().toString(), new byte[32]);
    s.peers.add(p);
    SyncState d = SyncState.decode(s.encode());
    assertArrayEquals(s.publicKey, d.publicKey);
    assertEquals("Desk", d.peers.get(0).name);
    assertEquals(1, d.peers.get(0).base.size());
  }
}
