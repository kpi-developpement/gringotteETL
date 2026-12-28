package com.kyntus.gringotts_sync.service;

import com.kyntus.gringotts_sync.domain.Intervention;
import com.kyntus.gringotts_sync.dto.ImportResponse;
import com.kyntus.gringotts_sync.integration.PhpApiClient;
import com.kyntus.gringotts_sync.repository.InterventionRepository;
import com.kyntus.gringotts_sync.repository.SyncStateRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.HttpServerErrorException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/**
 * Vide les tables à chaque test : ne tourne que sur une base jetable, déclarée par GRINGOTTS_TEST_DB_URL
 * (ex: jdbc:postgresql://localhost:5432/gringotts_test).
 */
@EnabledIfEnvironmentVariable(named = "GRINGOTTS_TEST_DB_URL", matches = "jdbc:.+")
@SpringBootTest(properties = {
        "spring.datasource.url=${GRINGOTTS_TEST_DB_URL}",
        "kyntus.auto-sync.enabled=false"
})
class SyncEngineIntegrationTests {

    private static final String PERIOD = "2026_M12";

    @Autowired SyncOrchestrator engine;
    @Autowired InterventionRepository interventions;
    @Autowired SyncStateRepository states;
    @MockitoBean PhpApiClient api;

    /** Bytel simulé : id -> état. */
    private final Map<String, String> bytel = new ConcurrentSkipListMap<>();
    private final List<String> importedPages = new CopyOnWriteArrayList<>();
    private final List<List<String>> healCalls = new CopyOnWriteArrayList<>();
    private volatile boolean healFails = false;
    private volatile Runnable duringHeal = () -> {};

    @BeforeEach
    void setUp() {
        interventions.truncateInterventions();
        states.deleteAll();
        when(api.triggerImport(anyInt(), anyInt(), anyString())).thenAnswer(c -> page(c.getArgument(0), c.getArgument(1), c.getArgument(2)));
        when(api.healData(anyList())).thenAnswer(c -> heal(c.getArgument(0)));
    }

    @AfterEach
    void tearDown() {
        engine.stopSync();
        engine.stopHealer();
        waitFor("arrêt", 20, () -> !engine.isBusy());
    }

    private void put(int from, int to, String etat) {
        for (int i = from; i < to; i++) bytel.put(String.format("EPS%05d", i), etat);
    }

    private ImportResponse page(int offset, int limit, String period) {
        importedPages.add(period + "@" + offset);
        // Seul PERIOD contient des données, les autres périodes sont vides
        List<String> ids = period.equals(PERIOD) ? bytel.keySet().stream().skip(offset).limit(limit).toList() : List.of();
        ImportResponse r = new ImportResponse();
        r.setOk(true);
        r.setBatchCount(ids.size());
        r.setNextOffset(offset + ids.size());
        r.setTotalApi(period.equals(PERIOD) ? bytel.size() : 0);
        r.setData(ids.stream().map(id -> Intervention.builder().idIntervention(id).etat(bytel.get(id))
                .dateModificationEtat(LocalDateTime.of(2026, 12, 1, 8, 0).plusDays(bytel.get(id).length()))
                .periode("2026-M12").build()).toList());
        return r;
    }

