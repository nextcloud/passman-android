package es.wolfi.passman.API;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.BeforeClass;
import org.junit.Test;

import java.math.BigInteger;
import java.net.URL;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.PKIXReason;
import java.security.cert.X509Certificate;
import java.util.Date;

public class ServerTrustManagerTest {
    private static final long NOW = System.currentTimeMillis();
    private static final String HOST = "cloud.example.org";
    private static final CertificateException UNKNOWN = new CertificateException(
            new CertPathValidatorException("Trust anchor for certification path not found."));
    private static URL server;
    private static KeyPair keys;
    private static X509Certificate leaf;

    @BeforeClass
    public static void setUp() throws Exception {
        server = new URL("https://" + HOST);
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        leaf = certificate(keys, HOST, NOW - 60000, NOW + 3600000);
    }

    private static X509Certificate certificate(KeyPair keys, String host, long start, long end) throws Exception {
        return certificate(keys, host, start, end, new GeneralName(GeneralName.dNSName, host), null);
    }

    private static X509Certificate certificate(KeyPair keys, String host, long start, long end,
                                               GeneralName altName, KeyUsage usage) throws Exception {
        X500Name name = new X500Name("CN=" + host);
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE,
                new Date(start), new Date(end), name, keys.getPublic());
        if (altName != null) builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(altName));
        if (usage != null) builder.addExtension(Extension.keyUsage, true, usage);
        return new JcaX509CertificateConverter().getCertificate(builder.build(
                new JcaContentSignerBuilder("SHA256withRSA").build(keys.getPrivate())));
    }

    @Test
    public void matchingCommonNameCannotReplaceASubjectAlternativeName() throws Exception {
        X509Certificate cnOnly = certificate(keys, HOST, NOW - 60000, NOW + 60000, null, null);
        assertFalse(ServerTrustManager.canConfirm(server, HOST, 443, new X509Certificate[]{cnOnly}, UNKNOWN));
        X509Certificate differentIp = certificate(keys, "127.0.0.1", NOW - 60000, NOW + 60000,
                new GeneralName(GeneralName.dNSName, HOST), null);
        assertFalse(ServerTrustManager.canConfirm(new URL("https://127.0.0.1"), "127.0.0.1", 443,
                new X509Certificate[]{differentIp}, UNKNOWN));
    }

    @Test
    public void matchesTheAlternativeNameEvenWhenTheCommonNameDiffers() throws Exception {
        X509Certificate dns = certificate(keys, "other.example.org", NOW - 60000, NOW + 3600000,
                new GeneralName(GeneralName.dNSName, HOST), new KeyUsage(KeyUsage.digitalSignature));
        assertTrue(ServerTrustManager.canConfirm(server, HOST, 443, new X509Certificate[]{dns}, UNKNOWN));
        X509Certificate ip = certificate(keys, HOST, NOW - 60000, NOW + 3600000,
                new GeneralName(GeneralName.iPAddress, "127.0.0.1"), null);
        assertTrue(ServerTrustManager.canConfirm(new URL("https://127.0.0.1:8443"), "127.0.0.1", 8443,
                new X509Certificate[]{ip}, UNKNOWN));
        X509Certificate mismatch = certificate(keys, HOST, NOW - 60000, NOW + 3600000,
                new GeneralName(GeneralName.dNSName, "other.example.org"), null);
        assertFalse(ServerTrustManager.canConfirm(server, HOST, 443, new X509Certificate[]{mismatch}, UNKNOWN));
    }

    @Test
    public void rejectsKeysLimitedToCertificateSigning() throws Exception {
        X509Certificate signingOnly = certificate(keys, HOST, NOW - 60000, NOW + 60000,
                new GeneralName(GeneralName.dNSName, HOST), new KeyUsage(KeyUsage.keyCertSign));
        assertFalse(ServerTrustManager.canConfirm(server, HOST, 443, new X509Certificate[]{signingOnly}, UNKNOWN));
    }

    @Test
    public void onlyAnUnknownAuthorityCanPrompt() throws Exception {
        X509Certificate[] chain = {leaf};
        assertTrue(ServerTrustManager.canConfirm(server, HOST, 443, chain, UNKNOWN));
        assertTrue(ServerTrustManager.canConfirm(server, HOST, 443, chain, new CertificateException(
                new CertPathValidatorException("unknown", null, null, -1, PKIXReason.NO_TRUST_ANCHOR))));
        assertFalse(ServerTrustManager.canConfirm(server, HOST, 443, chain, new CertificateException("unrelated")));
        assertFalse(ServerTrustManager.canConfirm(server, HOST, 443, chain, new CertificateException(
                new CertPathValidatorException("Trust anchor for certification path not found.", null, null, -1,
                        CertPathValidatorException.BasicReason.REVOKED))));
    }

    @Test
    public void rejectsOtherPeersAndMismatchedCertificates() throws Exception {
        X509Certificate[] chain = {leaf};
        assertFalse(ServerTrustManager.canConfirm(server, null, 443, chain, UNKNOWN));
        assertFalse(ServerTrustManager.canConfirm(server, HOST, 8443, chain, UNKNOWN));
        assertFalse(ServerTrustManager.canConfirm(server, "other.example.org", 443, chain, UNKNOWN));
        assertFalse(ServerTrustManager.canConfirm(new URL("https://other.example.org"), "other.example.org",
                443, chain, UNKNOWN));
    }

    @Test
    public void blocksExpiredAndFutureCertificatesEvenOnAnUnknownChain() throws Exception {
        X509Certificate expired = certificate(keys, HOST, NOW - 120000, NOW - 60000);
        X509Certificate future = certificate(keys, HOST, NOW + 3600000, NOW + 7200000);
        assertThrows(CertificateExpiredException.class, () -> ServerTrustManager.canConfirm(
                server, HOST, 443, new X509Certificate[]{expired}, UNKNOWN));
        assertThrows(CertificateExpiredException.class, () -> ServerTrustManager.canConfirm(
                server, HOST, 443, new X509Certificate[]{leaf, expired}, UNKNOWN));
        assertThrows(CertificateNotYetValidException.class, () -> ServerTrustManager.canConfirm(
                server, HOST, 443, new X509Certificate[]{future}, UNKNOWN));
    }

    @Test
    public void approvalIsForOneOriginAndExactCertificateEvenIfKeyIsReused() throws Exception {
        ServerCertificate original = new ServerCertificate(server, leaf);
        assertTrue(original.matches(new ServerCertificate(new URL("https://CLOUD.example.org:443/path"), leaf)));
        assertFalse(original.matches(new ServerCertificate(new URL("https://other.example.org"), leaf)));
        assertFalse(original.matches(new ServerCertificate(new URL("https://" + HOST + ":8443"), leaf)));
        assertFalse(original.matches(new ServerCertificate(server, certificate(keys, HOST, NOW - 60000, NOW + 7200000))));
    }
}
