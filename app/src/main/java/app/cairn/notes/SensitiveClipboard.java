package app.cairn.notes;

import android.content.*;
import android.os.*;
import java.util.UUID;

final class SensitiveClipboard {
  private final ClipboardManager manager;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private String owner = "";

  SensitiveClipboard(Context c) {
    manager = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
  }

  void copy(String value) {
    handler.removeCallbacksAndMessages(null);
    owner = "Cairn-" + UUID.randomUUID();
    ClipData clip = ClipData.newPlainText(owner, value);
    PersistableBundle extra = new PersistableBundle();
    extra.putBoolean("android.content.extra.IS_SENSITIVE", true);
    clip.getDescription().setExtras(extra);
    manager.setPrimaryClip(clip);
    handler.postDelayed(this::clear, 30000);
  }

  void clear() {
    try {
      ClipDescription d = manager.getPrimaryClipDescription();
      if (d != null && owner.contentEquals(d.getLabel())) {
        if (Build.VERSION.SDK_INT >= 28) manager.clearPrimaryClip();
        else manager.setPrimaryClip(ClipData.newPlainText("", ""));
      }
    } catch (RuntimeException ignored) {
    }
    owner = "";
  }
}
