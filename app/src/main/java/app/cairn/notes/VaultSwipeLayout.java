package app.cairn.notes;

import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.LinearLayout;

/** Horizontal page gesture confined to the undocked Vault and its section picker. */
final class VaultSwipeLayout extends LinearLayout {
  private static final PathInterpolator EASE = new PathInterpolator(.2f, 0f, .2f, 1f);
  private final MainActivity host;
  private final int direction, slop;
  private final Runnable switchPage;
  private boolean tracking, dragging;
  private float startX, startY;

  VaultSwipeLayout(MainActivity host, boolean picker, Runnable switchPage) {
    super(host);
    this.host = host;
    this.switchPage = switchPage;
    direction = picker ? 1 : -1;
    slop = ViewConfiguration.get(host).getScaledTouchSlop();
    setOrientation(picker ? VERTICAL : HORIZONTAL);
    setFilterTouchesWhenObscured(true);
  }

  void resetMotion() {
    tracking = dragging = false;
    animate().cancel();
    setTranslationX(0);
    setAlpha(1);
  }

  void enter() {
    resetMotion();
    if (!ValueAnimator.areAnimatorsEnabled() || !host.windowRoot.isLaidOut()) return;
    setTranslationX(direction * host.dp(54));
    setAlpha(.25f);
    settle(230);
  }

  private void settle(long duration) {
    animate().translationX(0).alpha(1).setDuration(duration).setInterpolator(EASE).start();
  }

  private boolean canStart(MotionEvent event) {
    if (event.getPointerCount() != 1 || !host.isUnlocked()) return false;
    // Reserve both system Back edges. Never grab text or its selection handles.
    int margin = host.dp(32);
    float x = event.getX();
    if (x < margin || x > getWidth() - margin) return false;
    View search = findViewWithTag("local-search");
    if (search == null) return true;
    Rect bounds = new Rect();
    search.getDrawingRect(bounds);
    offsetDescendantRectToMyCoords(search, bounds);
    bounds.inset(-slop, -slop);
    return !bounds.contains((int)x, (int)event.getY());
  }

  private float distance(MotionEvent event) {
    return direction * (event.getRawX() - startX);
  }

  private boolean claim(MotionEvent event) {
    if (!tracking) return false;
    float dx = distance(event);
    float dy = Math.abs(event.getRawY() - startY);
    if (Math.max(Math.abs(dx), dy) <= slop) return false;
    // Commit to the first meaningful axis. Vertical scrolling stays with the child.
    tracking = false;
    dragging = dx > 1.6f * dy;
    if (dragging) animate().cancel();
    return dragging;
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent event) {
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        dragging = false;
        tracking = canStart(event);
        startX = event.getRawX();
        startY = event.getRawY();
        break;
      case MotionEvent.ACTION_MOVE:
        return claim(event);
      default:
        tracking = false;
    }
    return false;
  }

  @Override public boolean onTouchEvent(MotionEvent event) {
    // Empty space has no child touch target, so handle the same gesture here as well.
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        return tracking;
      case MotionEvent.ACTION_MOVE:
        if ((dragging || claim(event)) && ValueAnimator.areAnimatorsEnabled()) {
          float progress = Math.min(1f, Math.max(0f, distance(event) / host.dp(110)));
          setTranslationX(direction * host.dp(28) * progress);
          setAlpha(1f - .32f * progress);
        }
        break;
      case MotionEvent.ACTION_UP:
        if (dragging && distance(event) >= Math.min(getWidth() * .2f, host.dp(84))
            && distance(event) > Math.abs(event.getRawY() - startY)
            && host.isUnlocked() && isShown()) {
          switchPage.run();
          break;
        }
        // Fall through to spring back after a short or reversed swipe.
      case MotionEvent.ACTION_CANCEL:
      case MotionEvent.ACTION_POINTER_DOWN:
        if (dragging) settle(150);
        tracking = dragging = false;
        break;
    }
    return true;
  }
}
