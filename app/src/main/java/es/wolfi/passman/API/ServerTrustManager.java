package es.wolfi.passman.API;

import androidx.annotation.RequiresApi;

import java.net.Socket;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.security.cert.PKIXReason;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;

import cz.msebera.android.httpclient.conn.ssl.SSLSocketFactory;
import cz.msebera.android.httpclient.conn.util.InetAddressUtils;

/** A single manual HTTP client's TLS policy. Never changes the process-wide trust store. */
@RequiresApi(24)
final class ServerTrustManager extends X509ExtendedTrustManager {
    private final X509ExtendedTrustManager platform;
    private final URL server;
    private final Predicate<ServerCertificate> approved;

    private ServerTrustManager(X509ExtendedTrustManager platform, URL server,
                               Predicate<ServerCertificate> approved) {
        this.platform = platform;
        this.server = server;
        this.approved = approved;
    }

    static SSLSocketFactory create(URL server, Predicate<ServerCertificate> approved)
            throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509ExtendedTrustManager platform) {
                SSLContext tls = SSLContext.getInstance("TLS");
                tls.init(null, new TrustManager[]{new ServerTrustManager(platform, server, approved)}, null);
                return new SSLSocketFactory(tls, SSLSocketFactory.STRICT_HOSTNAME_VERIFIER);
            }
        }
        throw new GeneralSecurityException("No socket-aware trust manager");
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
            throws CertificateException {
        try {
            platform.checkServerTrusted(chain, authType, socket);
        } catch (CertificateException failure) {
            if (!(socket instanceof SSLSocket tls)) throw failure;
            SSLSession session = tls.getHandshakeSession();
            if (session == null || !canConfirm(server, session.getPeerHost(), session.getPeerPort(), chain, failure)
                    || !approved.test(new ServerCertificate(server, chain[0]))) {
                throw failure;
            }
        }
    }

    static boolean canConfirm(URL server, String peer, int port, X509Certificate[] chain,
                              CertificateException failure) throws CertificateException {
        // Never grant exceptions to a redirect target, or without a known peer.
        if (!"https".equals(server.getProtocol()) || !server.getHost().equalsIgnoreCase(peer)
                || ServerCertificate.port(server) != port || chain == null || chain.length == 0) {
            return false;
        }
        if (!missingTrustAnchor(failure)) return false;
        for (X509Certificate certificate : chain) certificate.checkValidity();
        X509Certificate leaf = chain[0];
        // No trust anchor means the platform can fail before checking the leaf's usage.
        // Require a TLS signing key if the certificate limits how its key may be used.
        boolean[] keyUsage = leaf.getKeyUsage();
        if (keyUsage != null && (keyUsage.length == 0 || !keyUsage[0])) return false;
        List<String> usage = leaf.getExtendedKeyUsage();
        if (leaf.getBasicConstraints() >= 0 || leaf.hasUnsupportedCriticalExtension()
                || (usage != null && !usage.contains("1.3.6.1.5.5.7.3.1") && !usage.contains("2.5.29.37.0"))) {
            return false;
        }
        // Apache's legacy verifier falls back to the common name without a SAN of
        // the requested type. Never use that fallback for a user-approved certificate.
        int nameType = InetAddressUtils.isIPv4Address(peer) || peer.contains(":") ? 7 : 2;
        Collection<List<?>> names = leaf.getSubjectAlternativeNames();
        if (names == null || names.stream().noneMatch(name -> Integer.valueOf(nameType).equals(name.get(0)))) {
            return false;
        }
        try {
            SSLSocketFactory.STRICT_HOSTNAME_VERIFIER.verify(peer, leaf);
            return true;
        } catch (SSLException mismatch) {
            return false;
        }
    }

    private static boolean missingTrustAnchor(CertificateException failure) {
        if (!(failure.getCause() instanceof CertPathValidatorException path)) return false;
        if (path.getReason() == PKIXReason.NO_TRUST_ANCHOR) return true;
        // Conscrypt uses UNSPECIFIED with this exact message for missing trust anchors.
        return path.getReason() == CertPathValidatorException.BasicReason.UNSPECIFIED
                && "Trust anchor for certification path not found.".equals(path.getMessage());
    }

    // Only the socket overload above has the peer information needed for an exception.
    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        platform.checkServerTrusted(chain, authType);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
        platform.checkServerTrusted(chain, authType, engine);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        platform.checkClientTrusted(chain, authType);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
        platform.checkClientTrusted(chain, authType, socket);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
        platform.checkClientTrusted(chain, authType, engine);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return platform.getAcceptedIssuers();
    }
}
