package ing.prometheusreengineer.minecraft.dawn.fake;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The fake as a Dawn-like client sees it. */
class FakeServerTest {
    private static final Map<String, String> AUTHORIZED = Map.of("Authorization", "Bearer test");

    @TempDir
    Path dir;

    private Path manifests;
    private FakeBackend backend;
    private TlsServer server;
    private DawnLikeClient client;

    @BeforeEach
    void start() throws Exception {
        manifests = Files.createDirectory(dir.resolve("manifests"));
        backend = new FakeBackend(catalog(dir), manifests);
        Pki pki = Pki.generate(List.of(DawnLikeClient.HOST));
        server = TlsServer.start(new InetSocketAddress("127.0.0.1", 0), pki.serverContext(), backend);
        client = DawnLikeClient.trusting(pki.ca(), "127.0.0.1", server.port());
    }

    /** A catalog of two cosmetics, as Dawn answers it. */
    static Path catalog(Path dir) throws Exception {
        return Files.writeString(dir.resolve("catalog.json"), """
                {"items": [
                  {"id": {"value": "bunnyEars"}, "type": "COSMETIC_TYPE_HAT", "displayName": "Bunny Ears"},
                  {"id": {"value": "wizardHat"}, "type": "COSMETIC_TYPE_HAT", "displayName": "Wizard Hat"}],
                 "page": {"nextPageToken": "", "totalCount": 2}}
                """);
    }

    @AfterEach
    void stop() {
        client.close();
        server.close();
    }

    @Test
    void answersTheCatalogAsDawnDoesAndTheUsersOwnCosmetics() throws Exception {
        DawnLikeClient.Response catalog = client.request("GET", "/v2/cosmetics/catalog?page_size=1000", null, AUTHORIZED);
        assertEquals(200, catalog.status());
        assertEquals(Files.readString(dir.resolve("catalog.json")), catalog.body());

        JsonObject owned = json(client.request("GET", "/v2/cosmetics/owned?page_size=100", null, AUTHORIZED));
        assertEquals(1, owned.getAsJsonArray("ownerships").size());
        assertEquals("bunnyEars", owned.getAsJsonArray("ownerships").get(0).getAsJsonObject()
                .getAsJsonObject("cosmeticId").get("value").getAsString());

        JsonObject profile = json(client.request("GET", "/v2/profile/me", null, AUTHORIZED)).getAsJsonObject("profile");
        assertEquals(FakeBackend.USER_ID, profile.getAsJsonObject("userId").get("value").getAsString());
        assertEquals(FakeBackend.USER_NAME, profile.get("displayName").getAsString());
        assertEquals(List.of(), backend.unanswered());
    }

    @Test
    void listsWhatItHasNoAnswerFor() throws Exception {
        assertEquals(404, client.request("GET", "/v2/gameplay/me/streak?a=1", null, AUTHORIZED).status());
        // Known, but not with this method.
        assertEquals(404, client.request("DELETE", "/v2/profile/me", null, AUTHORIZED).status());
        assertEquals(List.of("GET /v2/gameplay/me/streak", "DELETE /v2/profile/me"), backend.unanswered());
    }

    @Test
    void refusesACatalogWithoutCosmetics() throws Exception {
        Path empty = Files.writeString(dir.resolve("empty.json"), "{\"items\": []}");
        assertThrows(IOException.class, () -> new FakeBackend(empty, null));
    }

    @Test
    void answersManifestsFromTheFolder() throws Exception {
        Files.createDirectories(manifests.resolve("1.8.9-forge"));
        Files.writeString(manifests.resolve("1.8.9-forge/manifest.json"), "{\"minecraft_version\": \"1.8.9\"}");

        DawnLikeClient.Response manifest =
                client.request("GET", "/v2/deployments/game/stable/1.8.9-forge/manifest.json", null, Map.of());
        assertEquals(200, manifest.status());
        assertEquals("1.8.9", json(manifest).get("minecraft_version").getAsString());

        // A version the folder lacks, or a path that only looks like one, has no answer.
        assertEquals(404, client.request(
                "GET", "/v2/deployments/game/stable/1.20.1-fabric/manifest.json", null, Map.of()).status());
        assertEquals(404, client.request(
                "GET", "/v2/deployments/game/stable/..%2F1.8.9-forge/manifest.json", null, Map.of()).status());
        assertEquals(List.of("GET /v2/deployments/game/stable/1.20.1-fabric/manifest.json",
                "GET /v2/deployments/game/stable/..%2F1.8.9-forge/manifest.json"), backend.unanswered());
    }

