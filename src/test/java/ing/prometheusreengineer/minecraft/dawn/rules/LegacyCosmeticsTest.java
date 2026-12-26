package ing.prometheusreengineer.minecraft.dawn.rules;

import com.sun.net.httpserver.HttpServer;
import ing.prometheusreengineer.jsonproxy.Http.Req;
import ing.prometheusreengineer.jsonproxy.Http.Res;
import ing.prometheusreengineer.jsonproxy.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** The list of every cosmetic ever listed, and the catalog it completes. */
class LegacyCosmeticsTest {
    private static final Req CATALOG =
            new Req("GET", "/v2/cosmetics/catalog", "/cosmetics/catalog", "", Collections.<String, List<String>>emptyMap(), new byte[0]);

    @TempDir
    Path folder;

    private static Map<String, Object> entry(String id) {
        return Json.map("id", Json.map("value", id), "type", "COSMETIC_TYPE_HAT");
    }

    private static List<Object> ids(Res catalog) {
        List<Object> ids = new ArrayList<>();
        for (Object item : Json.array(Json.get(catalog.json(), "items"))) ids.add(Json.get(item, "id.value"));
        return ids;
    }

    private static Res page(String next, String... ids) throws Exception {
        List<Object> items = new ArrayList<>();
        for (String id : ids) items.add(entry(id));
        return GetAvailableCosmetics.INSTANCE.transform(CATALOG,
                Res.json(200, Json.map("items", items, "page", Json.map("nextPageToken", next))));
    }

    @Test
    void theLastPageGetsWhatDawnNoLongerLists() throws Exception {
        Path file = Files.write(folder.resolve("list.json"), Json.bytes(Json.map("lg-first", entry("lg-first"),
                "lg-second", entry("lg-second"), "lg-gone", entry("lg-gone"), "lg-broken", "not an entry")));
        LegacyCosmetics.load(file);

        assertEquals(Collections.singletonList("lg-first"), ids(page("more", "lg-first")));
        assertEquals(Arrays.asList("lg-second", "lg-gone"), ids(page("", "lg-second")));
    }

    @Test
    void anAnswerThatIsNotACatalogPassesThrough() throws Exception {
        Res text = Res.text(500, "down"), other = Res.json(200, Json.map("items", "none"));
        assertSame(text, GetAvailableCosmetics.INSTANCE.transform(CATALOG, text));
        assertSame(other, GetAvailableCosmetics.INSTANCE.transform(CATALOG, other));
    }

    @Test
    void theDownloadReplacesTheCopyAndAFailedOneKeepsIt() throws Exception {
        Path file = folder.resolve("cosmetics.json");
        LegacyCosmetics.load(file); // the first start: nothing there yet
        byte[] list = Json.bytes(Json.map("lg-new", entry("lg-new")));
        AtomicReference<byte[]> served = new AtomicReference<>(list);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, served.get().length);
            exchange.getResponseBody().write(served.get());
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/cosmetics.json";
            LegacyCosmetics.download(url, file);
            assertArrayEquals(list, Files.readAllBytes(file));
            for (String broken : new String[]{"{}", "[1"}) {
                served.set(broken.getBytes(StandardCharsets.UTF_8));
                LegacyCosmetics.download(url, file);
            }
        } finally {
            server.stop(0);
        }
        LegacyCosmetics.load(Files.write(folder.resolve("broken.json"), new byte[]{'['}));

        assertEquals(Collections.<Object>singletonList(entry("lg-new")), LegacyCosmetics.missingFrom(Collections.<String>emptySet()));
        assertArrayEquals(list, Files.readAllBytes(file));
    }

    @Test
    void nothingRunsInTheBackgroundWhileTheGameStarts() {
        LegacyCosmetics.pending = null; // another test may have started the patch
        Set<Thread> before = downloads();
        try {
            LegacyCosmetics.update();
            LegacyCosmetics.start();
            assertTrue(before.containsAll(downloads()), "neither update before start nor start itself downloads");
            assertNotNull(LegacyCosmetics.pending, "the download waits for update");
        } finally {
            LegacyCosmetics.pending = null;
        }
    }

    private static Set<Thread> downloads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().equals("Prometheus - Dawn legacy cosmetics")).collect(Collectors.toSet());
    }
}
