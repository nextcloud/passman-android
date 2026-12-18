package es.wolfi.passman.API;

import android.content.Context;
import android.os.Build;

import com.koushikdutta.async.future.FutureCallback;
import com.loopj.android.http.AsyncHttpClient;

import java.net.URL;
import java.security.GeneralSecurityException;

import cz.msebera.android.httpclient.Header;
import es.wolfi.app.ResponseHandlers.CoreAPIGETResponseHandler;
import es.wolfi.app.passman.activities.BaseActivity;

/** One client per manual request. SSO manages its own connections in Nextcloud Files. */
final class ManualHttpClient extends AsyncHttpClient {
    private volatile ServerCertificate untrusted;

    ManualHttpClient(Context context, URL url) {
        setBasicAuth(Core.username, Core.password);
        setConnectTimeout(Core.getConnectTimeout(context));
        setResponseTimeout(Core.getResponseTimeout(context));
        setMaxRetriesAndTimeout(Core.getConnectRetries(context), Core.getConnectTimeout(context));

        // Older devices cannot reliably identify the peer during the handshake.
        if (Build.VERSION.SDK_INT >= 24 && "https".equals(url.getProtocol())) {
            Context application = context.getApplicationContext();
            try {
                setSSLSocketFactory(ServerTrustManager.create(url, certificate -> {
                    if (certificate.isApproved(application)) return true;
                    untrusted = certificate;
                    return false;
                }));
            } catch (GeneralSecurityException unavailable) {
                // Leave the original, platform-verified socket factory in place.
            }
        }
    }

    void read(Context context, URL url, FutureCallback<String> callback) {
        addHeader("Content-Type", Core.JSON_CONTENT_TYPE);
        get(url.toString(), new CoreAPIGETResponseHandler(callback) {
            private boolean prompted;

            @Override
            public void onFailure(int statusCode, Header[] headers, byte[] body, Throwable failure) {
                ServerCertificate certificate = untrusted;
                if (certificate == null || prompted || !(context instanceof BaseActivity activity)) {
                    super.onFailure(statusCode, headers, body, failure);
                    return;
                }
                // The handshake has ended. No TLS thread waits for the dialog. Only replay a GET,
                // once, with the same URL and credentials, and verify the new handshake again.
                prompted = true;
                activity.runOnUiThread(() -> activity.confirmServerCertificate(certificate, accepted -> {
                    if (accepted) {
                        get(url.toString(), this);
                    } else {
                        super.onFailure(statusCode, headers, body, failure);
                    }
                }));
            }
        });
    }
}
