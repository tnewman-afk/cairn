package app.cairn.notes;

import android.app.AlertDialog;
import android.graphics.drawable.InsetDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;

/** A list of actions with icons, rising from the bottom of the screen on phones. */
final class Sheet {
  private static final class Choice {
    final int icon;
    final String label, detail;
    final Runnable run;
    final boolean danger;

    Choice(int icon, String label, String detail, Runnable run, boolean danger) {
      this.icon = icon;
      this.label = label;
      this.detail = detail;
      this.run = run;
      this.danger = danger;
    }
  }

  private final MainActivity h;
  private final String title;
  private final List<Choice> choices = new ArrayList<>();

  Sheet(MainActivity h, String title) {
    this.h = h;
    this.title = title;
  }

  Sheet add(int icon, String label, String detail, Runnable run) {
    choices.add(new Choice(icon, label, detail, run, false));
    return this;
  }

  Sheet danger(int icon, String label, String detail, Runnable run) {
    choices.add(new Choice(icon, label, detail, run, true));
    return this;
  }

  void show() {
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(14), h.dp(18), h.dp(14), h.dp(14));
    TextView heading = h.heading(title, 22);
    heading.setPadding(h.dp(8), 0, h.dp(8), h.dp(10));
    heading.setMaxLines(2);
    heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
    panel.addView(heading);
    ScrollView scroll = UiStyle.scrollArea(new ScrollView(h));
    scroll.addView(panel);
    AlertDialog dialog = new AlertDialog.Builder(h).setView(scroll).create();
    for (Choice c : choices) {
      LinearLayout row = h.row();
      row.setMinimumHeight(h.dp(c.detail.isEmpty() ? 54 : 64));
      row.setPadding(h.dp(8), h.dp(6), h.dp(8), h.dp(6));
      row.setBackground(h.controlBackground(0, 0));
      row.addView(Symbols.badge(h, c.icon, Palette.tile(c.danger ? "trash" : "login")));
      LinearLayout words = h.column();
      words.addView(h.text(c.label, 16, c.danger ? Palette.RED : Palette.INK));
      if (!c.detail.isEmpty()) words.addView(h.text(c.detail, 13, Palette.MUTED));
      row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
      row.setFocusable(true);
      row.setFilterTouchesWhenObscured(true);
      row.setContentDescription(c.detail.isEmpty() ? c.label : c.label + ". " + c.detail);
      row.setAccessibilityDelegate(
          new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                View host, android.view.accessibility.AccessibilityNodeInfo info) {
              super.onInitializeAccessibilityNodeInfo(host, info);
              info.setClassName(Button.class.getName());
            }
          });
      row.setOnClickListener(
          v -> {
            h.stayAwake();
            dialog.dismiss();
            c.run.run();
          });
      panel.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }
    h.secureDialog(dialog);
    Window w = dialog.getWindow();
    if (w != null && h.getResources().getConfiguration().screenWidthDp < 600) {
      w.setGravity(Gravity.BOTTOM);
      w.setBackgroundDrawable(new InsetDrawable(h.shape(Palette.dark ? 0xff1f2823 : Palette.WHITE, 0, 26), h.dp(10)));
      w.setLayout(-1, -2);
    }
  }
}
