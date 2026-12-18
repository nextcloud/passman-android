package es.wolfi.passman.API;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;

/** Only the fingerprint of the exact leaf is remembered, never its issuing CA. */
public final class ServerCertificate {
    private final String origin;
    private final String fingerprint;
    private final X509Certificate leaf;

    ServerCertificate(URL url, X509Certificate leaf) throws CertificateException {
        this.origin = "https://" + url.getHost().toLowerCase(Locale.ROOT) + ":" + port(url);
        this.leaf = leaf;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(leaf.getEncoded());
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                if (hex.length() > 0) hex.append(':');
                hex.append(String.format(Locale.ROOT, "%02X", b));
            }
            fingerprint = hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new CertificateException(e);
        }
    }

    static int port(URL url) {
        return url.getPort() == -1 ? url.getDefaultPort() : url.getPort();
    }

    private static SharedPreferences storage(Context context) {
        return context.getSharedPreferences("server_certificates", Context.MODE_PRIVATE);
    }

    public static boolean hasApprovals(Context context) {
        return !storage(context).getAll().isEmpty();
    }

    public static void forgetAll(Context context) {
        storage(context).edit().clear().apply();
    }

    public boolean isApproved(Context context) {
        return fingerprint.equals(storage(context).getString(origin, null));
    }

    public void approve(Context context) {
        storage(context).edit().putString(origin, fingerprint).apply();
    }

    public boolean matches(ServerCertificate other) {
        return other != null && origin.equals(other.origin) && fingerprint.equals(other.fingerprint);
    }

    public String getOrigin() {
        return origin;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public X509Certificate getLeaf() {
        return leaf;
    }
}
