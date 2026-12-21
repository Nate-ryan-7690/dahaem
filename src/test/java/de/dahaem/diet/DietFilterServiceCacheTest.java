package de.dahaem.diet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The snapshot cache of DietFilterService, with a fake clock and a mocked repository: no database. */
class DietFilterServiceCacheTest {

    private static final long SECOND = 1_000_000_000L;

    private DietFilterRepository repository;
    private AtomicLong clock;
    private DietFilterService service;
    private DietRules rules;

    @BeforeEach
    void setUp() {
        repository = mock(DietFilterRepository.class);
        when(repository.loadAll()).thenReturn(Map.of(
                1, new RecipeDietFacts(1, Set.of("Schwein"), List.of(), List.of())));
        when(repository.tagGroups()).thenReturn(Map.of("Schwein", "Tier"));
        when(repository.dataGeneration()).thenReturn(1L);
        clock = new AtomicLong(1000 * SECOND);
        service = new DietFilterService(repository, DietPresets.load(DietPresets.DEFAULT_FILE), 60, clock::get);
        rules = service.rules(null, List.of("Schwein"), null, null, null, false);
    }

    @Test
    void severalRequestsWithinTheTtlLoadTheFactsOnce() {
        assertEquals(DietStatus.HIDDEN, service.judgeAll(rules, List.of(1)).get(1).status());
        clock.addAndGet(59 * SECOND);
        service.judgeAll(rules, List.of(1));
        service.judgeAll(rules, List.of(1));

        verify(repository, times(1)).loadAll();
    }

    @Test
    void theFactsAreReloadedAfterTheTtl() {
        service.judgeAll(rules, List.of(1));
        clock.addAndGet(60 * SECOND);
        service.judgeAll(rules, List.of(1));

        verify(repository, times(2)).loadAll();
    }

    @Test
    void invalidateForcesAReload() {
        service.judgeAll(rules, List.of(1));
        service.invalidate();
        service.judgeAll(rules, List.of(1));

        verify(repository, times(2)).loadAll();
    }

    @Test
    void aReplacedDatabaseDropsTheSnapshot() {
        service.judgeAll(rules, List.of(1));
        when(repository.dataGeneration()).thenReturn(2L);
        service.judgeAll(rules, List.of(1));

        verify(repository, times(2)).loadAll();
    }

    @Test
    void zeroSecondsMeansNoCaching() {
        DietFilterService uncached = new DietFilterService(repository, DietPresets.load(DietPresets.DEFAULT_FILE), 0, clock::get);
        uncached.judgeAll(rules, List.of(1));
        uncached.judgeAll(rules, List.of(1));

        verify(repository, times(2)).loadAll();
    }

    @Test
    void judgingOneRecipeNeverUsesTheSnapshot() {
        service.judgeAll(rules, List.of(1));
        when(repository.loadRecipe(1)).thenReturn(new RecipeDietFacts(1, Set.of(), List.of(), List.of()));

        service.judge(rules, 1);

        verify(repository, times(1)).loadAll();
        verify(repository, times(1)).loadRecipe(1);
    }

    /** Collects the background reloads instead of running them, so a test decides when one happens. */
    private static final class ManualExecutor implements java.util.concurrent.Executor {
        final java.util.List<Runnable> tasks = new java.util.ArrayList<>();

        @Override
        public void execute(Runnable r) {
            tasks.add(r);
        }
    }

    private DietFilterService backgroundService(ManualExecutor executor) {
        return new DietFilterService(repository, DietPresets.load(DietPresets.DEFAULT_FILE), 60, clock::get, executor);
    }

    @Test
    void anExpiredSnapshotIsServedAtOnceAndReloadedInTheBackground() {
        ManualExecutor executor = new ManualExecutor();
        DietFilterService background = backgroundService(executor);
        background.judgeAll(rules, List.of(1));   // first load: inside the request
        clock.addAndGet(61 * SECOND);

        assertEquals(DietStatus.HIDDEN, background.judgeAll(rules, List.of(1)).get(1).status());
        background.judgeAll(rules, List.of(1));
        verify(repository, times(1)).loadAll();   // the requests did not wait for a reload
        assertEquals(1, executor.tasks.size());   // and only one reload was started

        executor.tasks.get(0).run();
        verify(repository, times(2)).loadAll();
        background.judgeAll(rules, List.of(1));
        verify(repository, times(2)).loadAll();   // the fresh snapshot is in use
    }

    @Test
    void invalidateDuringABackgroundReloadIsNotUndone() {
        ManualExecutor executor = new ManualExecutor();
        DietFilterService background = backgroundService(executor);
        background.judgeAll(rules, List.of(1));
        clock.addAndGet(61 * SECOND);
        background.judgeAll(rules, List.of(1));   // starts the background reload
        background.invalidate();
        executor.tasks.get(0).run();               // the late result must not come back as the snapshot

        background.judgeAll(rules, List.of(1));
        verify(repository, times(3)).loadAll();   // first load, the background one, a fresh one after invalidate
    }

    @Test
    void aFailedBackgroundReloadKeepsTheOldSnapshotAndIsRetried() {
        ManualExecutor executor = new ManualExecutor();
        DietFilterService background = backgroundService(executor);
        background.judgeAll(rules, List.of(1));
        clock.addAndGet(61 * SECOND);
        when(repository.loadAll()).thenThrow(new RuntimeException("db down"));
        background.judgeAll(rules, List.of(1));
        executor.tasks.get(0).run();

        assertEquals(DietStatus.HIDDEN, background.judgeAll(rules, List.of(1)).get(1).status());
        assertEquals(2, executor.tasks.size());   // the next request started another attempt
    }
}
