package es.wolfi.app.passman.activities;

import android.app.AlertDialog;

import androidx.lifecycle.Lifecycle;

import java.security.cert.X509Certificate;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import es.wolfi.app.passman.R;
import es.wolfi.passman.API.ServerCertificate;

/** Main thread only. Concurrent reads of the same server share one decision. */
final class CertificatePrompt {
    private final List<Consumer<Boolean>> waiting = new ArrayList<>();
    private ServerCertificate pending;
    private ServerCertificate declined;
    private AlertDialog dialog;

    void request(BaseActivity activity, ServerCertificate certificate, Consumer<Boolean> callback) {
        if (certificate.isApproved(activity)) {
            callback.accept(true);
        } else if (certificate.matches(pending)) {
            waiting.add(callback);
        } else if (pending != null || certificate.matches(declined) ||
                !activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) {
            callback.accept(false);
        } else {
            pending = certificate;
            waiting.add(callback);
            DateFormat format = DateFormat.getDateInstance(DateFormat.MEDIUM);
            X509Certificate leaf = certificate.getLeaf();
            String message = activity.getString(R.string.server_certificate_details,
                    certificate.getOrigin(), format.format(leaf.getNotBefore()),
                    format.format(leaf.getNotAfter()), certificate.getFingerprint().replaceAll("(.{23}):", "$1\n"));
            dialog = new AlertDialog.Builder(activity)
                    .setTitle(R.string.server_certificate_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.trust_server_certificate, (d, which) -> {
                        if (activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) {
                            certificate.approve(activity);
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .setOnDismissListener(d -> {
                        if (activity.isDestroyed() || activity.isFinishing()) return;
                        boolean approved = certificate.isApproved(activity);
                        if (!approved) declined = certificate;
                        pending = null;
                        dialog = null;
                        List<Consumer<Boolean>> callbacks = new ArrayList<>(waiting);
                        waiting.clear();
                        for (Consumer<Boolean> result : callbacks) result.accept(approved);
                    })
                    .show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        }
    }

    void allowRetry() {
        declined = null;
    }

    void destroy() {
        waiting.clear();
        if (dialog != null) dialog.dismiss();
    }
}
