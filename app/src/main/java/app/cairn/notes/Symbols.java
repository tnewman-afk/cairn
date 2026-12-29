package app.cairn.notes;

import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.*;
import java.util.Locale;

/** Shared line icons. Decorative badges never become an extra accessibility stop. */
final class Symbols {
  private Symbols() {}

  static ImageButton action(MainActivity h, int icon, String description, Runnable click) {
    ImageButton b = new ImageButton(h);
    b.setImageResource(icon);
    b.setColorFilter(Palette.GREEN);
    b.setContentDescription(description);
    b.setTooltipText(description);
    b.setMinimumWidth(h.dp(48));
    b.setMinimumHeight(h.dp(48));
    b.setBackground(h.controlBackground(0, 0));
    b.setFilterTouchesWhenObscured(true);
    b.setOnClickListener(v -> click.run());
    UiStyle.flatControl(b);
    return b;
  }

  static void leading(MainActivity h, TextView field, int res, int size) {
    Drawable icon = tinted(h, res, Palette.GREEN);
    icon.setBounds(0, 0, h.dp(size), h.dp(size));
    field.setCompoundDrawablesRelative(icon, null, null, null);
    field.setCompoundDrawablePadding(h.dp(9));
  }

  static Drawable tinted(MainActivity h, int res, int colour) {
    Drawable icon = h.getDrawable(res).mutate();
    icon.setTint(colour);
    return icon;
  }

  /** A small, silent icon. The row it sits in describes its meaning. */
  static ImageView mark(MainActivity h, int res, int colour, int size) {
    ImageView view = new ImageView(h);
    view.setImageResource(res);
    view.setColorFilter(colour);
    view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    view.setLayoutParams(new LinearLayout.LayoutParams(h.dp(size), h.dp(size)));
    return view;
  }

  static int icon(String kind) {
    switch (kind) {
      case "login": return R.drawable.ic_login;
      case "folder": return R.drawable.ic_folder;
      case "card": return R.drawable.ic_card;
      case "identity": return R.drawable.ic_identity;
      case "document": return R.drawable.ic_document;
      case "note": return R.drawable.ic_note;
      case "custom": return R.drawable.ic_custom;
      case "favourites": return R.drawable.ic_favourites;
      case "authenticator": return R.drawable.ic_code;
      case "trash": return R.drawable.ic_trash;
      default: return R.drawable.ic_all;
    }
  }

  static ImageView badge(MainActivity h, String kind) {
    return badge(h, icon(kind), Palette.tile(kind));
  }

  static ImageView badge(MainActivity h, int res, int[] tile) {
    ImageView view = mark(h, res, tile[1], 40);
    view.setBackground(h.shape(tile[0], 0, 13));
    view.setScaleType(ImageView.ScaleType.CENTER);
    ((LinearLayout.LayoutParams) view.getLayoutParams()).setMarginEnd(h.dp(13));
    return view;
  }

  /** Logins and codes show their initial in a colour of their own, so a long list scans quickly. */
  static View avatar(MainActivity h, String kind, String name) {
    int first = 0;
    while (first < name.length() && !Character.isLetterOrDigit(name.codePointAt(first)))
      first += Character.charCount(name.codePointAt(first));
    if (first >= name.length() || !(kind.equals("login") || kind.equals("authenticator")))
      return badge(h, kind);
    String[] kinds = {"login", "card", "identity", "document", "note", "custom", "favourites"};
    int[] tile = Palette.tile(kinds[Math.floorMod(name.toLowerCase(Locale.ROOT).hashCode(), kinds.length)]);
    TextView view =
        h.text(new String(Character.toChars(name.codePointAt(first))).toUpperCase(Locale.ROOT), 19, tile[1]);
    view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    view.setLineSpacing(0, 1);
    view.setIncludeFontPadding(false);
    view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 19);
    view.setGravity(Gravity.CENTER);
    view.setBackground(h.shape(tile[0], 0, 13));
    view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(h.dp(40), h.dp(40));
    p.setMarginEnd(h.dp(13));
    view.setLayoutParams(p);
    return view;
  }
}
