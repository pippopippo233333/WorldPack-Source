package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The certificates WorldPack's HTTPS connections trust: Java's own list, and on Windows the
 * system's list as well.
 *
 * <h2>Why Java's list alone was not enough</h2>
 *
 * <p>Antivirus "web shields" (Norton, Avast, Kaspersky, ESET) read HTTPS traffic by re-signing
 * every certificate with a root of their own, which they install into Windows. Browsers, curl and
 * the launcher use the Windows list and never notice. The game's Java ships its own list, which
 * does not have that root, so every request failed with "PKIX path building failed" and Modrinth
 * looked unreachable from inside the game while it worked everywhere else on the same machine.
 *
 * <p>Trusting the Windows list as well is what every other program on that machine already does.
 * Nothing is trusted that the machine's owner did not trust, the host name is still checked by the
 * HTTP client, and on any other system this is Java's own list unchanged.
 */
public final class Tls {

    private static volatile SSLContext context;

    private Tls() {}

    /** One context for every client; built the first time a connection needs it. */
    public static SSLContext context() {
        SSLContext built = context;
        if (built == null) {
            synchronized (Tls.class) {
                built = context;
                if (built == null) {
                    built = build();
                    context = built;
                }
            }
        }
        return built;
    }

    /**
     * Makes this the game's default as well, so Minecraft's own connections trust the same list -
     * above all the session server a join has to reach. Behind Norton's Web Shield that check
     * failed with "PKIX path building failed", which Minecraft shows as "the authentication servers
     * are currently not reachable", on every server.
     *
     * <p>Windows only, where there is a system list to add. Never when somebody has set the trust or
     * key store themselves (for example {@code -Djavax.net.ssl.trustStoreType=Windows-ROOT}): that
     * choice is theirs, and a default replaced under it would quietly undo it. And never when the
     * list could not be built, where {@link #build} falls back to Java's own default anyway.
     */
    public static void installAsDefault() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) return;
        for (String set : List.of("javax.net.ssl.trustStore", "javax.net.ssl.trustStoreType",
                "javax.net.ssl.keyStore", "javax.net.ssl.keyStoreType")) {
            if (System.getProperty(set) != null) return;
        }
        try {
            SSLContext ours = context();
            if (ours == SSLContext.getDefault()) return;
            SSLContext.setDefault(ours);
            // HttpsURLConnection keeps its own copy, taken the first time it was used.
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(ours.getSocketFactory());
            WorldPackMod.LOGGER.info("HTTPS in this game trusts the Windows certificate list as well as Java's.");
        } catch (Exception | LinkageError e) {
            WorldPackMod.LOGGER.warn("Could not add the Windows certificate list for the game: {}", e.toString());
        }
    }

    private static SSLContext build() {
        try {
            List<X509TrustManager> managers = new ArrayList<>();
            managers.add(managerFor(null));
            if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
                try {
                    KeyStore windows = KeyStore.getInstance("Windows-ROOT");
                    windows.load(null, null);
                    managers.add(managerFor(windows));
                } catch (Exception e) {
                    // A Java without the Windows provider: its own list is all there is.
                    WorldPackMod.LOGGER.debug("Windows certificate list not available: {}", e.toString());
                }
            }
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, new TrustManager[]{new Either(managers)}, null);
            return ssl;
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not set up certificate checks, using Java's defaults: {}", e.toString());
            try {
                return SSLContext.getDefault();
            } catch (Exception again) {
                throw new IllegalStateException(again);
            }
        }
    }

    private static X509TrustManager managerFor(KeyStore store) throws Exception {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return Arrays.stream(factory.getTrustManagers())
                .filter(X509TrustManager.class::isInstance)
                .map(X509TrustManager.class::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no X509 trust manager"));
    }

    /** Trusted when any one list trusts it. Server checks only: WorldPack never presents a certificate. */
    private record Either(List<X509TrustManager> managers) implements X509TrustManager {

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            CertificateException first = null;
            for (X509TrustManager manager : this.managers) {
                try {
                    manager.checkServerTrusted(chain, authType);
                    return;
                } catch (CertificateException e) {
                    if (first == null) first = e;
                }
            }
            throw first != null ? first : new CertificateException("no trust manager");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("WorldPack does not accept client certificates");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return this.managers.stream()
                    .flatMap(m -> Arrays.stream(m.getAcceptedIssuers()))
                    .toArray(X509Certificate[]::new);
        }
    }
}
