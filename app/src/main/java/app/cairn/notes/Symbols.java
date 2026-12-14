package app.cairn.notes;

import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.*;

/** Shared line icons. Decorative badges never become an extra accessibility stop. */
final class Symbols {
  private Symbols() {}

  static ImageButton action(MainActivity h, int icon, String description, Runnable click) {
    ImageButton b = new ImageButton(h);
    b.setImageResource(icon);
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
    Drawable icon = h.getDrawable(res);
    icon.setBounds(0, 0, h.dp(size), h.dp(size));
    field.setCompoundDrawablesRelative(icon, null, null, null);
    field.setCompoundDrawablePadding(h.dp(9));
  }

  static ImageView badge(MainActivity h, String kind) {
    int colour = 0xff225840, fill = 0xffe3eee4, res;
    switch (kind) {
      case "login": res = R.drawable.ic_login; break;
      case "folder": res = R.drawable.ic_folder; fill = 0xfff6ecd4; colour = 0xff855920; break;
      case "card": res = R.drawable.ic_card; fill = 0xffe2edf6; colour = 0xff275574; break;
      case "identity": res = R.drawable.ic_identity; fill = 0xffefe7f5; colour = 0xff68458a; break;
      case "document": res = R.drawable.ic_document; fill = 0xfff7e8dc; colour = 0xff914721; break;
      case "note": res = R.drawable.ic_note; fill = 0xffdbefec; colour = 0xff16645b; break;
      case "custom": res = R.drawable.ic_custom; fill = 0xffe8eaf3; colour = 0xff485182; break;
      case "favourites": res = R.drawable.ic_favourites; fill = 0xfff9edcf; colour = 0xff85500c; break;
      case "trash": res = R.drawable.ic_trash; fill = 0xfff8e5df; colour = MainActivity.RED; break;
      default: res = R.drawable.ic_all;
    }
    ImageView view = new ImageView(h);
    view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    view.setBackground(h.shape(fill, 0, 13));
    view.setImageResource(res);
    view.setColorFilter(colour);
    view.setScaleType(ImageView.ScaleType.CENTER);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(h.dp(40), h.dp(40));
    params.setMarginEnd(h.dp(13));
    view.setLayoutParams(params);
    return view;
  }
}
