package es.wolfi.passman.API;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.filters.SdkSuppress;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import es.wolfi.app.passman.R;
import es.wolfi.app.passman.SettingsCache;
import es.wolfi.app.passman.activities.LoginActivity;
import es.wolfi.utils.KeyStoreUtils;

@SdkSuppress(minSdkVersion = 24)
public class ServerCertificateTest {
    @Test
    public void concurrentReadsShareOnePromptAndSubsequentReadsReuseApproval() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        org.junit.Assume.assumeFalse(ServerCertificate.hasApprovals(context));
        new SettingsCache().loadSharedPreferences(context);
        KeyStoreUtils.initialize(SettingsCache.getSharedPreferences());
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        long now = System.currentTimeMillis();
        X509Certificate leaf = certificate(keys, "localhost", now - 60000, now + 3600000);
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        char[] password = "test".toCharArray();
        store.setKeyEntry("server", keys.getPrivate(), password, new X509Certificate[]{leaf});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, password);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(kmf.getKeyManagers(), null, null);

        String previousUser = Core.getAPIUsername();
        String previousPassword = Core.getAPIPassword();
        try (SSLServerSocket listener = (SSLServerSocket) tls.getServerSocketFactory()
                     .createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
             ActivityScenario<LoginActivity> scenario = ActivityScenario.launch(LoginActivity.class)) {
            URL url = new URL("https://localhost:" + listener.getLocalPort() + "/");
            ServerCertificate certificate = new ServerCertificate(url, leaf);
            CountDownLatch failedHandshakes = new CountDownLatch(2);
            AtomicInteger received = new AtomicInteger();
            new Thread(() -> serve(listener, failedHandshakes, received)).start();
            Core.setAPIUsername("test");
            Core.setAPIPassword("test");
            CountDownLatch success = new CountDownLatch(3);
            scenario.onActivity(activity -> {
                read(activity, url, success);
                read(activity, url, success);
            });
            assertTrue(failedHandshakes.await(10, TimeUnit.SECONDS));
            assertEquals(0, received.get());
            assertFalse(certificate.isApproved(context));
            onView(withText(R.string.trust_server_certificate)).inRoot(isDialog()).perform(click());
            scenario.onActivity(activity -> read(activity, url, success));
            assertTrue(success.await(10, TimeUnit.SECONDS));
            assertEquals(3, received.get());
            assertTrue(certificate.isApproved(context));
            ServerCertificate.forgetAll(context);
            assertFalse(certificate.isApproved(context));

            CountDownLatch cancelled = new CountDownLatch(1);
            scenario.onActivity(activity -> readExpectingFailure(activity, url, cancelled));
            onView(withText(android.R.string.cancel)).inRoot(isDialog()).perform(click());
            assertTrue("Cancellation must complete the read", cancelled.await(5, TimeUnit.SECONDS));
            // The next automatic read should fail without another dialog.
            CountDownLatch denied = new CountDownLatch(1);
            scenario.onActivity(activity -> readExpectingFailure(activity, url, denied));
            assertTrue("Automatic read must fail without prompting", denied.await(5, TimeUnit.SECONDS));
            assertFalse(certificate.isApproved(context));
            assertEquals(3, received.get());
        } finally {
            ServerCertificate.forgetAll(context);
            Core.setAPIUsername(previousUser);
            Core.setAPIPassword(previousPassword);
        }
    }

    private static void readExpectingFailure(LoginActivity activity, URL url, CountDownLatch denied) {
        new ManualHttpClient(activity, url).read(activity, url, (e, result) -> {
            if (e != null) denied.countDown();
        });
    }

    private static void read(LoginActivity activity, URL url, CountDownLatch success) {
        new ManualHttpClient(activity, url).read(activity, url, (e, result) -> {
            if ("{}".equals(result)) success.countDown();
        });
    }

    private static void serve(SSLServerSocket listener, CountDownLatch failed, AtomicInteger received) {
        while (!listener.isClosed()) {
            try (SSLSocket socket = (SSLSocket) listener.accept()) {
                socket.setSoTimeout(5000);
                socket.startHandshake();
                BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    // Consume the test request.
                }
                if (line == null) continue;
                received.incrementAndGet();
                socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n" +
                        "Connection: close\r\n\r\n{}").getBytes(StandardCharsets.US_ASCII));
            } catch (IOException e) {
                failed.countDown();
            }
        }
    }

    private static X509Certificate certificate(KeyPair keys, String host, long start, long end) throws Exception {
        X500Name name = new X500Name("CN=" + host);
        return new JcaX509CertificateConverter().getCertificate(
                new JcaX509v3CertificateBuilder(name, BigInteger.ONE, new Date(start), new Date(end), name, keys.getPublic())
                        .addExtension(Extension.subjectAlternativeName, false,
                                new GeneralNames(new GeneralName(GeneralName.dNSName, host)))
                        .build(new JcaContentSignerBuilder("SHA256withRSA").build(keys.getPrivate())));
    }
}