    @Test
    void logsInWithATestTokenForTheUser() throws Exception {
        JsonObject serverId = json(client.request("GET", "/v2/minecraft/server-id", null, Map.of()));
        assertEquals(40, serverId.get("token").getAsString().length());

        JsonObject joined = json(client.request(
                "GET", "/v2/minecraft/has-joined/Player?token=" + serverId.get("token").getAsString(), null, Map.of()));
        assertEquals(FakeBackend.USER_ID, subject(joined.get("token").getAsString()));
        assertEquals(FakeBackend.TOKEN_LIFETIME.toSeconds(), joined.get("expiresIn").getAsLong());

        JsonObject refreshed = json(client.request(
                "POST", "/v2/auth/refresh", "{\"refreshToken\":\"" + FakeBackend.REFRESH_TOKEN + "\"}", Map.of()));
        assertEquals(FakeBackend.USER_ID, subject(refreshed.get("accessToken").getAsString()));
        assertEquals(FakeBackend.USER_ID, refreshed.getAsJsonObject("userId").get("value").getAsString());
        assertEquals(FakeBackend.USER_ID, subject(backend.accessToken()));
        assertTrue(backend.unanswered().isEmpty(), backend.unanswered().toString());
    }

    @Test
    void equippingChangesTheLoadoutAndTellsTheWebsocket() throws Exception {
        DawnLikeClient.Session ws = client.websocket("/v2/ws", AUTHORIZED);
        JsonObject welcome = JsonParser.parseString(ws.next()).getAsJsonObject();
        assertEquals("welcome", welcome.get("type").getAsString());
        assertEquals(30_000, welcome.get("heartbeat_interval_ms").getAsInt());
        assertFalse(welcome.get("connection_id").getAsString().isEmpty());

        ws.send("{\"type\":\"subscribe\",\"channel\":\"cosmetics.loadout\",\"id\":\"cosmetics.loadout\"}");
        JsonObject subscribed = JsonParser.parseString(ws.next()).getAsJsonObject();
        assertEquals("subscribed", subscribed.get("type").getAsString());
        assertEquals("cosmetics.loadout", subscribed.get("id").getAsString());
        // The real backend refuses this one too.
        ws.send("{\"type\":\"subscribe\",\"channel\":\"presence\",\"id\":\"p1\"}");
        JsonObject refused = JsonParser.parseString(ws.next()).getAsJsonObject();
        assertEquals("PERMISSION_DENIED", refused.get("code").getAsString());
        assertEquals("p1", refused.get("id").getAsString());

        JsonObject before = json(client.request("GET", "/v2/cosmetics/equipped", null, AUTHORIZED))
                .getAsJsonObject("equipped");
        assertEquals(new JsonObject(), before.getAsJsonObject("slots"));
        assertEquals("1", before.get("loadoutRevision").getAsString());

        DawnLikeClient.Response put = client.request("PUT", "/v2/cosmetics/equipped",
                "{\"slots\":{\"COSMETIC_TYPE_HAT\":{\"value\":\"wizardHat\"}}}", AUTHORIZED);
        assertEquals(200, put.status());
        assertEquals("wizardHat", hat(json(put).getAsJsonObject("equipped")));

        JsonObject event = JsonParser.parseString(ws.next()).getAsJsonObject();
        assertEquals("cosmetics.loadout.changed", event.get("event_type").getAsString());
        assertEquals("2", event.getAsJsonObject("payload").get("loadout_revision").getAsString());
        assertEquals(FakeBackend.USER_ID, event.getAsJsonObject("payload").get("user_id").getAsString());

        JsonObject after = json(client.request("GET", "/v2/cosmetics/equipped", null, AUTHORIZED))
                .getAsJsonObject("equipped");
        assertEquals("wizardHat", hat(after));
        assertEquals("2", after.get("loadoutRevision").getAsString());

        // Unequipping everything is an empty slots object.
        client.request("PUT", "/v2/cosmetics/equipped", "{\"slots\":{}}", AUTHORIZED);
        assertEquals(new JsonObject(), json(client.request("GET", "/v2/cosmetics/equipped", null, AUTHORIZED))
                .getAsJsonObject("equipped").getAsJsonObject("slots"));
        ws.close();
    }

    @Test
    void refusesALoadoutWithoutSlots() throws Exception {
        assertEquals(400, client.request("PUT", "/v2/cosmetics/equipped", "{}", AUTHORIZED).status());
    }

    private static JsonObject json(DawnLikeClient.Response response) {
        assertEquals(200, response.status(), response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String hat(JsonObject equipped) {
        return equipped.getAsJsonObject("slots").getAsJsonObject("COSMETIC_TYPE_HAT").get("value").getAsString();
    }

    private static String subject(String jwt) {
        String[] parts = jwt.split("\\.");
        assertEquals(3, parts.length, jwt);
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        return JsonParser.parseString(payload).getAsJsonObject().get("sub").getAsString();
    }
}
