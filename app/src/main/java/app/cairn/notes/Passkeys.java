package app.cairn.notes;

import static java.nio.charset.StandardCharsets.*;
import java.io.*;
import java.math.BigInteger;
import java.nio.*;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.*;
import java.util.*;

/** Separate encrypted store. No entries ever enter NoteCodec, sync, autofill or CSV. */
final class Passkeys implements AutoCloseable {
  static final String FILE = "passkeys.cairnkeys";
  static final int LIMIT = 500;
  static final byte[] MAGIC = "CRNKEY01".getBytes(US_ASCII);
  private static final SecureRandom RANDOM = new SecureRandom();
  final List<Entry> entries = new ArrayList<>();

  static void require(boolean ok) {
    if (!ok) throw new IllegalArgumentException("Invalid passkey data");
  }

  static String domain(String value) {
    require(value.length() <= 253 && value.contains(".") && !value.endsWith(".")
        && value.substring(value.lastIndexOf('.') + 1).matches("[a-z][a-z0-9-]*"));
    for (String label : value.split("[.]", -1))
      require(label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"));
    return value;
  }

  static String name(String value) {
    require(!value.trim().isEmpty() && value.getBytes(UTF_8).length <= 256
        && value.codePoints().noneMatch(c -> Character.isISOControl(c)
            || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE));
    return value;
  }

  static byte[] fixed(BigInteger value) {
    byte[] signed = value.toByteArray(), out = new byte[32];
    int n = Math.min(32, signed.length);
    System.arraycopy(signed, signed.length - n, out, 32 - n, n);
    Arrays.fill(signed, (byte)0);
    return out;
  }

  static final class Entry {
    final String rp, label;
    final byte[] user, id, scalar;
    boolean backed;
    Entry(String rp, String label, byte[] user, byte[] id, byte[] scalar, boolean backed) throws Exception {
      this.rp = domain(rp);
      this.label = name(label);
      this.user = user;
      this.id = id;
      this.scalar = scalar;
      this.backed = backed;
      require(user.length > 0 && user.length <= 64 && id.length == 32 && scalar.length == 32);
      BigInteger k = new BigInteger(1, scalar);
      require(k.signum() > 0 && k.compareTo(params().getOrder()) < 0);
    }

    private static ECParameterSpec params() throws Exception {
      AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
      p.init(new ECGenParameterSpec("secp256r1"));
      return p.getParameterSpec(ECParameterSpec.class);
    }

    byte[] sign(byte[] auth, byte[] hash) throws Exception {
      require(hash.length == 32);
      Signature signature = Signature.getInstance("SHA256withECDSA");
      signature.initSign(KeyFactory.getInstance("EC")
          .generatePrivate(new ECPrivateKeySpec(new BigInteger(1, scalar), params())));
      signature.update(auth);
      signature.update(hash);
      return signature.sign();
    }
  }

  Entry add(String rp, String label, byte[] user, KeyPair pair) throws Exception {
    require(entries.size() < LIMIT);
    byte[] id = new byte[32];
    RANDOM.nextBytes(id);
    Entry e = new Entry(rp, label, user, id, fixed(((ECPrivateKey)pair.getPrivate()).getS()), false);
    entries.add(e);
    return e;
  }

  private static byte[] take(ByteBuffer b, int size) {
    byte[] out = new byte[size];
    b.get(out);
    return out;
  }

  private static String text(ByteBuffer b) throws Exception {
    int n = Short.toUnsignedInt(b.getShort());
    require(n <= 256);
    return UTF_8.newDecoder().decode(ByteBuffer.wrap(take(b,n))).toString();
  }

  static Passkeys open(byte[] file, char[] password) throws Exception {
    byte[] key = VaultCrypto.derive(password, VaultCrypto.salt(file));
    try {
      byte[] plain = VaultCrypto.decrypt(file,key);
      try { return decode(plain); }
      finally { Arrays.fill(plain,(byte)0); }
    } finally { Arrays.fill(key,(byte)0); }
  }

  static Passkeys decode(byte[] plain) throws Exception {
    ByteBuffer b = ByteBuffer.wrap(plain);
    require(Arrays.equals(take(b,8), MAGIC));
    int count = Short.toUnsignedInt(b.getShort());
    require(count <= LIMIT);
    Passkeys store = new Passkeys();
    try {
      Set<String> seen = new HashSet<>();
      for (int i=0; i<count; ++i) {
        String rp = text(b), label = text(b);
        byte[] user = take(b,Byte.toUnsignedInt(b.get())), id = take(b,32);
        int flags = Byte.toUnsignedInt(b.get());
        require(flags <= 1 && seen.add(Base64.getEncoder().encodeToString(id)));
        byte[] scalar = take(b,32);
        try { store.entries.add(new Entry(rp,label,user,id,scalar,flags==1)); }
        catch(Exception invalid) { Arrays.fill(scalar,(byte)0); throw invalid; }
      }
      require(!b.hasRemaining());
      return store;
    } catch(Exception failure) { store.close(); throw failure; }
  }

  byte[] encode() {
    require(entries.size() <= LIMIT);
    int size = 10;
    for (Entry e : entries)
      size += 70 + e.rp.length() + e.label.getBytes(UTF_8).length + e.user.length;
    ByteBuffer b = ByteBuffer.allocate(size);
    b.put(MAGIC).putShort((short)entries.size());
    for (Entry e : entries) {
      byte[] label = e.label.getBytes(UTF_8);
      b.putShort((short)e.rp.length()).put(e.rp.getBytes(US_ASCII));
      b.putShort((short)label.length).put(label);
      b.put((byte)e.user.length).put(e.user).put(e.id).put((byte)(e.backed ? 1 : 0)).put(e.scalar);
    }
    return b.array();
  }

  byte[] seal(char[] password) throws Exception {
    byte[] salt = VaultCrypto.randomSalt(), key = VaultCrypto.derive(password,salt);
    try {
      byte[] plain = encode();
      try { return VaultCrypto.encrypt(plain,key,salt); }
      finally { Arrays.fill(plain,(byte)0); }
    } finally { Arrays.fill(key,(byte)0); }
  }

  int merge(Passkeys source) throws Exception {
    List<Entry> fresh = new ArrayList<>(), matched = new ArrayList<>();
    for (Entry incoming : source.entries) {
      Entry old = null;
      for (Entry e : entries) if (Arrays.equals(e.id,incoming.id)) old = e;
      if (old == null) fresh.add(incoming);
      else {
        require(old.rp.equals(incoming.rp) && Arrays.equals(old.user,incoming.user)
            && MessageDigest.isEqual(old.scalar,incoming.scalar));
        matched.add(old);
      }
    }
    require(entries.size()+fresh.size() <= LIMIT);
    for (Entry e : fresh)
      entries.add(new Entry(e.rp,e.label,e.user,e.id,e.scalar.clone(),true));
    for (Entry e : matched) e.backed = true;
    return fresh.size();
  }

  public void close() {
    for (Entry e : entries) Arrays.fill(e.scalar,(byte)0);
    entries.clear();
  }
}
