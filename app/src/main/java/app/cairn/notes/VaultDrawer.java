package app.cairn.notes;

import android.os.Build;
import android.view.*;
import android.widget.*;
import java.util.function.*;

/** A docked pane on tablets, and a dismissible overlay within the secure window on phones. */
final class VaultDrawer {
  private final MainActivity host;
  private final LinearLayout content, rail;
  private final FrameLayout frame;
  private final View global;
  private final boolean docked;
  private final Button toggle;
  private final ScrollView menu;
  private final View scrim;
  private View current;
  private boolean open;

  VaultDrawer(MainActivity h, LinearLayout content, String active, String[] sections,
      Function<String, String> name, ToIntFunction<String> count, Consumer<String> choose,
      boolean expanded) {
    this.host = h;
    this.content = content;
    int width = h.getResources().getConfiguration().screenWidthDp;
    docked = width >= 840;
    global = h.windowRoot.findViewWithTag(width >= 600 ? "navigation-rail" : "bottom-navigation");
    frame = new FrameLayout(h);
    rail = h.row();
    h.root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
    frame.addView(rail, new FrameLayout.LayoutParams(-1, -1));
    rail.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
    toggle = h.compact("☰", () -> setOpen(!open));
    toggle.setTextSize(21);
    toggle.setTag("vault-toggle");
    LinearLayout top = h.row();
    top.addView(toggle);
    top.addView(new View(h), new LinearLayout.LayoutParams(h.dp(12), 1));
    top.addView(h.heading(name.apply(active), 25), new LinearLayout.LayoutParams(0, -2, 1));
    if (h.shortWide()) h.headerActions(top, true);
    content.addView(top);
    menu = new ScrollView(h);
    menu.setTag("vault-sections");
    menu.setBackground(h.shape(MainActivity.WHITE, MainActivity.LINE, 18));
    menu.setFillViewport(true);
    menu.setClickable(true);
    if (Build.VERSION.SDK_INT >= 28) menu.setAccessibilityPaneTitle("Vault sections");
    LinearLayout rows = h.column();
    rows.setPadding(h.dp(10), h.dp(10), h.dp(10), h.dp(14));
    LinearLayout header = h.row();
    header.addView(h.heading("Sections", 21), new LinearLayout.LayoutParams(0, -2, 1));
    Button close = h.compact("×", () -> setOpen(false));
    close.setContentDescription("Close vault sections");
    close.setTextSize(21);
    header.addView(close);
    rows.addView(header);
    h.gap(rows, 8);
    for (String id : sections) {
      if (id.equals("login") || id.equals("trash")) {
        h.gap(rows, 6);
        h.line(rows);
        h.gap(rows, 6);
      }
      boolean selected = active.equals(id);
      LinearLayout row = h.row();
      row.setMinimumHeight(h.dp(50));
      row.setPadding(h.dp(12), h.dp(6), h.dp(12), h.dp(6));
      row.setSelected(selected);
      row.setFocusable(true);
      row.setFocusableInTouchMode(true);
      row.setFilterTouchesWhenObscured(true);
      row.setBackground(h.controlBackground(selected ? 0xffe2ecdf : MainActivity.WHITE, 0));
      int total = count.applyAsInt(id);
      String title = name.apply(id);
      row.setContentDescription(title + ", " + total + (total == 1 ? " item" : " items"));
      TextView label = h.text(title, 15, selected ? MainActivity.GREEN : MainActivity.INK);
      if (selected) label.setTypeface(null, android.graphics.Typeface.BOLD);
      row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
      row.addView(h.text(String.valueOf(total), 13, MainActivity.MUTED));
      row.setOnClickListener(v -> {
        if (!selected) choose.accept(id);
        else if (!docked) setOpen(false);
      });
      if (selected) current = row;
      rows.addView(row);
    }
    menu.addView(rows);
    scrim = new View(h);
    scrim.setBackground(h.shape(0x65222b25, 0, 18));
    scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    scrim.setOnClickListener(v -> setOpen(false));
    if (docked) {
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(h.dp(222), -1);
      params.rightMargin = h.dp(18);
      rail.addView(menu, 0, params);
    } else {
      frame.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
      frame.addView(menu, new FrameLayout.LayoutParams(h.dp(Math.min(300,
          width - (width >= 600 ? 164 : 84))), -1, Gravity.START));
    }
    display(docked && expanded);
  }

  private void display(boolean value) {
    open = value;
    toggle.setContentDescription(value ? "Collapse vault sections" : "Open vault sections");
    menu.setVisibility(value ? View.VISIBLE : View.GONE);
    if (!docked) {
      scrim.setVisibility(value ? View.VISIBLE : View.GONE);
      for (View v : new View[] {content, global}) {
        if (v == null) continue;
        v.setImportantForAccessibility(value ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        ((ViewGroup) v).setDescendantFocusability(value ? ViewGroup.FOCUS_BLOCK_DESCENDANTS
            : ViewGroup.FOCUS_BEFORE_DESCENDANTS);
      }
    }
  }

  private void setOpen(boolean value) {
    host.hideKeyboard();
    display(value);
    if (docked) host.suite.sectionsExpanded = value;
    View target = value ? current : toggle;
    if (target != null) target.requestFocusFromTouch();
  }

  boolean dismiss() {
    if (open) setOpen(false);
    else return false;
    return true;
  }

  void toggle() { setOpen(!open); }
}
