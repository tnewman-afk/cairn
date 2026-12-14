package app.cairn.notes;

import android.graphics.*;
import android.os.Build;
import android.view.*;
import android.widget.*;

/** Shared, visible navigation. Contains no item contents or saved session state. */
final class AppNavigation {
  static final String[] LABELS = {"Vault", "Folders", "Notes", "Codes", "Tools"};

  static LinearLayout mount(MainActivity h, LinearLayout content, String selected) {
    boolean wide = h.getResources().getConfiguration().screenWidthDp >= 600;
    LinearLayout shell = h.column();
    shell.setBackgroundColor(MainActivity.PAPER);
    shell.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
    shell.setTag(wide ? "app-shell-wide" : "app-shell-phone");
    content.setFitsSystemWindows(false);
    content.setOnApplyWindowInsetsListener(null);
    int edge = h.dp(h.getResources().getConfiguration().screenWidthDp < 360 ? 14 : 20);
    content.setPadding(edge, h.dp(h.shortWide() ? 6 : 12), edge, h.dp(h.shortWide() ? 4 : 10));
    LinearLayout nav = wide ? h.column() : h.row();
    nav.setTag(wide ? "navigation-rail" : "bottom-navigation");
    nav.setBackgroundColor(MainActivity.WHITE);
    nav.setPadding(h.dp(4), h.dp(8), h.dp(4), h.dp(6));
    if (wide && h.getResources().getConfiguration().screenHeightDp >= 480) {
      LinearLayout.LayoutParams logo = new LinearLayout.LayoutParams(h.dp(34), h.dp(34));
      logo.gravity = Gravity.CENTER_HORIZONTAL;
      logo.topMargin = logo.bottomMargin = h.dp(15);
      nav.addView(new MainActivity.Mark(h), logo);
    }
    for (int i = 0; i < LABELS.length; i++) {
      String label = LABELS[i];
      boolean active = label.equals(selected);
      LinearLayout item = h.column();
      item.setGravity(Gravity.CENTER);
      item.setMinimumHeight(h.dp(58));
      item.setFocusable(true);
      item.setSelected(active);
      item.setContentDescription(label + (active ? ", selected" : ""));
      item.setFilterTouchesWhenObscured(true);
      item.setBackground(h.controlBackground(active ? 0xffe2ecdf : MainActivity.WHITE, 0));
      item.addView(new Icon(h, i, active), new LinearLayout.LayoutParams(h.dp(26), h.dp(26)));
      TextView text = h.text(label, 11, active ? MainActivity.GREEN : MainActivity.MUTED);
      text.setGravity(Gravity.CENTER);
      text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      if (active) text.setTypeface(null, Typeface.BOLD);
      item.addView(text);
      item.setOnClickListener(v -> {
        if (active && label.equals("Vault") && h.suite.drawer != null) h.suite.drawer.toggle();
        else h.openDestination(label);
      });
      item.setAccessibilityDelegate(
          new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                View host, android.view.accessibility.AccessibilityNodeInfo info) {
              super.onInitializeAccessibilityNodeInfo(host, info);
              info.setClassName(Button.class.getName());
            }
          });
      LinearLayout.LayoutParams p =
          wide ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
      if (wide) item.setMinimumHeight(h.dp(h.shortWide() ? 56 : 68));
      nav.addView(item, p);
    }
    if (wide) {
      ScrollView rail = UiStyle.scrollArea(new ScrollView(h));
      rail.setFillViewport(true);
      rail.addView(nav);
      shell.addView(rail, new LinearLayout.LayoutParams(h.dp(88), -1));
      shell.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
    } else {
      shell.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
      shell.addView(nav, new LinearLayout.LayoutParams(-1, -2));
    }
    shell.setOnApplyWindowInsetsListener(
        (view, insets) -> {
          shell.setPadding(
              insets.getSystemWindowInsetLeft(),
              insets.getSystemWindowInsetTop(),
              insets.getSystemWindowInsetRight(),
              insets.getSystemWindowInsetBottom());
          if (!wide) {
            View sections = shell.findViewWithTag("vault-sections");
            boolean inMenu = sections != null && sections.getVisibility() == View.VISIBLE;
            boolean keyboard = Build.VERSION.SDK_INT >= 30 && insets.isVisible(WindowInsets.Type.ime());
            nav.setVisibility(inMenu || keyboard ? View.GONE : View.VISIBLE);
          }
          return insets;
        });
    return shell;
  }

  private static final class Icon extends View {
    private final int kind, colour;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wrench = new Path();

    Icon(MainActivity h, int kind, boolean selected) {
      super(h);
      this.kind = kind;
      colour = selected ? MainActivity.GREEN : MainActivity.MUTED;
      setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      if (kind == 4) {
        wrench.moveTo(18, 3);
        wrench.lineTo(15, 6);
        wrench.lineTo(18, 9);
        wrench.lineTo(21, 6);
        wrench.cubicTo(23, 11, 18, 15, 14, 12);
        wrench.lineTo(7, 20);
        wrench.quadTo(4, 22, 3, 19);
        wrench.quadTo(3, 18, 4, 17);
        wrench.lineTo(12, 9);
        wrench.cubicTo(9, 4, 14, 1, 18, 3);
        wrench.close();
      }
    }

    @Override
    protected void onDraw(Canvas c) {
      super.onDraw(c);
      c.save();
      c.scale(getWidth() / 24f, getHeight() / 24f);
      paint.setColor(colour);
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(1.7f);
      paint.setStrokeCap(Paint.Cap.ROUND);
      paint.setStrokeJoin(Paint.Join.ROUND);
      if (kind == 0) {
        c.drawRoundRect(4, 4, 20, 20, 4, 4, paint);
        c.drawCircle(12, 11, 2, paint);
        c.drawLine(12, 13, 12, 16, paint);
      } else if (kind == 1) {
        c.drawRoundRect(2, 7, 22, 20, 2, 2, paint);
        c.drawLine(3, 7, 3, 4, paint);
        c.drawLine(3, 4, 10, 4, paint);
        c.drawLine(10, 4, 13, 7, paint);
      } else if (kind == 2) {
        c.drawRoundRect(5, 3, 19, 21, 2, 2, paint);
        c.drawLine(8, 8, 16, 8, paint);
        c.drawLine(8, 12, 16, 12, paint);
        c.drawLine(8, 16, 13, 16, paint);
      } else if (kind == 3) {
        for (int y = 7; y <= 17; y += 7)
          for (int x = 5; x <= 19; x += 7) c.drawCircle(x, y, 1.5f, paint);
      } else if (kind == 4) {
        c.drawPath(wrench, paint);
      } else {
        c.drawCircle(12, 12, 3, paint);
        c.drawCircle(12, 12, 8, paint);
        for (int n = 0; n < 8; n++) {
          c.save();
          c.rotate(n * 45, 12, 12);
          c.drawLine(12, 1, 12, 5, paint);
          c.restore();
        }
      }
      c.restore();
    }
  }
}
