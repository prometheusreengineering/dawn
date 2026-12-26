package ing.prometheusreengineer.minecraft.dawn.fake;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dawn's backend for one made-up user, {@code PrometheusTest}, who owns one cosmetic and wears nothing:
 *
 * <ul>
 *   <li>The catalog and each version's manifest are Dawn's own: they're public, so the patch's CI downloads them once
 *       per run ({@code dawn_targets.py plan}).
 *   <li>Everything about the user is fixed, in {@code replies.json}, in the shape the real backend answers.
 *   <li>The equipped loadout is kept: {@code PUT cosmetics/equipped} replaces its slots and bumps its revision, the next
 *       {@code GET} returns it, and every websocket subscribed to {@code cosmetics.loadout} is told, as the real
 *       backend does, so Dawn fetches it again.
 *   <li>Login gives an unsigned test JWT for the user. Dawn only reads the token's subject.
 * </ul>
 *
 * <p>What it has no answer for is a 404, listed in {@link #unanswered()}. Thread-safe.
 */
final class FakeBackend {
    private static final Logger log = LoggerFactory.getLogger(FakeBackend.class);

    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    static final String JSON = "application/json; charset=utf-8";
    static final String USER_ID = "00000000-0000-4000-8000-00000000da00";
    static final String USER_NAME = "PrometheusTest";
    static final String LOADOUT_CHANNEL = "cosmetics.loadout";
    /** The real backend refuses this one to an account like the test user's. */
    static final String REFUSED_CHANNEL = "presence";
    static final Duration TOKEN_LIFETIME = Duration.ofMinutes(15);
    static final Duration HEARTBEAT = Duration.ofSeconds(30);
    static final String REFRESH_TOKEN = "dawn-fake-refresh";
    private static final Pattern MANIFEST =
            Pattern.compile("/v2/deployments/game/stable/([0-9][0-9.]*-[a-z]+)/manifest\\.json");

    record Reply(int status, byte[] body) {
        static Reply json(int status, JsonElement body) {
            return new Reply(status, GSON.toJson(body).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** A websocket: the channels it subscribed to, and how to send it a message. */
    interface Session {
        Set<String> channels();

        void send(JsonObject message);
    }

    private final JsonObject replies;
    private final byte[] catalog;
    private final String owned;
    private final Path manifests;
    private final List<Session> sessions = new CopyOnWriteArrayList<>();
    private final Set<String> unanswered = new LinkedHashSet<>();
    private final List<Consumer<String>> unansweredListeners = new CopyOnWriteArrayList<>();
    private final SecureRandom random = new SecureRandom();

    private final JsonObject equipped;
    private long revision;

    /**
     * {@code catalog} is Dawn's catalog as it answers it; {@code manifests} a folder of its manifests, as
     * {@code <minecraft>-<loader>/manifest.json}, or null.
     */
    FakeBackend(Path catalog, Path manifests) throws IOException {
        this.catalog = Files.readAllBytes(catalog);
        this.manifests = manifests;
        try (InputStream in = FakeBackend.class.getResourceAsStream("/replies.json")) {
            replies = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
        JsonArray items = JsonParser.parseString(new String(this.catalog, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("items");
        if (items == null || items.isEmpty()) {
            throw new IOException(catalog + " has no cosmetics");
        }
        owned = items.get(0).getAsJsonObject().getAsJsonObject("id").get("value").getAsString();
        equipped = replies.getAsJsonObject("GET /v2/cosmetics/equipped").getAsJsonObject("equipped").deepCopy();
        revision = equipped.get("loadoutRevision").getAsLong();
    }

    /** An access token for the user, as {@code has-joined} gives it: a test game's DAWN_ACCESS_TOKEN. */
    String accessToken() {
        return Tokens.jwt(USER_ID, TOKEN_LIFETIME);
    }

    // REST

    Reply http(String method, String path, byte[] request) {
        String bare = bare(path);
        if (bare.endsWith("/minecraft/server-id")) {
            JsonObject body = new JsonObject();
            byte[] serverId = new byte[20];
            random.nextBytes(serverId);
            body.addProperty("token", HexFormat.of().formatHex(serverId));
            return Reply.json(200, body);
        }
        if (bare.contains("/minecraft/has-joined/")) {
            JsonObject body = new JsonObject();
            body.addProperty("token", accessToken());
            body.addProperty("refreshToken", REFRESH_TOKEN);
            body.addProperty("expiresIn", TOKEN_LIFETIME.toSeconds());
            return Reply.json(200, body);
        }
        if (bare.endsWith("/auth/refresh")) {
            JsonObject body = new JsonObject();
            body.addProperty("accessToken", accessToken());
            body.addProperty("refreshToken", REFRESH_TOKEN);
            body.addProperty("expiresIn", TOKEN_LIFETIME.toSeconds());
            body.add("userId", value(USER_ID));
            body.addProperty("displayName", USER_NAME);
            return Reply.json(200, body);
        }
        String what = method + " " + bare;
        switch (what) {
            case "GET /v2/cosmetics/catalog" -> {
                return new Reply(200, catalog);
            }
            case "GET /v2/cosmetics/owned" -> {
                return Reply.json(200, ownedCosmetics());
            }
            case "GET /v2/cosmetics/equipped" -> {
                return Reply.json(200, wrapEquipped());
            }
            case "PUT /v2/cosmetics/equipped" -> {
                return equip(request);
            }
            default -> {}
        }
        if (replies.has(what)) {
            return Reply.json(200, replies.get(what));
        }
        Reply manifest = method.equals("GET") ? manifest(bare) : null;
        if (manifest != null) {
            return manifest;
        }
        noteUnanswered(what);
        return error(404, "NOT_FOUND", "dawn-fake has no answer for this");
    }

    /** The manifest for {@code path} from the manifests folder, or null when it isn't one or the folder lacks it. */
    private Reply manifest(String path) {
        Matcher matcher = MANIFEST.matcher(path);
        if (manifests == null || !matcher.matches()) {
            return null;
        }
        Path file = manifests.resolve(matcher.group(1)).resolve("manifest.json");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return new Reply(200, Files.readAllBytes(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private JsonObject ownedCosmetics() {
        JsonObject ownership = new JsonObject();
        ownership.add("userId", value(USER_ID));
        ownership.add("cosmeticId", value(owned));
        ownership.addProperty("grantedAt", "2026-01-01T00:00:00Z");
        ownership.addProperty("grantedBy", "GRANT_SOURCE_PROMO");
        ownership.addProperty("sourceRef", "");
        ownership.add("expiresAt", null);
        JsonArray ownerships = new JsonArray();
        ownerships.add(ownership);
        JsonObject page = new JsonObject();
        page.addProperty("nextPageToken", "");
        page.addProperty("totalCount", 1);
        JsonObject body = new JsonObject();
        body.add("ownerships", ownerships);
        body.add("page", page);
        return body;
    }

    private Reply equip(byte[] request) {
        JsonObject slots;
        try {
            JsonElement parsed = JsonParser.parseString(new String(request, StandardCharsets.UTF_8));
            slots = parsed.isJsonObject() ? parsed.getAsJsonObject().getAsJsonObject("slots") : null;
        } catch (JsonParseException | ClassCastException e) {
            slots = null;
        }
        if (slots == null) {
            return error(400, "INVALID_ARGUMENT", "expected {\"slots\": {...}}");
        }
        JsonObject reply;
        JsonObject event;
        long now;
        synchronized (this) {
            now = ++revision;
            equipped.add("slots", slots.deepCopy());
            equipped.addProperty("loadoutRevision", String.valueOf(now));
            equipped.addProperty("updatedAt", Instant.now().toString());
            reply = wrapEquipped();
            event = loadoutEvent(now);
        }
        log.info("equipped {} (revision {})", GSON.toJson(slots), now);
        for (Session session : sessions) {
            if (session.channels().contains(LOADOUT_CHANNEL)) {
                session.send(event.deepCopy());
            }
        }
        return Reply.json(200, reply);
    }

    private synchronized JsonObject wrapEquipped() {
        JsonObject copy = equipped.deepCopy();
        // The client only needs it to be in the future.
        copy.addProperty("capabilityExpiresAt", Instant.now().plus(Duration.ofDays(1)).toString());
        JsonObject body = new JsonObject();
        body.add("equipped", copy);
        return body;
    }

    private static JsonObject loadoutEvent(long revision) {
        JsonObject payload = new JsonObject();
        payload.addProperty("kind", "changed");
        payload.addProperty("loadout_revision", String.valueOf(revision));
        payload.addProperty("user_id", USER_ID);
        JsonObject event = new JsonObject();
        event.addProperty("type", "event");
        event.addProperty("channel", LOADOUT_CHANNEL);
        event.addProperty("event_id", UUID.randomUUID().toString());
        event.addProperty("event_time", Instant.now().toString());
        event.addProperty("event_type", "cosmetics.loadout.changed");
        event.add("payload", payload);
        return event;
    }

    // Websocket

    void open(Session session) {
        sessions.add(session);
    }

    void closed(Session session) {
        sessions.remove(session);
    }

    JsonObject welcome() {
        JsonObject message = new JsonObject();
        message.addProperty("type", "welcome");
        message.addProperty("connection_id", UUID.randomUUID().toString());
        message.addProperty("server_time", Instant.now().toString());
        message.addProperty("heartbeat_interval_ms", HEARTBEAT.toMillis());
        return message;
    }

    /** The answer to a {@code subscribe}. */
    JsonObject subscribe(JsonObject request) {
        String channel = request.has("channel") ? request.get("channel").getAsString() : "";
        boolean refused = REFUSED_CHANNEL.equals(channel);
        JsonObject reply = new JsonObject();
        reply.addProperty("type", refused ? "error" : "subscribed");
        if (request.has("id")) {
            reply.add("id", request.get("id").deepCopy());
        }
        reply.addProperty("channel", channel);
        if (refused) {
            reply.addProperty("code", "PERMISSION_DENIED");
            reply.addProperty("message", "subscription denied");
        }
        return reply;
    }

    // Unanswered

    void noteUnanswered(String what) {
        boolean added;
        synchronized (unanswered) {
            added = unanswered.add(what);
        }
        if (added) {
            log.warn("no answer for {}", what);
            unansweredListeners.forEach(listener -> listener.accept(what));
        }
    }

    List<String> unanswered() {
        synchronized (unanswered) {
            return new ArrayList<>(unanswered);
        }
    }

    void onUnanswered(Consumer<String> listener) {
        unansweredListeners.add(listener);
    }

    /** A path without its query. */
    static String bare(String path) {
        int query = path.indexOf('?');
        return query < 0 ? path : path.substring(0, query);
    }

    private static JsonObject value(String value) {
        JsonObject wrapped = new JsonObject();
        wrapped.addProperty("value", value);
        return wrapped;
    }

    private static Reply error(int status, String code, String message) {
        JsonObject body = new JsonObject();
        body.addProperty("code", code);
        body.addProperty("message", message);
        return Reply.json(status, body);
    }
}
