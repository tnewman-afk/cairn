package app.cairn.notes;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Black-box launcher smoke for an R8 build installed over the emulator fixture. No app internals. */
public final class LauncherChecks extends Instrumentation {
  private Activity activity;
  private File dir;
  private final ArrayList<String> passes = new ArrayList<>();

  @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

  @Override public void onStart() {
    Bundle result = new Bundle();
    try {
      if (!Build.HARDWARE.equals("ranchu") && !Build.HARDWARE.equals("goldfish"))
        throw new AssertionError("Emulator required");
      dir = getTargetContext().getExternalFilesDir("ui-checks");
      try (BufferedReader file = new BufferedReader(new FileReader(new File(dir, "results.txt")))) {
        if (!file.readLine().startsWith("Cairn emulator checks passed"))
          throw new AssertionError("Run EmulatorChecks first");
      }
      // EmulatorChecks accepted the one-time copy explanation. Bring it back for this run.
      getTargetContext().getSharedPreferences("cairn_ui", Context.MODE_PRIVATE)
          .edit().remove("copy_explained").commit();
      UiAutomation service = getUiAutomation();
      AccessibilityServiceInfo info = service.getServiceInfo();
      info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
      service.setServiceInfo(info);
      Intent intent = getTargetContext().getPackageManager()
          .getLaunchIntentForPackage(getTargetContext().getPackageName());
      activity = startActivitySync(Objects.requireNonNull(intent));
      waitForIdleSync();
      waitFor(() -> find("Unlock notebook") != null, "Launcher opens locked");
      runOnMainSync(() -> {
        EditText password = (EditText) locate(activity.getWindow().getDecorView(), "Password");
        password.setText("Emulator only testing password 123");
      });
      click("Unlock notebook");
      waitFor(() -> find("Emulator note") != null, "Opens previous encrypted fixture");
      click("Vault");
      boolean tablet = find("Collapse vault sections") != null;
      if (!tablet) {
        checkSwipe();
        tap("Open vault sections");
      }
      waitFor(() -> find("Close vault sections") != null
          && (tablet || find("Add login") == null), "Sections open with one tap");
      SystemClock.sleep(300);
      snapshot("launcher-sections");
      tap("Secure notes");
      waitFor(() -> find("Emulator note") != null, "Section opens with one tap");
      click("Emulator note");
      waitFor(() -> find("North path\nMeet at noon · café") != null, "Secure note keeps saved text");
      click("Open in Notes");
      waitFor(() -> find("Copy note") != null, "Opens the same note in Notes");
      snapshot("launcher-editor");
      EditText body = (EditText)find("Start writing…");
      int[] point = new int[2];
      runOnMainSync(() -> {
        body.getLocationOnScreen(point);
        point[0] += body.getTotalPaddingLeft() + (int) body.getLayout().getPrimaryHorizontal(2);
        point[1] += body.getTotalPaddingTop() + body.getLineHeight()/2;
      });
      long start = SystemClock.uptimeMillis();
      touch(point, start, MotionEvent.ACTION_DOWN);
      SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 270);
      touch(point, start, MotionEvent.ACTION_UP);
      waitFor(() -> action("Copy") != null, "Long press offers native Copy");
      if (action("Share") != null || action("Cut") != null)
        throw new AssertionError("Unexpected action in selection menu");
      press("Copy");
      waitFor(() -> action("Cancel") != null, "Native Copy opens the first-copy warning");
      press("Copy");
      waitFor(() -> {
        ClipData clip = getTargetContext().getSystemService(ClipboardManager.class).getPrimaryClip();
        return clip != null && "North".contentEquals(clip.getItemAt(0).getText())
            && clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE");
      }, "Long-press Copy exports only the selected word as sensitive");
      click("Done");
      click("Vault");
      click("Lock");
      waitFor(() -> find("Unlock notebook") != null, "Manual lock closes the session");
      runOnMainSync(() -> {
        EditText password = (EditText) locate(activity.getWindow().getDecorView(), "Password");
        password.setText("Emulator only testing password 123");
      });
      click("Unlock notebook");
      waitFor(() -> find("Tools") != null, "Passkeys are reachable after unlocking");
      click("Tools");
      click("Passkeys");
      waitFor(() -> action("Open provider settings") != null, "System provider settings are available");
      waitFor(() -> action("Restore from backup") != null, "Passkey restore is available");
      waitFor(() -> action("Check browser handoff") != null, "Handoff check is available");
      press("Check browser handoff");
      waitFor(() -> action("Stop check") != null, "Handoff check starts on demand");
      press("Stop check");
      waitFor(() -> action("Check browser handoff") != null, "Handoff check can be stopped");
      press("Open provider settings");
      waitFor(() -> {
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        return root != null && "com.android.settings".contentEquals(root.getPackageName());
      }, "Android opens system provider settings");
      // Leave with Back without changing any provider selections.
      if (!service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
        throw new AssertionError("System Back failed");
      waitFor(() -> action("Check again") != null, "Cairn rechecks on return from Settings");
      press("Check again");
      waitFor(() -> action("Passkey service   ·   Off") != null,
          "Leaving Settings without changes does not imply an enabled passkey service");
      result.putString("status", "passed");
    } catch (Throwable failure) {
      passes.add("FAIL " + failure.getClass().getSimpleName() + " at " + failure.getStackTrace()[0]);
      result.putString("status", "failed");
    }
    result.putString("stream", String.join("\n", passes) + "\n");
    finish("passed".equals(result.getString("status")) ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
  }

  private void waitFor(BooleanSupplier check, String message) {
    long end = SystemClock.elapsedRealtime() + 15000;
    while (!check.getAsBoolean() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100);
    if (!check.getAsBoolean()) { passes.add("FAILED " + message); throw new AssertionError(); }
    passes.add("PASS " + message);
    waitForIdleSync();
  }

  private void touch(int[] p, long down, int action) {
    MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, p[0], p[1], 0);
    e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    getUiAutomation().injectInputEvent(e, true);
    e.recycle();
  }

