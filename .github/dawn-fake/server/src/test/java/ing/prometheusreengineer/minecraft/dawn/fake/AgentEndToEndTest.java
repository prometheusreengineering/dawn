package ing.prometheusreengineer.minecraft.dawn.fake;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ing.prometheusreengineer.minecraft.dawn.fake.agent.FakeAgent;
import ing.prometheusreengineer.minecraft.dawn.fake.agent.FakeHosts;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The whole redirect: a JVM with the packaged agent reaches "api.dawn.gg" by name, Dawn's way, and lands on the
 * fake, trusted only through the CA it wrote. Needs dawn-fake-agent's jar, so it runs in a Maven build of the whole
 * repo and is skipped where the agent is only a classes folder (an IDE).
 */
class AgentEndToEndTest {
    @TempDir
    Path dir;

    @Test
    void gameWithTheAgentReachesTheFakeByName() throws Exception {
        Path agent = Path.of(FakeAgent.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assumeTrue(agent.toString().endsWith(".jar"), "dawn-fake-agent isn't packaged: " + agent);

        Pki pki = Pki.generate(List.of(DawnLikeClient.HOST));
        FakeBackend backend = new FakeBackend(FakeServerTest.catalog(dir), null);
        try (TlsServer server =
                TlsServer.start(new InetSocketAddress("127.0.0.1", 0), pki.serverContext(), backend)) {
            Path ca = dir.resolve("ca.pem");
            pki.writeCa(ca);
            Process probe = new ProcessBuilder(
                            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-javaagent:" + agent,
                            "-D" + FakeHosts.HOSTS + "=" + DawnLikeClient.HOST,
                            "-D" + FakeAgent.CA + "=" + ca,
                            "-cp",
                            System.getProperty("java.class.path"),
                            AgentProbe.class.getName(),
                            String.valueOf(server.port()))
                    .redirectErrorStream(true)
                    .start();
            String output = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(probe.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, probe.exitValue(), output);
            assertTrue(output.contains("REST 200 {\"profile\""), output);
            assertTrue(output.contains("WS {\"type\":\"welcome\""), output);
            assertEquals(List.of(), backend.unanswered());
        }
    }
}
