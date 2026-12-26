package ing.prometheusreengineer.minecraft.dawn.fake.agent;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.stream.Stream;

/**
 * Resolves the fake's hosts to its address, and every other name through the JDK. Netty (Dawn's websocket) and
 * HttpURLConnection (Dawn's REST calls and the patch's proxy) both look names up through {@link InetAddress}, so this
 * redirects them without touching Dawn's classes. The JDK loads it with the system class loader on the first lookup,
 * which sees it because a {@code -javaagent} jar is on the system class path.
 *
 * <p>The JDK has this provider interface from Java 18, so this class alone is compiled for 18; older JDKs never load it,
 * and {@link NameServices} redirects them instead.
 */
public final class FakeResolverProvider extends InetAddressResolverProvider {
    @Override
    public InetAddressResolver get(Configuration configuration) {
        FakeHosts fake = FakeHosts.fromSystemProperties();
        if (!fake.hosts().isEmpty()) {
            System.err.println(
                    "[dawn-fake] " + fake.hosts() + " resolve to " + fake.address().getHostAddress());
        }
        return new Resolver(fake, configuration.builtinResolver());
    }

    @Override
    public String name() {
        return "dawn-fake";
    }

    record Resolver(FakeHosts fake, InetAddressResolver builtin) implements InetAddressResolver {
        @Override
        public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
            if (fake.matches(host)) {
                return Stream.of(fake.resolve(host));
            }
            return builtin.lookupByName(host, policy);
        }

        @Override
        public String lookupByAddress(byte[] address) throws UnknownHostException {
            return builtin.lookupByAddress(address);
        }
    }
}
