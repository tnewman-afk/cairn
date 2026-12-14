package app.cairn.notes;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;
import androidx.credentials.exceptions.*;
import androidx.credentials.provider.*;
import java.util.concurrent.atomic.AtomicInteger;

/** The query phase never opens the file or reveals account or site membership. */
@androidx.annotation.RequiresApi(34)
public final class CairnProvider extends CredentialProviderService {
  private static final AtomicInteger NEXT = new AtomicInteger();

  private PendingIntent launch(String action) {
    Intent target = new Intent(this, PasskeyActivity.class).setAction(action);
    return PendingIntent.getActivity(this, NEXT.incrementAndGet(), target,
        PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_CANCEL_CURRENT);
  }

  @Override public void onBeginCreateCredentialRequest(BeginCreateCredentialRequest request,
      CancellationSignal signal, OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException> out) {
    var result = new BeginCreateCredentialResponse.Builder();
    if (request instanceof BeginCreatePublicKeyCredentialRequest) {
      result.addCreateEntry(new CreateEntry.Builder("Cairn", launch("app.cairn.CREATE"))
          .setDescription("Save with your Cairn master password").build());
    }
    if (!signal.isCanceled()) {
      BeginCreateCredentialResponse response = result.build();
      out.onResult(response);
      if (!response.getCreateEntries().isEmpty()) ProviderSetup.offered();
    }
  }

  @Override public void onBeginGetCredentialRequest(BeginGetCredentialRequest request,
      CancellationSignal signal, OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException> out) {
    var result = new BeginGetCredentialResponse.Builder();
    if (new VaultStore(this, Passkeys.FILE).exists()) {
      for (var option : request.getBeginGetCredentialOptions()) {
        if (option instanceof BeginGetPublicKeyCredentialOption key) {
          result.addCredentialEntry(new PublicKeyCredentialEntry.Builder(this,
              "Unlock Cairn to choose a passkey", launch("app.cairn.GET"), key).build());
        }
      }
    }
    if (!signal.isCanceled()) out.onResult(result.build());
  }

  @Override public void onClearCredentialStateRequest(ProviderClearCredentialStateRequest request,
      CancellationSignal signal, OutcomeReceiver<Void, ClearCredentialException> out) {
    // There is no retained sign-in session.
    if (!signal.isCanceled()) out.onResult(null);
  }
}
