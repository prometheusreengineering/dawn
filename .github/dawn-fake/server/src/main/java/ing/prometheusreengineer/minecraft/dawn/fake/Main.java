package ing.prometheusreengineer.minecraft.dawn.fake;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code java -jar dawn-fake.jar --catalog FILE [options]}: api.dawn.gg on loopback, until it's stopped
 * ({@link FakeBackend}).
 *
 * <pre>
 *   --catalog FILE     Dawn's catalog (GET /v2/cosmetics/catalog?page_size=1000), as dawn_targets.py downloads it
 *   --manifests DIR    Dawn's manifests, as DIR/&lt;minecraft&gt;-&lt;loader&gt;/manifest.json (optional)
 *   --ca FILE          where to write the run's CA certificate, for the agent (fake/ca.pem); written once the server
 *                      listens, so its presence means ready
 *   --token FILE       where to write an access token for the test user, for DAWN_ACCESS_TOKEN (optional)
 *   --unanswered FILE  where to list the requests it had no answer for, kept up to date (optional)
 *   --bind ADDRESS     the address to listen on (127.0.0.1); the agent's prometheus.fake.address
 *   --port PORT        the port (443, the only one Dawn's websocket connects to)
 *   --hosts LIST       the names the certificate is for (api.dawn.gg); the agent's prometheus.fake.hosts
 * </pre>
 */
public final class Main {
    private static final Logger log = LoggerFactory.getLogger(Main.class);

    private Main() {}

    public static void main(String[] args) throws Exception {
        Map<String, String> options = options(args);
        if (!options.containsKey("catalog")) {
            System.err.println("usage: dawn-fake --catalog FILE [--manifests DIR] [--ca FILE] [--token FILE]"
                    + " [--unanswered FILE] [--bind ADDRESS] [--port PORT] [--hosts LIST]");
            System.exit(2);
        }
        Path ca = Path.of(options.getOrDefault("ca", "fake/ca.pem"));
        InetAddress bind = InetAddress.getByName(options.getOrDefault("bind", "127.0.0.1"));
        int port = Integer.parseInt(options.getOrDefault("port", "443"));
        List<String> hosts = Arrays.asList(options.getOrDefault("hosts", "api.dawn.gg").split(","));
        Path manifests = options.containsKey("manifests") ? Path.of(options.get("manifests")) : null;
        if (manifests != null && !Files.isDirectory(manifests)) {
            throw new IllegalArgumentException("--manifests " + manifests + " isn't a folder");
        }

        FakeBackend backend = new FakeBackend(Path.of(options.get("catalog")), manifests);
        if (options.containsKey("token")) {
            write(Path.of(options.get("token")), backend.accessToken() + "\n");
        }
        if (options.containsKey("unanswered")) {
            Path unanswered = Path.of(options.get("unanswered"));
            write(unanswered, "");
            backend.onUnanswered(what -> {
                try {
                    write(unanswered, String.join("\n", backend.unanswered()) + "\n");
                } catch (IOException e) {
                    log.warn("writing {} failed: {}", unanswered, e.toString());
                }
            });
        }
        Pki pki = Pki.generate(hosts);
        TlsServer server = TlsServer.start(new InetSocketAddress(bind, port), pki.serverContext(), backend);
        pki.writeCa(ca);
        log.info("Dawn's fake backend is {} on {}:{}", hosts, bind.getHostAddress(), server.port());
        log.info("Start the game with -javaagent:dawn-fake-agent.jar -Dprometheus.fake.hosts={}"
                        + " -Dprometheus.fake.address={} -Dprometheus.fake.ca={}",
                String.join(",", hosts), bind.getHostAddress(), ca.toAbsolutePath());

        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            stopped.countDown();
        }));
        stopped.await();
    }

    private static void write(Path file, String text) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    static Map<String, String> options(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (!args[i].startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("expected --name value, got " + args[i]);
            }
            options.put(args[i].substring(2), args[++i]);
        }
        return options;
    }
}