    private Map<String, Object> heal(List<String> ids) {
        healCalls.add(ids);
        if (healFails) throw HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "KO", new HttpHeaders(), new byte[0], null);
        Map<String, Object> data = new HashMap<>();
        for (String id : ids) data.put(id, Map.of("identifiant", id, "etat", bytel.get(id)));
        duringHeal.run();
        return Map.of("ok", true, "data", data);
    }

    private void waitFor(String what, int seconds, BooleanSupplier ok) {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (!ok.getAsBoolean()) {
            if (System.currentTimeMillis() > end) fail("Délai dépassé : " + what);
            try { Thread.sleep(100); } catch (InterruptedException e) { throw new IllegalStateException(e); }
        }
    }

    private void scan() {
        int before = importedPages.size();
        // Le thread précédent peut mettre quelques ms à se terminer
        waitFor("démarrage", 5, () -> {
            engine.startPeriodSync(List.of(PERIOD));
            return engine.isRunning() || importedPages.size() > before;
        });
        waitFor("scan", 25, () -> !engine.isRunning());
    }

    private long count(java.util.function.Predicate<Intervention> p) {
        return interventions.findByPeriode(PERIOD).stream().filter(p).count();
    }

    private boolean detailSays(Intervention i, String etat) {
        return i.getDetailIntervention() != null && i.getDetailIntervention().contains(etat);
    }

    @Test
    void restartingAFinishedPeriodFetchesNewRowsAndOnlyChangedDetails() {
        put(0, 40, "PLANIFIE");
        scan();
        engine.startHealer("AUTO");
        waitFor("détails", 25, () -> count(i -> detailSays(i, "PLANIFIE")) == 40);
        int callsBefore = healCalls.size();

        put(0, 5, "CLOTURE");
        put(40, 45, "PLANIFIE");
        scan();
        assertEquals(45, count(i -> true));
        waitFor("détails rafraîchis", 45, () -> count(i -> detailSays(i, "CLOTURE")) == 5 && count(i -> detailSays(i, "PLANIFIE")) == 40);

        Set<String> refetched = new TreeSet<>();
        healCalls.subList(callsBefore, healCalls.size()).forEach(refetched::addAll);
        assertEquals(10, refetched.size(), "seuls les EPS nouveaux ou modifiés sont redemandés");
    }

    @Test
    void healerNeverOverwritesAFresherState() {
        put(0, 10, "PLANIFIE");
        scan();
        duringHeal = () -> {
            duringHeal = () -> {};
            put(0, 10, "CLOTURE");
            scan();
        };
        engine.startHealer("AUTO");
        waitFor("détail final", 45, () -> count(i -> detailSays(i, "CLOTURE")) == 10);
        assertEquals(10, count(i -> "CLOTURE".equals(i.getEtat())));
    }

    @Test
    void failedDetailsStayInTheQueueWithABackoffAndKeepTheOldDetail() {
        put(0, 10, "PLANIFIE");
        scan();
        List<Intervention> rows = interventions.findByPeriode(PERIOD);
        rows.getFirst().setDetailIntervention("{\"etat\":\"ANCIEN\"}");
        rows.getFirst().setDetailStale(true);
        interventions.saveAll(rows);

        healFails = true;
        engine.startHealer("AUTO");
        waitFor("échec enregistré", 40, () -> count(i -> i.getDetailNextTry() != null) == 10);
        assertEquals(1, count(i -> detailSays(i, "ANCIEN")));
        assertFalse(engine.hasDetailsToFetch(), "pas de réessai immédiat");
        assertEquals(10, interventions.countDetailsToFetch(LocalDateTime.now().plusHours(2)), "réessai automatique plus tard");
    }

    @Test
    void recentPeriodPreemptsALongHistoricalScan() {
        put(0, 1500, "PLANIFIE");
        engine.startPeriodSync(List.of(PERIOD));
        waitFor("première page", 10, () -> importedPages.size() >= 2);
        engine.prioritize(List.of("2027_M01"));
        waitFor("fin", 40, () -> !engine.isRunning());

        int first = importedPages.indexOf("2027_M01@0");
        assertTrue(first > 0 && first < 5, "priorité prise en cours de scan : " + importedPages);
        assertEquals(1500, count(i -> true));
        assertEquals(1, Collections.frequency(importedPages, PERIOD + "@0"), "reprise à l'offset, pas depuis zéro");
    }

    @Test
    void emptyPeriodEndsInsteadOfLoopingForever() {
        engine.startPeriodSync(List.of("2027_M01"));
        waitFor("fin", 15, () -> !engine.isRunning());
        assertTrue(importedPages.size() <= 3, importedPages.toString());
        assertTrue(states.findById("last_sync_2027_M01").isPresent());
    }
}
