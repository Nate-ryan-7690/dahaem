package de.dahaem.diet;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

/**
 * Applies diet rules to recipes on the server, so the client never receives 11,000 recipes to filter itself.
 * Reusable: {@link #judgeAll} and {@link #judge} take rules and return verdicts by recipe id; the recipe list
 * (and later the full search / paging) only decides what to do with them. No SQL here.
 *
 * <p>Loading the facts of every recipe (catalogue, ingredients, tags) costs a few hundred ms, so
 * {@link #judgeAll} judges against a snapshot kept in memory for {@link #DEFAULT_CACHE_SECONDS} seconds (and dropped
 * by {@link #invalidate()}, or when the database is replaced). A listed verdict can therefore be up to that old;
 * {@link #judge} for one recipe always reads fresh, so the detail view is authoritative.
 *
 * <p>With a refresh executor, an expired snapshot is served at once and reloaded in the background (stale while
 * revalidate), so no page request waits for the load; {@link #warmUp()} loads it at startup. Only a missing snapshot
 * (first start, {@link #invalidate()}, a replaced database) is still loaded by the request that needs it.
 *
 * <p>Presets filter INGREDIENTS only. DAHÄM cannot certify halal or kosher (slaughter, certification): meat
 * certification stays the shopper's responsibility.
 */
public class DietFilterService {

    public static final long DEFAULT_CACHE_SECONDS = 60;

    private final DietFilterRepository repository;
    private final DietPresets presets;
    private final long cacheNanos;
    private final LongSupplier nanoTime;
    private final Executor refresher;
    private Snapshot snapshot;
    private boolean refreshing;

    public DietFilterService(DietFilterRepository repository, DietPresets presets) {
        this(repository, presets, DEFAULT_CACHE_SECONDS, System::nanoTime);
    }

    /** @param cacheSeconds how long the facts of all recipes are reused; 0 reads them on every call */
    public DietFilterService(DietFilterRepository repository, DietPresets presets, long cacheSeconds,
                             LongSupplier nanoTime) {
        this(repository, presets, cacheSeconds, nanoTime, null);
    }

    /** @param refresher runs the background reload of an expired snapshot; null reloads inside the request */
    public DietFilterService(DietFilterRepository repository, DietPresets presets, long cacheSeconds,
                             LongSupplier nanoTime, Executor refresher) {
        this.repository = repository;
        this.presets = presets;
        this.cacheNanos = cacheSeconds * 1_000_000_000L;
        this.nanoTime = nanoTime;
        this.refresher = refresher;
    }

    /** Loads the snapshot now (call it once at startup, off the request path) so the first page does not wait. */
    public void warmUp() {
        snapshot();
    }

    public DietPresets presets() {
        return presets;
    }

    /** The rules for the given request parameters; an unknown preset is an IllegalArgumentException. */
    public DietRules rules(List<String> diets, List<String> excludeTags, List<Integer> excludeItems,
                           List<String> avoidTags, List<Integer> avoidItems, boolean includeUnclear) {
        return DietRules.of(presets, diets, excludeTags, excludeItems, avoidTags, avoidItems, includeUnclear);
    }

    /** A verdict for EVERY recipe that has any facts, by recipe id (recipes without ingredients are UNCLEAR). */
    public Map<Integer, DietVerdict> judgeAll(DietRules rules, Iterable<Integer> recipeIds) {
        Snapshot current = snapshot();
        Map<Integer, RecipeDietFacts> facts = current.facts();
        RecipeDietFilter filter = current.filter();
        Map<Integer, DietVerdict> out = new LinkedHashMap<>();
        for (int id : recipeIds) {
            out.put(id, filter.judge(rules, facts.getOrDefault(id,
                    new RecipeDietFacts(id, java.util.Set.of(), List.of(), List.of()))));
        }
        return out;
    }

    /** Drops the cached facts, e.g. after a tag was written through the API. */
    public synchronized void invalidate() {
        snapshot = null;
    }

    private synchronized Snapshot snapshot() {
        long now = nanoTime.getAsLong();
        long generation = repository.dataGeneration();
        if (snapshot == null || snapshot.generation() != generation) {
            snapshot = load(generation, now);
        } else if (now - snapshot.loadedAt() >= cacheNanos) {
            if (refresher == null || cacheNanos == 0) {
                snapshot = load(generation, now);
            } else if (!refreshing) {
                refreshing = true;
                refresher.execute(() -> refreshInBackground(generation));
            }
        }
        return snapshot;
    }

    private Snapshot load(long generation, long now) {
        return new Snapshot(repository.loadAll(), new RecipeDietFilter(groups(repository.tagGroups())), generation, now);
    }

    /** Loads outside the lock (a request keeps being served from the old snapshot meanwhile), then swaps it in. */
    private void refreshInBackground(long generation) {
        try {
            Snapshot fresh = load(generation, nanoTime.getAsLong());
            synchronized (this) {
                if (snapshot != null && snapshot.generation() == generation) {   // not invalidated or replaced meanwhile
                    snapshot = fresh;
                }
            }
        } catch (RuntimeException e) {
            // keep serving the old snapshot; the next request after the TTL tries again
        } finally {
            synchronized (this) {
                refreshing = false;
            }
        }
    }

    private record Snapshot(Map<Integer, RecipeDietFacts> facts, RecipeDietFilter filter, long generation,
                            long loadedAt) {
    }

    /** The verdict for one recipe, with its unmatched lines in {@link RecipeDietFacts#unmatched()}. */
    public Judged judge(DietRules rules, int recipeId) {
        RecipeDietFacts facts = repository.loadRecipe(recipeId);
        RecipeDietFilter filter = new RecipeDietFilter(groups(repository.tagGroups()));
        return new Judged(filter.judge(rules, facts), facts);
    }

    /** A verdict together with the facts it was made from. */
    public record Judged(DietVerdict verdict, RecipeDietFacts facts) {
    }

    private static java.util.function.Function<String, String> groups(Map<String, String> groups) {
        return new HashMap<>(groups)::get;
    }
}
