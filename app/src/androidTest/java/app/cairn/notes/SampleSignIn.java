package app.cairn.notes;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.widget.*;

/** A plain sign-in screen with made-up fields. Start it with {@code --ez signup true} to register instead. */
public final class SampleSignIn extends Activity {
  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    boolean signup = getIntent().getBooleanExtra("signup", false);
    LinearLayout page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    page.setFitsSystemWindows(true);
    TextView title = new TextView(this);
    title.setText(signup ? "Create your account" : "Sign in to Harbour Books");
    title.setTextSize(24);
    page.addView(title);
    // The account field has no autofill hint, as in many real apps.
    field(page, "Account", InputType.TYPE_CLASS_TEXT);
    EditText password = field(page, "Secret word", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    if (signup) {
      password.setAutofillHints("newPassword");
      field(page, "Repeat secret word", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
          .setAutofillHints("newPassword");
    }
    Button go = new Button(this);
    go.setText("Continue");
    // Like many apps, this keeps the screen open and swaps what is on it.
    go.setOnClickListener(v -> {
      page.removeAllViews();
      title.setText("Signed in");
      page.addView(title);
    });
    page.addView(go);
    setContentView(page);
  }

  private EditText field(LinearLayout page, String hint, int type) {
    EditText e = new EditText(this);
    e.setHint(hint);
    e.setInputType(type);
    e.setSingleLine(true);
    if ((type & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_PASSWORD)
      e.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
    page.addView(e);
    return e;
  }
}
