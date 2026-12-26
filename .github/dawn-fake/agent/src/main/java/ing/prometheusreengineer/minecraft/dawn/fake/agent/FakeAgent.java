package ing.prometheusreengineer.minecraft.dawn.fake.agent;

import java.lang.instrument.Instrumentation;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;

/**
 * Makes the game trust the fake's CA in addition to the JDK's, through {@code javax.net.ssl.trustStore}: Dawn's
 * websocket builds its SslContext with the default TrustManagerFactory, which reads that property when it's created, so
 * this must be set before the game starts. The CA is the agent argument or {@code prometheus.fake.ca} (a PEM file
 * that dawn-fake writes); without one, only the resolver ({@link FakeResolverProvider}) acts.
 *
 * <p>The resolver depends on the JDK: {@link FakeResolverProvider} from Java 18, {@link NameServices} before. From
 * 18, the JDK picks its resolver once, on the first lookup, through the thread's context class loader. In the game
 * that is often a mod loader's (Fabric's Knot), which can't load the agent's classes and fails the lookup, so the
 * agent makes the first lookup itself, while the context class loader is still the system one.
 *
 * <p>Built for Java 8, since Dawn's Forge 1.8.9 and 1.12.2 builds run on it.
 */
public final class FakeAgent {
    public static final String CA = "prometheus.fake.ca";

    private FakeAgent() {}

    public static void premain(String args, Instrumentation instrumentation) throws Exception {
        installResolver(instrumentation);
        String ca = args != null && !args.trim().isEmpty() ? args : System.getProperty(CA);
        if (ca == null || ca.trim().isEmpty()) {
            System.err.println("[dawn-fake] no CA given (" + CA + "); trusting the JDK's CAs only");
            return;
        }
        if (System.getProperty("javax.net.ssl.trustStore") != null) {
            // Merging into another store would need its password; nothing we run sets one.
            throw new IllegalStateException("javax.net.ssl.trustStore is already set");
        }
        KeyStore store = TrustStores.merge(TrustStores.jdkCacerts(), Paths.get(ca));
        Path file = Files.createTempFile("dawn-fake-trust", ".p12");
        file.toFile().deleteOnExit();
        TrustStores.write(store, file);
        System.setProperty("javax.net.ssl.trustStore", file.toString());
        System.setProperty("javax.net.ssl.trustStorePassword", new String(TrustStores.PASSWORD));
        System.setProperty("javax.net.ssl.trustStoreType", store.getType());
        System.err.println("[dawn-fake] trusting " + ca + " in addition to the JDK's CAs");
    }

    /**
     * Installs the resolver for this JDK, or from 18 makes the JDK pick it now, and checks it's ours: a fake host must
     * resolve to the fake.
     */
    static void installResolver(Instrumentation instrumentation) throws Exception {
        FakeHosts fake = FakeHosts.fromSystemProperties();
        if (fake.hosts().isEmpty()) {
            InetAddress.getByName("localhost");
            return;
        }
        if (!hasResolverProvider()) {
            if (!NameServices.install(fake, instrumentation)) {
                throw new IllegalStateException("this JDK (" + System.getProperty("java.version")
                        + ") has neither a resolver provider nor a name service to replace");
            }
            System.err.println("[dawn-fake] " + fake.hosts() + " resolve to "
                    + fake.address().getHostAddress() + " (name service)");
        }
        String host = fake.hosts().iterator().next();
        InetAddress resolved = InetAddress.getByName(host);
        if (!resolved.equals(fake.address())) {
            throw new IllegalStateException(host + " resolved to " + resolved.getHostAddress() + ", not the fake ("
                    + fake.address().getHostAddress() + "): another resolver is installed");
        }
    }

    private static boolean hasResolverProvider() {
        try {
            Class.forName("java.net.spi.InetAddressResolverProvider");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
