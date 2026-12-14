package app.cairn.notes;

import static org.junit.Assert.*;
import android.content.Context;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(shadows = HostAtomicFile.class, sdk = 35)
public class MasterPasskeysTest {
  private final Context ctx = RuntimeEnvironment.getApplication();
  private final char[] master = "Cairn fixture 🔑".toCharArray();
  private final char[] empty = new char[0];
  private final char[] other = "other test password".toCharArray();
  private final byte[] salt = VaultCrypto.randomSalt();
  private final byte[] plain = new byte[] {1,2,3};
  private final VaultStore file = new VaultStore(ctx, Passkeys.FILE);

  private byte[] setup() throws Exception {
    byte[] key = VaultCrypto.derive(master,salt);
    new VaultStore(ctx).write(VaultCrypto.encrypt(plain,key,salt));
    return key;
  }

  private byte[] create(Passkeys keys) throws Exception {
    WebAuthn request = new WebAuthn(true,PasskeyTest.CREATE);
    request.bind(PasskeyTest.ORIGIN,null);
    request.register(keys);
    return keys.entries.get(0).id;
  }

  @Test public void firstSaveRequiresAnExistingValidMaster() throws Exception {
    assertThrows(Exception.class, () -> MasterPasskeys.open(ctx,master,empty));
    byte[] root = setup();
    assertThrows(MasterPasskeys.WrongMaster.class, () -> MasterPasskeys.open(ctx,other,empty));
    assertFalse(file.exists());
    byte[] id;
    try (MasterPasskeys first = MasterPasskeys.open(ctx, master,empty)) {
      id = create(first.keys);
      first.save();
    }
    assertThrows(Exception.class, () -> VaultCrypto.decrypt(file.read(),root));
    try (MasterPasskeys session = MasterPasskeys.open(ctx,master,empty)) {
      assertArrayEquals(id,session.keys.entries.get(0).id);
    }
  }

  @Test public void legacyIsNeverOverwrittenByAnIncorrectPassword() throws Exception {
    setup();
    byte[] id, original;
    try (Passkeys old = new Passkeys()) {
      id = create(old);
      original = old.seal(other);
      file.write(original);
    }
    assertThrows(MasterPasskeys.Legacy.class, () -> MasterPasskeys.open(ctx,master,empty));
    assertThrows(MasterPasskeys.WrongMaster.class, () -> MasterPasskeys.open(ctx,other,other));
    assertArrayEquals(original,file.read());
    try (MasterPasskeys linked = MasterPasskeys.open(ctx,master,other)) {
      assertArrayEquals(id,linked.keys.entries.get(0).id);
    }
    try (MasterPasskeys reopened = MasterPasskeys.open(ctx,master,empty);
         Passkeys previousBackup = Passkeys.open(original,other)) {
      assertArrayEquals(previousBackup.entries.get(0).scalar,reopened.keys.entries.get(0).scalar);
    }
  }

  @Test public void changingMasterPreservesKeysAndOriginalBackup() throws Exception {
    byte[] old = setup(), nextSalt = VaultCrypto.randomSalt(), next = VaultCrypto.derive(other,nextSalt);
    byte[] id, backup;
    try (MasterPasskeys first = MasterPasskeys.open(ctx,master,empty)) {
      id = create(first.keys);
      first.save();
      backup = first.keys.seal(master);
      MasterPasskeys.rotate(ctx,old,salt,next,nextSalt,VaultCrypto.encrypt(plain,next,nextSalt));
      assertThrows(Exception.class,first::save);
    }
    assertThrows(MasterPasskeys.WrongMaster.class, () -> MasterPasskeys.open(ctx,master,empty));
    try (MasterPasskeys after = MasterPasskeys.open(ctx,other,empty);
         Passkeys previous = Passkeys.open(backup,master)) {
      assertArrayEquals(id,after.keys.entries.get(0).id);
      assertArrayEquals(previous.entries.get(0).scalar,after.keys.entries.get(0).scalar);
    }
  }

  @Test public void recoverAfterNotebookCommitBeforePasskeysCommit() throws Exception {
    setup();
    byte[] nextSalt = VaultCrypto.randomSalt(), next = VaultCrypto.derive(other,nextSalt);
    byte[] id;
    try (MasterPasskeys session = MasterPasskeys.open(ctx,master,empty)) {
      id = create(session.keys);
      session.save();
      new VaultStore(ctx,MasterPasskeys.PENDING).write(VaultCrypto.encrypt(
          session.keys.encode(),MasterPasskeys.derive(next),nextSalt));
    }
    new VaultStore(ctx).write(VaultCrypto.encrypt(plain,next,nextSalt));
    try (MasterPasskeys after = MasterPasskeys.open(ctx,other,empty)) {
      assertArrayEquals(id,after.keys.entries.get(0).id);
      assertFalse(new VaultStore(ctx,MasterPasskeys.PENDING).exists());
    }
  }
}
