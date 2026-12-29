package app.cairn.notes;

import android.graphics.*;
import android.view.View;

/** Time left for a login code: a ring that empties and warms in colour for the last seconds. */
final class CodeRing extends View {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private int left = 1, period = 30;

  CodeRing(MainActivity h) {
    super(h);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  void set(int secondsLeft, int of) {
    if (left == secondsLeft && period == of) return;
    left = secondsLeft;
    period = of;
    invalidate();
  }

  static int colour(int left) {
    return left <= 5 ? Palette.RED : left <= 10 ? Palette.AMBER : Palette.GREEN;
  }

  @Override
  protected void onDraw(Canvas c) {
    float size = Math.min(getWidth(), getHeight()), stroke = size * .09f, pad = stroke;
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(stroke);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setColor(Palette.LINE);
    c.drawArc(pad, pad, size - pad, size - pad, 0, 360, false, paint);
    paint.setColor(colour(left));
    c.drawArc(pad, pad, size - pad, size - pad, -90, 360f * left / period, false, paint);
    paint.setStyle(Paint.Style.FILL);
    paint.setTextAlign(Paint.Align.CENTER);
    paint.setTextSize(size * .36f);
    paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    c.drawText(String.valueOf(left), size / 2, size / 2 - (paint.ascent() + paint.descent()) / 2, paint);
  }
}
