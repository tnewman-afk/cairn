package app.cairn.notes;

import android.content.Context;
import android.os.*;
import android.view.*;
import android.widget.*;

/** Touch feedback and short in-app messages that can offer Undo. */
final class Feedback {
  private static final long SHORT_MS = 2600, ACTION_MS = 6500;

  private final MainActivity h;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private String text, action;
  private Runnable run;
  private long until;
  private View shown;

  Feedback(MainActivity h) {
    this.h = h;
  }

  static boolean vibrates(Context c) {
    return Palette.preferences(c).getBoolean("haptics", true);
  }

  private static void perform(View v, int modern, int from, int older) {
    if (v == null || !vibrates(v.getContext())) return;
    v.performHapticFeedback(Build.VERSION.SDK_INT >= from ? modern : older);
  }

  /** Something finished: copied, saved, scanned, unlocked. */
  static void confirm(View v) {
    perform(v, HapticFeedbackConstants.CONFIRM, 30, HapticFeedbackConstants.VIRTUAL_KEY);
  }

  /** Something was refused or failed. */
  static void reject(View v) {
    perform(v, HapticFeedbackConstants.REJECT, 30, HapticFeedbackConstants.LONG_PRESS);
  }

  /** A light tick for toggles and moving between pages. */
  static void tick(View v) {
    perform(v, HapticFeedbackConstants.CONTEXT_CLICK, 23, HapticFeedbackConstants.KEYBOARD_TAP);
  }

  static void hold(View v) {
    perform(v, HapticFeedbackConstants.LONG_PRESS, 1, HapticFeedbackConstants.LONG_PRESS);
  }

  /** Shows a message above the navigation bar, across page changes. */
  void show(String message, String actionLabel, Runnable onAction) {
    text = message;
    action = actionLabel;
    run = onAction;
    long length = actionLabel == null ? SHORT_MS : ACTION_MS;
    until = SystemClock.elapsedRealtime() + length;
    attach(true);
  }

  void clear() {
    handler.removeCallbacksAndMessages(null);
    until = 0;
    text = action = null;
    run = null;
    if (shown != null && shown.getParent() != null) ((ViewGroup) shown.getParent()).removeView(shown);
    shown = null;
  }

  /** Puts a message that is still current onto a page that was just built. */
  void pageChanged() {
    shown = null;
    if (text != null && SystemClock.elapsedRealtime() < until) attach(false);
  }

  private void attach(boolean arriving) {
    handler.removeCallbacksAndMessages(null);
    if (shown != null && shown.getParent() != null) ((ViewGroup) shown.getParent()).removeView(shown);
    LinearLayout bar = h.row();
    bar.setTag("message");
    bar.setBackground(h.shape(Palette.dark ? 0xffe4eae3 : 0xff26332c, 0, 16));
    bar.setPadding(h.dp(18), h.dp(6), h.dp(8), h.dp(6));
    bar.setMinimumHeight(h.dp(52));
    bar.setElevation(h.dp(6));
    TextView label = h.text(text, 15, Palette.dark ? 0xff1c2420 : 0xfff5f3ec);
    label.setPadding(0, h.dp(8), h.dp(10), h.dp(8));
    label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    bar.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    if (action != null) {
      Button b = h.compact(action, () -> {
        Runnable r = run;
        clear();
        if (r != null && h.isUnlocked()) r.run();
      });
      b.setBackground(h.controlBackground(0, 0));
      b.setTextColor(Palette.dark ? 0xff1d6a3f : 0xffa8e0c0);
      bar.addView(b);
    }
    FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    boolean wide = h.getResources().getConfiguration().screenWidthDp >= 600;
    p.leftMargin = h.dp(wide ? 104 : 14);
    p.rightMargin = h.dp(14);
    p.bottomMargin = h.dp(wide ? 20 : 96);
    h.addContentView(bar, p);
    shown = bar;
    bar.setOnApplyWindowInsetsListener((v, insets) -> {
      p.bottomMargin = h.dp(wide ? 20 : 96) + insets.getSystemWindowInsetBottom();
      v.setLayoutParams(p);
      return insets;
    });
    bar.requestApplyInsets();
    if (arriving) {
      bar.setAlpha(0);
      bar.setTranslationY(h.dp(18));
      bar.animate().alpha(1).translationY(0).setDuration(170).start();
    }
    handler.postDelayed(this::clear, Math.max(1, until - SystemClock.elapsedRealtime()));
  }
}
