package ing.prometheusreengineer.minecraft.dawn.rules;

import ing.prometheusreengineer.jsonproxy.Http.Exchange;
import ing.prometheusreengineer.jsonproxy.Http.Req;
import ing.prometheusreengineer.jsonproxy.Http.Res;
import ing.prometheusreengineer.jsonproxy.Json;
import ing.prometheusreengineer.jsonproxy.Match;
import ing.prometheusreengineer.minecraft.dawn.patch.CosmeticPinner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dawn's catalog, with the cosmetics Dawn has taken out of it ({@link LegacyCosmetics}): every cosmetic in it is
 * answered as owned ({@link GetOwnedCosmetics}).
 */
public final class GetAvailableCosmetics extends BaseRule {
    static final GetAvailableCosmetics INSTANCE = new GetAvailableCosmetics();
    /** Held while the catalog changes; notified once it arrived. */
    static final Object LOCK = new Object();

    /** The cosmetics Dawn itself listed, over all of the catalog's pages. */
    private static final Set<String> listed = new LinkedHashSet<>();
    private static final Set<String> cosmetics = new LinkedHashSet<>();
    private static final Map<String, String> types = new ConcurrentHashMap<>();

    private GetAvailableCosmetics() {
        super(Match.get("/cosmetics/catalog"));
    }

    @Override
    public Res transform(Req req, Res res) {
        Object json = res.isJson() ? res.json() : null;
        if (!(json instanceof Map) || !(Json.get(json, "items") instanceof List)) return res;
        List<Object> items = new ArrayList<>(Json.array(Json.get(json, "items")));
        List<Object> missing;
        synchronized (LOCK) {
            for (Object item : items) {
                Object id = Json.get(item, "id.value");
                if (id instanceof String) listed.add((String) id);
            }
            Object next = Json.get(json, "page.nextPageToken");
            // only the last page tells which ones are missing
            if (next instanceof String && !((String) next).isEmpty()) return res;
            missing = LegacyCosmetics.missingFrom(listed);
        }
        LegacyCosmetics.update();
        if (missing.isEmpty()) return res;
        items.addAll(missing);
        Json.set(json, "items", items);
        log.info("catalog: added %d cosmetic(s) Dawn no longer lists", missing.size());
        return res.withJson(json);
    }

    @Override
    public void observe(Exchange exchange) {
        Object json = exchange.responseJson();
        if (json instanceof Map) {
            List<Object> items = Json.array(Json.get(json, "items"));
            synchronized (LOCK) {
                for (Object item : items) {
                    Object id = Json.get(item, "id.value");
                    if (!(id instanceof String)) continue;
                    cosmetics.add((String) id);
                    Object type = Json.get(item, "type");
                    if (type instanceof String) types.put((String) id, (String) type);
                }
                LOCK.notifyAll();
            }
            log.info("catalog: %d cosmetic(s) received, all unlocked", items.size());
        } else {
            log.error("catalog: not a JSON object, nothing unlocked");
        }
        CosmeticPinner.featherReady();
    }

    /** The catalog's cosmetic ids, in its order. */
    public static List<String> cosmetics() {
        synchronized (LOCK) {
            return new ArrayList<>(cosmetics);
        }
    }

    /** Each cosmetic's type (its loadout slot, such as COSMETIC_TYPE_HAT), as the catalog gives it. */
    public static Map<String, String> types() {
        return Collections.unmodifiableMap(types);
    }
}
