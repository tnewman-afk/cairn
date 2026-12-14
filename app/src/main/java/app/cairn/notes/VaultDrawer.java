package app.cairn.notes;

import android.graphics.Typeface;
import android.os.Build;
import android.view.*;
import android.widget.*;
import java.util.function.*;

/** Vault sections replace the whole app surface on phones, or dock beside a tablet list. */
final class VaultDrawer {
  private final MainActivity host;
  private final boolean docked;
  private final ImageButton toggle;
  private final LinearLayout menu, rail;
  private View current;
  private boolean open;

  VaultDrawer(MainActivity h, LinearLayout content, String active, String[] sections,
      Function<String, String> name, ToIntFunction<String> count, Consumer<String> choose,
      boolean expanded) {
    host = h;
    android.content.res.Configuration config = h.getResources().getConfiguration();
    docked = config.screenWidthDp >= 840 && config.screenHeightDp >= 600;
    rail = docked ? h.row() : new VaultSwipeLayout(h, false, () -> setOpen(true));
    h.root.addView(rail, new LinearLayout.LayoutParams(-1, 0, 1));
    rail.addView(content, new LinearLayout.LayoutParams(0, -1, 1));

    toggle = Symbols.action(h, R.drawable.ic_menu, "Open vault sections", this::toggle);
    toggle.setTag("vault-toggle");
    LinearLayout top = h.row();
    top.addView(toggle);
    TextView heading = h.heading(name.apply(active), 28);
    heading.setPadding(h.dp(6), 0, 0, 0);
    top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    h.headerActions(top, true);
    content.addView(top);
    h.gap(content, h.shortWide() ? 4 : 12);

    menu = docked ? h.column() : new VaultSwipeLayout(h, true, () -> setOpen(false));
    menu.setTag("vault-sections");
    menu.setFilterTouchesWhenObscured(true);
    if (Build.VERSION.SDK_INT >= 28) menu.setAccessibilityPaneTitle("Vault sections");
    LinearLayout bar = h.row();
    if (!docked) bar.addView(Symbols.action(h, R.drawable.ic_back, "Close vault sections", this::dismiss));
    TextView title = h.heading(docked ? "Sections" : "Vault", docked ? 22 : 32);
    title.setPadding(h.dp(8), 0, 0, 0);
    bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    if (docked) bar.addView(Symbols.action(h, R.drawable.ic_close, "Close vault sections", this::dismiss));
    else h.headerActions(bar, true);
    menu.addView(bar);
    h.gap(menu, h.shortWide() || docked ? 6 : 14);
    ScrollView scroll = new ScrollView(h);
    scroll.setDefaultFocusHighlightEnabled(false);
    scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
    scroll.setFillViewport(true);
    menu.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout rows = h.column();
    scroll.addView(rows);
    boolean grid = !docked && config.screenWidthDp >= 600 && config.fontScale <= 1.35f;
    int columns = grid ? (config.screenWidthDp >= 740 && h.shortWide()
        && config.fontScale <= 1.1f ? 3 : 2) : 1;
    LinearLayout group = null;
    boolean compact = docked && config.screenHeightDp < 800;
    int column = 0;
    for (String id : sections) {
      if (columns != 3 && (id.equals("login") || id.equals("trash"))) {
        h.gap(rows, h.shortWide() || compact ? 6 : 12);
        if (id.equals("login") && !h.shortWide() && !compact) {
          TextView label = h.text("ITEM TYPES", 12, MainActivity.MUTED);
          label.setTypeface(null, Typeface.BOLD);
          label.setLetterSpacing(.09f);
          label.setPadding(h.dp(12), h.dp(6), 0, h.dp(9));
          if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
          rows.addView(label);
        }
        column = 0;
      }
      if (column == 0) {
        group = h.row();
        rows.addView(group);
      }
      boolean selected = active.equals(id);
      LinearLayout row = h.row();
      int height = compact ? 48 : columns == 3 ? 68 : h.shortWide() ? 54 : docked ? 58 : 66;
      int inset = h.dp(compact ? 4 : 7);
      row.setMinimumHeight(h.dp(height));
      row.setPadding(h.dp(12), inset, h.dp(14), inset);
      row.setSelected(selected);
      row.setFocusable(true);
      row.setFilterTouchesWhenObscured(true);
      row.setBackground(h.controlBackground(selected ? 0xffdcecdf : MainActivity.WHITE, 0));
      int total = count.applyAsInt(id);
      String text = name.apply(id);
      row.setContentDescription(text + ", " + total + (total == 1 ? " item" : " items"));
      row.addView(Symbols.badge(h, id));
      TextView label = h.text(text, docked || columns == 3 ? 15 : 17, selected ? MainActivity.GREEN : MainActivity.INK);
      label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
      if (selected && columns != 3) {
        ImageView check = new ImageView(h);
        check.setImageResource(R.drawable.ic_check);
        check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(check, new LinearLayout.LayoutParams(h.dp(20), h.dp(20)));
      }
      TextView number = h.text(String.valueOf(total), 15, MainActivity.MUTED);
      number.setPadding(h.dp(10), 0, 0, 0);
      row.addView(number);
      row.setOnClickListener(v -> {
        if (!selected) choose.accept(id);
        else if (!docked) dismiss();
      });
      if (selected) current = row;
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
      if (column > 0) params.setMarginStart(h.dp(8));
      params.bottomMargin = h.dp(compact ? 2 : 4);
      group.addView(row, params);
      column = (column + 1) % columns;
    }
    if (docked) {
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(h.dp(264), -1);
      params.setMarginEnd(h.dp(20));
      rail.addView(menu, 0, params);
    } else {
      int edge = h.dp(config.screenWidthDp < 360 ? 14 : 20);
      menu.setPadding(edge, h.dp(10), edge, h.dp(12));
      h.windowRoot.addView(menu, new LinearLayout.LayoutParams(-1, -1));
    }
    display(docked && expanded);
  }

  private void display(boolean value) {
    open = value;
    String description = value ? "Collapse vault sections" : "Open vault sections";
    toggle.setContentDescription(description);
    toggle.setTooltipText(description);
    menu.setVisibility(value ? View.VISIBLE : View.GONE);
    if (!docked) {
      // Remove the list and global navigation from layout, focus order and accessibility.
      LinearLayout shell = host.windowRoot;
      for (int i = 0; i < shell.getChildCount(); i++) {
        View child = shell.getChildAt(i);
        if (child != menu) child.setVisibility(value ? View.GONE : View.VISIBLE);
      }
      shell.requestApplyInsets();
    }
  }

  private void setOpen(boolean value) {
    host.hideKeyboard();
    display(value);
    if (docked) host.suite.sectionsExpanded = value;
    else {
      VaultSwipeLayout arriving = (VaultSwipeLayout) (value ? menu : rail);
      VaultSwipeLayout leaving = (VaultSwipeLayout) (value ? rail : menu);
      leaving.resetMotion();
      arriving.enter();
    }
    View target = value ? current : toggle;
    if (target != null && !menu.isInTouchMode()) target.requestFocus();
    else if (!value) toggle.requestFocusFromTouch();
  }

  boolean fullScreen() { return open && !docked; }

  boolean dismiss() {
    if (!open) return false;
    setOpen(false);
    return true;
  }

  void toggle() { setOpen(!open); }
}
