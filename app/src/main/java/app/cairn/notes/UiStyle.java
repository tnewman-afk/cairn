package app.cairn.notes;

import android.view.*;
import android.widget.*;

final class UiStyle {
  private UiStyle() {}

  static void flatControl(View view) {
    // A custom rounded background must not retain the platform button's raised-state animator.
    view.setStateListAnimator(null);
    view.setElevation(0);
    view.setTranslationZ(0);
    view.setBackgroundTintList(null);
  }

  static <T extends View> T scrollArea(T view) {
    view.setVerticalScrollBarEnabled(false);
    view.setHorizontalScrollBarEnabled(false);
    view.setVerticalFadingEdgeEnabled(false);
    view.setHorizontalFadingEdgeEnabled(false);
    view.setOverScrollMode(View.OVER_SCROLL_NEVER);
    view.setScrollIndicators(0);
    return view;
  }

  static void dialogContents(View view) {
    if (view instanceof Button || view instanceof EditText) flatControl(view);
    if (view instanceof ScrollView
        || view instanceof HorizontalScrollView
        || view instanceof AbsListView
        || view instanceof EditText) scrollArea(view);
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) dialogContents(group.getChildAt(i));
    }
  }
}