  private AccessibilityNodeInfo action(String label) {
    for (AccessibilityWindowInfo w : getUiAutomation().getWindows()) {
      AccessibilityNodeInfo root = w.getRoot();
      if (root == null) continue;
      for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByText(label))
        if (n.getText() != null && label.equalsIgnoreCase(n.getText().toString())) return n;
    }
    return null;
  }

  private void press(String label) {
    AccessibilityNodeInfo node = action(label);
    while (node != null && !node.isClickable()) node = node.getParent();
    if (node == null || !node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
      throw new AssertionError();
    waitForIdleSync();
  }

  private View locate(View v, String label) {
    if (v.getVisibility() != View.VISIBLE) return null;
    if (v instanceof ImageButton && label.equals(v.getContentDescription())) return v;
    if (v instanceof TextView && label.contentEquals(((TextView)v).getText())) return v;
    if (v instanceof EditText && label.equals(((EditText)v).getHint())) return v;
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup)v;
      for (int k = 0; k < group.getChildCount(); k++) {
        View found = locate(group.getChildAt(k), label);
        if (found != null) return found;
      }
    }
    return null;
  }

  private View find(String label) {
    AtomicReference<View> result = new AtomicReference<>();
    runOnMainSync(() -> result.set(locate(activity.getWindow().getDecorView(), label)));
    return result.get();
  }

  private void checkSwipe() {
    View decor = activity.getWindow().getDecorView();
    View picker = decor.findViewWithTag("vault-sections");
    java.util.concurrent.atomic.AtomicBoolean moving = new java.util.concurrent.atomic.AtomicBoolean();
    ViewTreeObserver.OnPreDrawListener sample = () -> {
      if (picker.isShown() && picker.getTranslationX() > 0
          && picker.getAlpha() > .25f && picker.getAlpha() < 1f) moving.set(true);
      return true;
    };
    runOnMainSync(() -> decor.getViewTreeObserver().addOnPreDrawListener(sample));
    try {
      drag(decor, .75f, .24f);
      waitFor(() -> {
        java.util.concurrent.atomic.AtomicBoolean settled = new java.util.concurrent.atomic.AtomicBoolean();
        runOnMainSync(() -> settled.set(picker.isShown() && picker.getTranslationX() == 0
            && picker.getAlpha() == 1f));
        return settled.get();
      }, "Swipe left settles on fully visible sections");
      if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
        if (!moving.get()) throw new AssertionError("No intermediate frame");
        passes.add("PASS Partial opacity and horizontal motion observed together");
      }
    } finally {
      runOnMainSync(() -> decor.getViewTreeObserver().removeOnPreDrawListener(sample));
    }
    drag(decor, .23f, .76f);
    waitFor(() -> find("Open vault sections") != null, "Swipe right restores the list");
    SystemClock.sleep(300);
  }

  private void drag(View decor, float start, float end) {
    long time = SystemClock.uptimeMillis();
    for (int k = 0; k <= 12; k++) {
      int x = Math.round(decor.getWidth() * (start + (end - start) * k / 12));
      touch(new int[] {x, decor.getHeight() / 2}, time,
          k == 0 ? MotionEvent.ACTION_DOWN : k == 12 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE);
      SystemClock.sleep(16);
    }
    waitForIdleSync();
  }

  private void tap(String label) {
    View view = Objects.requireNonNull(find(label));
    runOnMainSync(() -> view.requestRectangleOnScreen(
        new Rect(0, 0, view.getWidth(), view.getHeight()), true));
    waitForIdleSync();
    int[] center = new int[2];
    runOnMainSync(() -> {
      Rect visible = new Rect();
      if (!view.getGlobalVisibleRect(visible)) throw new AssertionError("No visible tap target");
      center[0] = visible.centerX();
      center[1] = visible.centerY();
    });
    long time = SystemClock.uptimeMillis();
    touch(center, time, MotionEvent.ACTION_DOWN);
    touch(center, time, MotionEvent.ACTION_UP);
    waitForIdleSync();
  }

  private void click(String label) {
    View v = Objects.requireNonNull(find(label));
    runOnMainSync(() -> {
      // A tap on a label reaches the nearest clickable view around it, such as its row.
      View target = v;
      while (!target.isClickable() && target.getParent() instanceof View) target = (View)target.getParent();
      if (!target.isClickable()) throw new AssertionError("Not clickable: " + label);
      target.performClick();
    });
    waitForIdleSync();
  }

  private void snapshot(String name) throws Exception {
    AtomicReference<Bitmap> image = new AtomicReference<>();
    runOnMainSync(() -> {
      View view = activity.getWindow().getDecorView();
      Bitmap b = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
      view.draw(new Canvas(b));
      image.set(b);
    });
    try (OutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
      image.get().compress(Bitmap.CompressFormat.PNG, 100, out);
    } finally { image.get().recycle(); }
  }
}
