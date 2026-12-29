package app.cairn.notes;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.CancellationSignal;
import android.os.Build;
import android.widget.inline.InlinePresentationSpec;
import androidx.autofill.inline.UiVersions;
import androidx.autofill.inline.v1.InlineSuggestionUi;
import android.service.autofill.*;
import android.widget.RemoteViews;
import java.util.concurrent.atomic.AtomicInteger;

public final class CairnAutofillService extends AutofillService {
  private static final AtomicInteger REQUEST = new AtomicInteger();

  @Override
  public void onFillRequest(FillRequest request, CancellationSignal signal, FillCallback callback) {
    try {
      if (signal.isCanceled() || request.getFillContexts().isEmpty()) {
        callback.onSuccess(null);
        return;
      }
      if (!new VaultStore(this).exists()) {
        callback.onSuccess(null);
        return;
      }
      AutofillTargets t =
          AutofillTargets.read(
              this,
              request.getFillContexts().get(request.getFillContexts().size() - 1).getStructure());
      if (t == null) {
        callback.onSuccess(null);
        return;
      }
      if (!t.fillable()) {
        // Nothing to suggest on a sign-up or change-password form, but the result can be saved.
        callback.onSuccess(new FillResponse.Builder().setSaveInfo(t.saveInfo()).build());
        return;
      }
      Intent intent =
          new Intent(this, AutofillActivity.class)
              .putExtra("package", t.packageName)
              .putExtra("signer", t.signer)
              .putExtra("host", t.host)
              .putExtra("passwordId", t.password)
              .putExtra("usernameId", t.username);
      PendingIntent auth =
          PendingIntent.getActivity(
              this,
              REQUEST.incrementAndGet(),
              intent,
              PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
      RemoteViews view = new RemoteViews(getPackageName(), android.R.layout.simple_list_item_1);
      view.setTextViewText(android.R.id.text1, "Unlock Cairn to choose a login");
      if (signal.isCanceled()) return;
      Dataset locked = null;
      if (Build.VERSION.SDK_INT >= 30) {
        try {
          locked = inline(request, t, view, auth);
        } catch (RuntimeException unsupported) {
          // Malformed or unsupported keyboard specifications still get the menu.
        }
      }
      if (locked == null) locked = menu(t, view, auth).build();
      callback.onSuccess(new FillResponse.Builder().addDataset(locked).setSaveInfo(t.saveInfo()).build());
    } catch (RuntimeException e) {
      callback.onSuccess(null);
    }
  }

  static Dataset.Builder menu(AutofillTargets t, RemoteViews view, PendingIntent auth) {
    Dataset.Builder builder = new Dataset.Builder(view).setAuthentication(auth.getIntentSender());
    builder.setValue(t.password, null);
    if (t.username != null) builder.setValue(t.username, null);
    return builder;
  }

  @androidx.annotation.RequiresApi(30)
  private Dataset inline(FillRequest request, AutofillTargets t, RemoteViews view, PendingIntent auth) {
    var suggestions = request.getInlineSuggestionsRequest();
    if (suggestions == null || suggestions.getMaxSuggestionCount() < 1
        || suggestions.getInlinePresentationSpecs().isEmpty()) return null;
    InlinePresentation presentation = chip(suggestions.getInlinePresentationSpecs().get(0), auth);
    if (presentation == null) return null;
    return menu(t, view, auth).setInlinePresentation(presentation).build();
  }

  @androidx.annotation.RequiresApi(30)
  static InlinePresentation chip(InlinePresentationSpec spec, PendingIntent auth) {
    if (!UiVersions.getVersions(spec.getStyle()).contains(UiVersions.INLINE_UI_VERSION_1))
      return null;
    UiVersions.Content content = InlineSuggestionUi.newContentBuilder(auth)
        .setTitle("Unlock Cairn")
        .setContentDescription("Unlock Cairn to choose a login")
        .build();
    return new InlinePresentation(content.getSlice(), spec, false);
  }

  @Override
  public void onSaveRequest(SaveRequest request, SaveCallback callback) {
    try {
      CapturedLogin login = null;
      java.util.List<FillContext> forms = request.getFillContexts();
      if (!forms.isEmpty()) {
        AutofillTargets t = AutofillTargets.read(this, forms.get(forms.size() - 1).getStructure());
        login = t == null ? null : t.captured();
      }
      if (login == null) {
        callback.onFailure("Cairn could not tell which password to save. Add this login in Cairn.");
        return;
      }
      if (!new VaultStore(this).exists()) {
        callback.onFailure("Open Cairn and set up your vault first.");
        return;
      }
      Intent intent = new Intent(this, SaveLoginActivity.class)
          .putExtra(SaveLoginActivity.TICKET, CapturedLogin.offer(login));
      if (Build.VERSION.SDK_INT >= 28) {
        callback.onSuccess(PendingIntent.getActivity(this, REQUEST.incrementAndGet(), intent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT).getIntentSender());
      } else {
        callback.onSuccess();
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      }
    } catch (RuntimeException unreadable) {
      callback.onFailure("Cairn could not read this form. Add this login in Cairn.");
    }
  }
}
