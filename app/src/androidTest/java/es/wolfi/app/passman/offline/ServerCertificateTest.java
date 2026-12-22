package es.wolfi.app.passman.offline;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.preference.PreferenceManager;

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

import es.wolfi.app.passman.SettingsCache;
import es.wolfi.app.passman.activities.LoginActivity;
import es.wolfi.passman.API.Core;
import es.wolfi.passman.API.ServerCertificate;
import es.wolfi.utils.KeyStoreUtils;

@SdkSuppress(minSdkVersion = 24)
public class ServerCertificateTest extends Core {
    @Test
    public void concurrentReadsShareOnePromptAndSubsequentReadsReuseApproval() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        org.junit.Assume.assumeFalse(ServerCertificate.hasApprovals(context));
        new SettingsCache().loadSharedPreferences(context);
        KeyStoreUtils.initialize(PreferenceManager.getDefaultSharedPreferences(context));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        long now = System.currentTimeMillis();
        X509Certificate leaf = certificate(keys, "localhost", now - 60000, now + 3600000);
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        char[] keyPassword = "test".toCharArray();
        store.setKeyEntry("server", keys.getPrivate(), keyPassword, new X509Certificate[]{leaf});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, keyPassword);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(kmf.getKeyManagers(), null, null);

        String previousHost = Core.host;
        String previousInternal = Core.host_internal;
        String previousUser = Core.username;
        String previousPassword = Core.password;
        org.junit.Assume.assumeTrue(Core.ssoAccount == null);
        try (SSLServerSocket listener = (SSLServerSocket) tls.getServerSocketFactory()
                     .createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
             ActivityScenario<LoginActivity> scenario = ActivityScenario.launch(LoginActivity.class)) {
            Core.setAPIHost("https://localhost:" + listener.getLocalPort());
            CountDownLatch failedHandshakes = new CountDownLatch(2);
            AtomicInteger received = new AtomicInteger();
            new Thread(() -> serve(listener, failedHandshakes, received)).start();
            Core.username = "test";
            Core.password = "test";
            CountDownLatch success = new CountDownLatch(3);
            scenario.onActivity(activity -> {
                Core.requestInternalAPIGET(activity, "version", (e, result) -> {
                    if ("{}".equals(result)) success.countDown();
                });
                read(activity, success);
            });
            assertTrue(failedHandshakes.await(10, TimeUnit.SECONDS));
            assertEquals(0, received.get());
            assertFalse(ServerCertificate.hasApprovals(context));
            onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
            scenario.onActivity(activity -> read(activity, success));
            assertTrue(success.await(10, TimeUnit.SECONDS));
            assertEquals(3, received.get());
            assertTrue(ServerCertificate.hasApprovals(context));
            ServerCertificate.forgetAll(context);
            assertFalse(ServerCertificate.hasApprovals(context));

            CountDownLatch cancelled = new CountDownLatch(1);
            scenario.onActivity(activity -> readExpectingFailure(activity, cancelled));
            onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click());
            assertTrue("Cancellation must complete the read", cancelled.await(5, TimeUnit.SECONDS));
            // The next automatic read should fail without another dialog.
            CountDownLatch denied = new CountDownLatch(1);
            scenario.onActivity(activity -> readExpectingFailure(activity, denied));
            assertTrue("Automatic read must fail without prompting", denied.await(5, TimeUnit.SECONDS));
            assertFalse(ServerCertificate.hasApprovals(context));
            assertEquals(3, received.get());
        } finally {
            ServerCertificate.forgetAll(context);
            Core.host = previousHost;
            Core.host_internal = previousInternal;
            Core.username = previousUser;
            Core.password = previousPassword;
        }
    }

    private static void readExpectingFailure(LoginActivity activity, CountDownLatch denied) {
        Core.requestAPIGET(activity, "vaults", (e, result) -> {
            if (e != null) denied.countDown();
        });
    }

    private static void read(LoginActivity activity, CountDownLatch success) {
        Core.requestAPIGET(activity, "vaults", (e, result) -> {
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
