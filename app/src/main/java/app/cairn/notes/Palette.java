package app.cairn.notes;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.WindowInsetsController;

/** The app's colours, light and dark. Set before any view is built. */
final class Palette {
  private Palette() {}

  /** Page, text, accent text, secondary text, hairlines, cards and problems. */
  static int PAPER, INK, GREEN, MUTED, LINE, WHITE, RED;
  /** Filled buttons and their labels, selected rows, input wells, pressed state and warnings. */
  static int FILL, ON_FILL, TINT, FIELD, PRESS, AMBER;
  static boolean dark;

  static final String[] MODES = {"system", "light", "dark"};
  static final String[] MODE_NAMES = {"Same as phone", "Light", "Dark"};

  static {
    use(false);
  }

  static SharedPreferences preferences(Context c) {
    return c.getApplicationContext().getSharedPreferences("cairn_ui", Context.MODE_PRIVATE);
  }

  static int mode(Context c) {
    String saved = preferences(c).getString("theme", MODES[0]);
    for (int i = 0; i < MODES.length; i++) if (MODES[i].equals(saved)) return i;
    return 0;
  }

  static void use(boolean night) {
    dark = night;
    PAPER = night ? 0xff121714 : 0xfff5f3ec;
    INK = night ? 0xffe9eee8 : 0xff222b25;
    GREEN = night ? 0xff8fd1ae : 0xff245c43;
    MUTED = night ? 0xffa5b0a7 : 0xff626860;
    LINE = night ? 0xff2f3933 : 0xffdcded2;
    WHITE = night ? 0xff1c2420 : 0xfffffef9;
    RED = night ? 0xfff0a397 : 0xff963c32;
    FILL = night ? 0xff2f7354 : 0xff245c43;
    ON_FILL = 0xfffffef9;
    TINT = night ? 0xff25392e : 0xffdcecdf;
    FIELD = night ? 0xff202924 : 0xffe8ece5;
    PRESS = night ? 0xff2d4437 : 0xffd5e7da;
    AMBER = night ? 0xffe7c07a : 0xff85500c;
  }

  /** Call before {@code super.onCreate}, so dialogs and system controls match too. */
  static void apply(Activity a) {
    int mode = mode(a);
    int system = a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
    use(mode == 2 || mode == 0 && system == Configuration.UI_MODE_NIGHT_YES);
    a.setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
  }

  /** Call after {@code super.onCreate}: the page colour behind system bars and readable icons. */
  @SuppressWarnings("deprecation")
  static void window(Activity a) {
    a.getWindow().setBackgroundDrawable(new ColorDrawable(PAPER));
    if (Build.VERSION.SDK_INT >= 30) {
      WindowInsetsController bars = a.getWindow().getDecorView().getWindowInsetsController();
      int light =
          WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
              | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
      if (bars != null) bars.setSystemBarsAppearance(dark ? 0 : light, light);
    } else {
      int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
      if (Build.VERSION.SDK_INT >= 27) light |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
      a.getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : light);
    }
  }

  /** Background and foreground for an item type's tile. */
  static int[] tile(String kind) {
    switch (kind) {
      case "folder": return pair(0xfff6ecd4, 0xff855920, 0xff3a3020, 0xffe5c48a);
      case "card": return pair(0xffe2edf6, 0xff275574, 0xff1e2f3c, 0xff9ccbec);
      case "identity": return pair(0xffefe7f5, 0xff68458a, 0xff30263b, 0xffcfb3ea);
      case "document": return pair(0xfff7e8dc, 0xff914721, 0xff3b2a1f, 0xffecb491);
      case "note": return pair(0xffdbefec, 0xff16645b, 0xff1b3431, 0xff8bd3c9);
      case "custom": return pair(0xffe8eaf3, 0xff485182, 0xff272a3d, 0xffb4bcee);
      case "favourites": return pair(0xfff9edcf, 0xff85500c, 0xff3b3019, 0xffeac877);
      case "authenticator": return pair(0xffdff0e2, 0xff1d6a3f, 0xff1c3526, 0xff8edba8);
      case "trash": return pair(0xfff8e5df, 0xff963c32, 0xff3d2622, 0xfff0a397);
      default: return pair(0xffe3eee4, 0xff225840, 0xff20332a, 0xff8fd1ae);
    }
  }

  private static int[] pair(int fill, int ink, int darkFill, int darkInk) {
    return dark ? new int[] {darkFill, darkInk} : new int[] {fill, ink};
  }
}
