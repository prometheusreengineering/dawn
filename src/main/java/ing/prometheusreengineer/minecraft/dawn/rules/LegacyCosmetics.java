package ing.prometheusreengineer.minecraft.dawn.rules;

import ing.prometheusreengineer.jsonproxy.Json;
import ing.prometheusreengineer.minecraft.dawn.DawnFolder;
import ing.prometheusreengineer.minecraft.log.Log;
import ing.prometheusreengineer.minecraft.util.http.Http;
import ing.prometheusreengineer.minecraft.util.io.AtomicFiles;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every cosmetic Dawn's catalog has ever listed, as its catalog entry, so the ones Dawn takes out of it stay in the
 * wardrobe ({@link GetAvailableCosmetics}). minecraft-dawn-data's record workflow keeps the list up to date;
 * {@code cosmetics.json} is the last copy downloaded.
 */
public final class LegacyCosmetics {
    private LegacyCosmetics() {}

    private static final Log log = Log.get("dawn", "cosmetics");
    static final String DOWNLOAD_URL =
            "https://raw.githubusercontent.com/prometheusreengineering/minecraft-dawn-data/main/cosmetics.json";

    /** Catalog entries by cosmetic id. */
    private static volatile Map<String, Object> entries = Collections.emptyMap();

    /** Where {@link #update} saves the list, from {@link #start} until then. */
    static Path pending;

    /** Reads the last copy downloaded. */
    public static synchronized void start() {
        Path file = DawnFolder.resolve("cosmetics.json");
        load(file);
        pending = file;
    }

    /**
     * Downloads the current list, in the background; only the first call after {@link #start} does. For when the game
     * is up: while it starts, a second thread loading classes breaks Mixin, which then loses those classes for good.
     */
    public static synchronized void update() {
        Path file = pending;
        if (file == null) return;
        pending = null;
        Thread thread = new Thread(() -> download(DOWNLOAD_URL, file), "Prometheus - Dawn legacy cosmetics");
        thread.setDaemon(true);
        thread.start();
    }

    static void load(Path file) {
        if (!Files.exists(file)) return;
        try {
            entries = parse(Files.readAllBytes(file));
            log.info("cosmetics.json: %d cosmetic(s)", entries.size());
        } catch (Exception e) {
            log.warn("cosmetics.json: unreadable, waiting for the download: %s", e.toString());
        }
    }

    static void download(String url, Path file) {
        try {
            byte[] json = Http.get(url);
            entries = parse(json);
            AtomicFiles.write(file, json);
            log.info("downloaded cosmetics.json: %d cosmetic(s)", entries.size());
        } catch (Exception e) {
            log.warn("downloaded cosmetics.json: failed, keeping the last copy: %s", e.toString());
        }
    }

    private static Map<String, Object> parse(byte[] json) {
        Object parsed = Json.parse(json);
        if (!(parsed instanceof Map) || ((Map<?, ?>) parsed).isEmpty()) throw new IllegalArgumentException("not a list of cosmetics");
        return Collections.unmodifiableMap(Json.object(parsed));
    }

    /** The entries of the cosmetics that aren't in {@code listed}. */
    static List<Object> missingFrom(Set<String> listed) {
        List<Object> missing = new ArrayList<>();
        for (Map.Entry<String, Object> entry : entries.entrySet()) {
            if (!listed.contains(entry.getKey()) && entry.getKey().equals(Json.get(entry.getValue(), "id.value"))) {
                missing.add(entry.getValue());
            }
        }
        return missing;
    }
}
