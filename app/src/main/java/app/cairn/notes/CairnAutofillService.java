package app.cairn.notes;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.CancellationSignal;
import android.service.autofill.*;
import android.view.autofill.AutofillId;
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
      AutofillTargets t =
          AutofillTargets.parse(
              this,
              request.getFillContexts().get(request.getFillContexts().size() - 1).getStructure());
      if (t == null) {
        callback.onSuccess(null);
        return;
      }
      Intent intent =
          new Intent(this, AutofillActivity.class)
              .putExtra("package", t.packageName)
              .putExtra("signer", t.signer)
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
      AutofillId[] ids =
          t.username == null
              ? new AutofillId[] {t.password}
              : new AutofillId[] {t.username, t.password};
      if (signal.isCanceled()) return;
      callback.onSuccess(
          new FillResponse.Builder().setAuthentication(ids, auth.getIntentSender(), view).build());
    } catch (RuntimeException e) {
      callback.onSuccess(null);
    }
  }

  @Override
  public void onSaveRequest(SaveRequest request, SaveCallback callback) {
    callback.onFailure("Add or update this login manually in Cairn.");
  }
}
