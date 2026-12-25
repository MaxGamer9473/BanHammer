package me.kixa.banhammer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoreTest {

    private static final String UUID_A = "11111111-1111-1111-1111-111111111111";
    private static final String UUID_B = "22222222-2222-2222-2222-222222222222";
    private static final String UUID_C = "33333333-3333-3333-3333-333333333333";
    private static final String IP_A = "203.0.113.10";
    private static final String IP_B = "198.51.100.20";

    @TempDir
    Path dir;

    private Store store;
    private Path file;
    private final Logger log = Logger.getLogger("BanHammerTest");

    @BeforeEach
    void setUp() {
        file = dir.resolve("BanHammer").resolve("data.json");
        store = new Store(file, log);
    }

    @AfterEach
    void tearDown() {
        if (store != null) store.shutdown();
    }

    @Test
    void recordsJoinsIpsAndNames() {
        store.recordJoin(UUID_A, "Alice", IP_A);
        store.recordJoin(UUID_B, "Bob", IP_A);
        store.recordJoin(UUID_C, "Carol", IP_B);

        assertEquals(IP_A, store.ipOf(UUID_A));
        assertEquals("Alice", store.nameOf(UUID_A));
        assertEquals(UUID_A, store.findByName("Alice"));
        assertEquals(UUID_A, store.findByName("alice"));
        assertEquals(UUID_C, store.findByName("CAROL"));
        assertNull(store.findByName("nobody"));
        assertNull(store.findByName(""));
        assertNull(store.findByName(null));

        assertEquals(List.of(UUID_A, UUID_B), store.alts(IP_A));
        assertEquals(List.of(UUID_C), store.alts(IP_B));
        assertNull(store.alts("192.0.2.99"));
        assertNull(store.alts(null));

        // repeated join keeps one uuid per ip and updates the name
        store.recordJoin(UUID_A, "Alice2", IP_A);
        assertEquals("Alice2", store.nameOf(UUID_A));
        assertEquals(List.of(UUID_A, UUID_B), store.alts(IP_A));
        assertNull(store.findByName("Alice"));
    }

    @Test
    void exactCaseNameWinsOverCaseInsensitiveMatch() {
        store.recordJoin(UUID_A, "Steve", IP_A);
        store.recordJoin(UUID_B, "steve", IP_B);
        assertEquals(UUID_B, store.findByName("steve"));
        assertEquals(UUID_A, store.findByName("Steve"));
        assertEquals(UUID_A, store.findByName("STEVE"));
    }

    @Test
    void rememberNameCachesMojangLookups() {
        store.rememberName(UUID_C, "Dave");
        assertEquals("Dave", store.nameOf(UUID_C));
        assertEquals(UUID_C, store.findByName("dave"));
        assertNull(store.ipOf(UUID_C));
        assertEquals(0, store.count(UUID_C, "toxicity"));

        store.rememberName(UUID_C, "David");
        assertEquals("David", store.nameOf(UUID_C));
        assertNull(store.findByName("Dave"));

        // no-ops on blank input
        store.rememberName(null, "X");
        store.rememberName("", "X");
        store.rememberName(UUID_C, " ");
        assertEquals("David", store.nameOf(UUID_C));
    }

    @Test
    void bansAndMutesWorkPerUuidAndIp() {
        store.recordJoin(UUID_A, "Alice", IP_A);
        long now = System.currentTimeMillis();
        Store.Punishment ban = new Store.Punishment(now + 60_000, "cheating", "Mod");
        store.setBan(UUID_A, ban);
        assertNotNull(store.ban(UUID_A));
        assertEquals("cheating", store.ban(UUID_A).reason);
        assertEquals("Mod", store.ban(UUID_A).punisher);
        assertNotNull(store.ban(UUID_A.toUpperCase(java.util.Locale.ROOT)));

        Store.Punishment mute = new Store.Punishment(0, "spam", "Mod");
        store.setMute(UUID_A, mute);
        assertNotNull(store.mute(UUID_A));
        assertEquals(0, store.mute(UUID_A).expiresAt);

        store.setBan(IP_A, new Store.Punishment(0, "ban evasion", "Mod"));
        assertNotNull(store.ban(IP_A));
        assertEquals("ban evasion", store.ban(IP_A).reason);

        // hasOngoing sees active ban or mute on the uuid, and on the ip
        assertTrue(store.hasOngoing(UUID_A, IP_A));
        store.clearPunishments(UUID_A);
        assertNull(store.ban(UUID_A));
        assertNull(store.mute(UUID_A));
        assertTrue(store.hasOngoing(UUID_A, IP_A)); // ip ban still active
        assertTrue(store.hasOngoing(UUID_B, IP_A)); // any player on that ip
        assertFalse(store.hasOngoing(UUID_B, IP_B));
        store.clearPunishments(IP_A);
        assertNull(store.ban(IP_A));
        assertFalse(store.hasOngoing(UUID_B, IP_A));
        assertFalse(store.hasOngoing(UUID_B, null));
    }

    @Test
    void expiredBansAndMutesAreClearedLazily() {
        store.recordJoin(UUID_A, "Alice", IP_A);
        long past = System.currentTimeMillis() - 5_000;
        store.setBan(UUID_A, new Store.Punishment(past, "old", "Mod"));
        store.setMute(UUID_A, new Store.Punishment(past, "old", "Mod"));
        assertNull(store.ban(UUID_A));
        assertNull(store.mute(UUID_A));
        assertFalse(store.hasOngoing(UUID_A, IP_A));

        store.setBan(IP_A, new Store.Punishment(past, "old", "Mod"));
        assertNull(store.ban(IP_A));

        // boundary: expiry exactly now or in the future stays active while > now
        store.setBan(UUID_A, new Store.Punishment(System.currentTimeMillis() + 60_000, "new", "Mod"));
        assertNotNull(store.ban(UUID_A));
        // permanent (0) never expires
        store.setMute(UUID_A, new Store.Punishment(0, "perm", "Mod"));
        assertNotNull(store.mute(UUID_A));
    }

    @Test
    void ladderCountersTrackAndDecrement() {
        store.recordJoin(UUID_A, "Alice", IP_A);
        assertEquals(0, store.count(UUID_A, "unfair-advantages"));
        assertEquals(1, store.incrementCount(UUID_A, "unfair-advantages"));
        assertEquals(2, store.incrementCount(UUID_A, "unfair-advantages"));
        store.incrementCount(UUID_A, "toxicity");
        assertEquals(2, store.count(UUID_A, "unfair-advantages"));
        assertEquals(1, store.count(UUID_A, "toxicity"));
        assertTrue(store.hasOngoing(UUID_A, IP_A));

        store.decrementAllCounts(UUID_A);
        assertEquals(1, store.count(UUID_A, "unfair-advantages"));
        assertEquals(0, store.count(UUID_A, "toxicity"));
        assertTrue(store.hasOngoing(UUID_A, IP_A));

        store.decrementAllCounts(UUID_A);
        assertEquals(0, store.count(UUID_A, "unfair-advantages"));
        assertFalse(store.hasOngoing(UUID_A, IP_A));
        assertTrue(store.ban(UUID_A) == null);
        // extra decrements are harmless
        store.decrementAllCounts(UUID_A);
        store.decrementAllCounts(UUID_C);
        assertEquals(0, store.count(UUID_A, "unfair-advantages"));

        store.setCount(UUID_B, "toxicity", 5);
        assertEquals(5, store.count(UUID_B, "toxicity"));
        store.setCount(UUID_B, "toxicity", 0);
        assertEquals(0, store.count(UUID_B, "toxicity"));
        store.setCount(UUID_B, "toxicity", -3);
        assertEquals(0, store.count(UUID_B, "toxicity"));
        assertEquals(0, store.count(UUID_C, "toxicity"));
        assertEquals(0, store.count(UUID_C, null));
    }

    @Test
    void warningsLifecycle() {
        store.recordJoin(UUID_A, "Alice", IP_A);
        assertTrue(store.activeWarnings(UUID_A).isEmpty());
        assertFalse(store.hasOngoing(UUID_A, IP_A));

        Store.Warning w1 = store.addWarning(UUID_A, "rudeness", "Mod1", 0);
        Store.Warning w2 = store.addWarning(UUID_A, "spam", "Mod2", System.currentTimeMillis() + 60_000);
        assertNotNull(w1.id);
        assertEquals(8, w1.id.length());
        assertTrue(w1.id.matches("[0-9a-f]{8}"));
        assertFalse(w1.id.equals(w2.id));
        assertEquals("rudeness", w1.reason);
        assertEquals("Mod1", w1.punisher);
        assertTrue(w1.issuedAt > 0);

        List<Store.Warning> active = store.activeWarnings(UUID_A);
        assertEquals(2, active.size());
        assertEquals(w1.id, active.get(0).id);
        assertEquals(w2.id, active.get(1).id);
        assertTrue(store.hasOngoing(UUID_A, IP_A));

        assertTrue(store.removeWarning(UUID_A, w2.id));
        assertFalse(store.removeWarning(UUID_A, w2.id));
        assertFalse(store.removeWarning(UUID_A, "nope"));
        assertFalse(store.removeWarning(UUID_A, null));
        assertEquals(1, store.activeWarnings(UUID_A).size());

        // expired warnings are pruned lazily
        store.addWarning(UUID_A, "expired", "Mod", System.currentTimeMillis() - 1_000);
        List<Store.Warning> afterPrune = store.activeWarnings(UUID_A);
        assertEquals(1, afterPrune.size());
        assertEquals(w1.id, afterPrune.get(0).id);

        // removeWarning can still remove an active one by id
        assertTrue(store.removeWarning(UUID_A, w1.id));
        assertTrue(store.activeWarnings(UUID_A).isEmpty());
        assertFalse(store.hasOngoing(UUID_A, IP_A));

        store.addWarning(UUID_A, "a", "Mod", 0);
        store.addWarning(UUID_A, "b", "Mod", 0);
        store.addWarning(UUID_A, "c", "Mod", 0);
        assertEquals(3, store.clearWarnings(UUID_A));
        assertEquals(0, store.clearWarnings(UUID_A));
        assertEquals(0, store.clearWarnings(UUID_C));
        assertTrue(store.activeWarnings(UUID_A).isEmpty());
    }

    @Test
    void purgeExpiredSweepsBansMutesAndWarnings() {
        store.recordJoin(UUID_A, "Alice", IP_A);
        store.recordJoin(UUID_B, "Bob", IP_B);
        long past = System.currentTimeMillis() - 1_000;
        long future = System.currentTimeMillis() + 600_000;

        store.setBan(UUID_A, new Store.Punishment(past, "old", "Mod"));
        store.setMute(UUID_A, new Store.Punishment(0, "perm", "Mod"));
        store.addWarning(UUID_A, "old", "Mod", past);
        store.addWarning(UUID_A, "keep", "Mod", 0);
        store.addWarning(UUID_A, "keep2", "Mod", future);
        store.setBan(IP_B, new Store.Punishment(past, "old-ip", "Mod"));
        store.setMute(IP_B, new Store.Punishment(future, "keep-ip", "Mod"));
        store.setBan(UUID_B, new Store.Punishment(future, "keep", "Mod"));

        int removed = store.purgeExpired();
        assertEquals(3, removed); // uuid ban, one warning, ip ban
        assertNull(store.ban(UUID_A));
        assertNotNull(store.mute(UUID_A));
        assertEquals(2, store.activeWarnings(UUID_A).size());
        assertNull(store.ban(IP_B));
        assertNotNull(store.mute(IP_B));
        assertNotNull(store.ban(UUID_B));
        assertEquals(0, store.purgeExpired());
    }

    @Test
    void historyTrimsToConfiguredLimitAndSeparatesUuidFromIp() {
        store.setHistoryLimit(5);
        store.recordJoin(UUID_A, "Alice", IP_A);
        for (int i = 1; i <= 8; i++) store.addHistory(UUID_A, "line " + i);
        store.addHistory(IP_A, "ip line 1");
        store.addHistory(IP_A, "ip line 2");

        assertEquals(List.of("line 4", "line 5", "line 6", "line 7", "line 8"), store.history(UUID_A));
        assertEquals(List.of("ip line 1", "ip line 2"), store.history(IP_A));
        assertTrue(store.history(UUID_B).isEmpty());
        assertTrue(store.history("192.0.2.1").isEmpty());
        store.addHistory(UUID_A, null);
        assertEquals(5, store.history(UUID_A).size());

        // returned list is a copy
        store.history(UUID_A).clear();
        assertEquals(5, store.history(UUID_A).size());

        store.setHistoryLimit(0); // clamped to 1
        store.addHistory(UUID_A, "newest");
        assertEquals(List.of("newest"), store.history(UUID_A));
    }

    @Test
    void stateSurvivesSaveAndReload() throws IOException {
        store.recordJoin(UUID_A, "Alice", IP_A);
        store.recordJoin(UUID_B, "Bob", IP_A);
        store.setCount(UUID_A, "unfair-advantages", 3);
        store.setBan(UUID_A, new Store.Punishment(0, "cheating", "Mod"));
        store.setMute(UUID_A, new Store.Punishment(System.currentTimeMillis() + 600_000, "spam", "Mod"));
        Store.Warning w = store.addWarning(UUID_A, "rudeness", "Mod", 0);
        store.addHistory(UUID_A, "line one");
        store.addHistory(IP_A, "ip line");
        store.setBan(IP_A, new Store.Punishment(0, "evasion", "Mod"));
        store.setHistoryLimit(50);

        store.shutdown();
        assertTrue(Files.exists(file));

        Store reopened = new Store(file, log);
        try {
            assertEquals("Alice", reopened.nameOf(UUID_A));
            assertEquals(IP_A, reopened.ipOf(UUID_A));
            assertEquals(List.of(UUID_A, UUID_B), reopened.alts(IP_A));
            assertEquals(3, reopened.count(UUID_A, "unfair-advantages"));
            assertNotNull(reopened.ban(UUID_A));
            assertEquals("cheating", reopened.ban(UUID_A).reason);
            assertEquals("Mod", reopened.ban(UUID_A).punisher);
            assertNotNull(reopened.mute(UUID_A));
            assertEquals("spam", reopened.mute(UUID_A).reason);
            assertNotNull(reopened.ban(IP_A));
            assertEquals("evasion", reopened.ban(IP_A).reason);
            List<Store.Warning> warnings = reopened.activeWarnings(UUID_A);
            assertEquals(1, warnings.size());
            assertEquals(w.id, warnings.get(0).id);
            assertEquals("rudeness", warnings.get(0).reason);
            assertEquals(List.of("line one"), reopened.history(UUID_A));
            assertEquals(List.of("ip line"), reopened.history(IP_A));
        } finally {
            reopened.shutdown();
        }
    }

    @Test
    void corruptDataFileIsMovedAsideAndStoreStartsEmpty() throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{ this is not json", StandardCharsets.UTF_8);
        Store fresh = new Store(file, log);
        try {
            assertFalse(Files.exists(file));
            try (var stream = Files.list(file.getParent())) {
                List<Path> backups = stream.filter(p -> p.getFileName().toString().startsWith("data.json.corrupt-")).toList();
                assertEquals(1, backups.size());
                assertEquals("{ this is not json", Files.readString(backups.get(0), StandardCharsets.UTF_8));
            }
            assertNull(fresh.nameOf(UUID_A));
            assertNull(fresh.alts(IP_A));
            assertTrue(fresh.history(UUID_A).isEmpty());
        } finally {
            fresh.shutdown();
        }
    }

    @Test
    void nonObjectJsonIsTreatedAsCorrupt() throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "[1, 2, 3]", StandardCharsets.UTF_8);
        Store fresh = new Store(file, log);
        try {
            assertFalse(Files.exists(file));
            assertNull(fresh.ban(UUID_A));
        } finally {
            fresh.shutdown();
        }
    }

    @Test
    void nullMembersInSavedDataAreNormalised() throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {
                  "players": {
                    "11111111-1111-1111-1111-111111111111": {
                      "name": "Alice",
                      "ip": "203.0.113.10",
                      "counts": {"toxicity": 2},
                      "ban": {"expiresAt": 0, "reason": null, "punisher": null},
                      "warnings": [{"reason": null, "punisher": null, "expiresAt": 0}],
                      "history": ["kept", null]
                    },
                    "broken": "not-an-object"
                  },
                  "ips": {
                    "203.0.113.10": {"uuids": ["11111111-1111-1111-1111-111111111111", null], "history": null}
                  }
                }
                """, StandardCharsets.UTF_8);
        Store fresh = new Store(file, log);
        try {
            assertEquals("Alice", fresh.nameOf(UUID_A));
            assertEquals(2, fresh.count(UUID_A, "toxicity"));
            assertNotNull(fresh.ban(UUID_A));
            assertEquals("", fresh.ban(UUID_A).reason);
            List<Store.Warning> ws = fresh.activeWarnings(UUID_A);
            assertEquals(1, ws.size());
            assertFalse(ws.get(0).id.isBlank());
            assertEquals(List.of("kept"), fresh.history(UUID_A));
            assertEquals(List.of(UUID_A), fresh.alts(IP_A));
        } finally {
            fresh.shutdown();
        }
    }
}
