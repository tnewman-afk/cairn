package app.cairn.notes;

import android.util.AtomicFile;
import java.io.*;
import java.nio.file.*;
import org.robolectric.annotation.*;

/**
 * Android's rename replaces an existing file. Host File.renameTo cannot do that on Windows.
 * Model just the OS primitive in JVM fixtures, keeping AtomicFile, sync and read-back intact.
 */
@Implements(AtomicFile.class)
public class HostAtomicFile {
  @Implementation
  protected static void rename(File from, File to) throws IOException {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
  }
}
