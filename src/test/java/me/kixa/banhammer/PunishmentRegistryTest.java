package me.kixa.banhammer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PunishmentRegistryTest {

    private static final String USER_LADDER = """
            punishments:
              unfair-advantages:
                name: "Unfair Advantages"
                actions:
                  - type: ban
                    duration: "3d"
                  - type: ban
                    duration: "7d"
                  - type: ban
                    duration: "14d"
                  - type: ban
                    duration: "30d"
                  - type: ban
                    duration: "permanent"
            """;

    private static PunishmentRegistry.LoadResult writeAndLoad(Path dir, String yaml) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("punishments.yml"), yaml, StandardCharsets.UTF_8);
        return PunishmentRegistry.load(dir);
    }

    @Test
    void exactUserLadderParsesWithEscalationAndLastRepeats(@TempDir Path dir) throws IOException {
        PunishmentRegistry.LoadResult result = writeAndLoad(dir, USER_LADDER);
        assertTrue(result.warnings().isEmpty(), () -> "unexpected warnings: " + result.warnings());
        PunishmentRegistry reg = result.registry();
        assertEquals(1, reg.size());
        PunishmentRegistry.Entry e = reg.get("unfair-advantages");
        assertNotNull(e);
        assertEquals("unfair-advantages", e.key());
        assertEquals("Unfair Advantages", e.name());
        assertEquals(5, e.actions().size());

        long[] expectedSeconds = {3L * 86400L, 7L * 86400L, 14L * 86400L, 30L * 86400L, -1L};
        for (int i = 0; i < 5; i++) {
            PunishmentRegistry.Action a = e.actionFor(i + 1);
            assertEquals(PunishmentRegistry.ActionType.BAN, a.type());
            assertEquals(expectedSeconds[i], a.duration().seconds());
            assertEquals(i == 4, a.duration().permanent());
        }
        // counts beyond the ladder repeat the final action forever
        assertSame(e.actionFor(5), e.actionFor(6));
        assertSame(e.actionFor(5), e.actionFor(100));
        assertSame(e.actionFor(1), e.actionFor(0));
        assertSame(e.actionFor(1), e.actionFor(-3));
        assertNotSame(e.actionFor(1), e.actionFor(2));
    }

    @Test
    void lookupNormalisesKeyAndDisplayName(@TempDir Path dir) throws IOException {
        PunishmentRegistry reg = writeAndLoad(dir, USER_LADDER).registry();
        PunishmentRegistry.Entry e = reg.get("unfair-advantages");
        assertSame(e, reg.get("Unfair Advantages"));
        assertSame(e, reg.get("UNFAIR_ADVANTAGES"));
        assertSame(e, reg.get("  unfair advantages "));
        assertSame(e, reg.get("unfair--advantages"));
        assertNull(reg.get("nonsense"));
        assertNull(reg.get(""));
        assertNull(reg.get(null));
        assertEquals(List.of("Unfair Advantages"), reg.displayNames());
        assertFalse(reg.isEmpty());
    }

    @Test
    void bundledDefaultLoadsCleanly(@TempDir Path dir) throws IOException {
        PunishmentRegistry.LoadResult result = PunishmentRegistry.bundledDefault();
        assertTrue(result.warnings().isEmpty(), () -> "unexpected warnings: " + result.warnings());
        PunishmentRegistry reg = result.registry();
        assertEquals(2, reg.size());
        assertNotNull(reg.get("unfair-advantages"));
        assertNotNull(reg.get("toxicity"));
        assertEquals(5, reg.get("unfair-advantages").actions().size());
        assertTrue(reg.get("toxicity").actions().stream()
                .anyMatch(a -> a.type() == PunishmentRegistry.ActionType.WARN));
    }

    @Test
    void missingFileIsCopiedFromBundledDefault(@TempDir Path dir) throws IOException {
        Path configDir = dir.resolve("BanHammer");
        PunishmentRegistry.LoadResult result = PunishmentRegistry.load(configDir);
        assertTrue(Files.exists(configDir.resolve("punishments.yml")));
        assertTrue(result.count() >= 2);
        assertNotNull(result.registry().get("unfair-advantages"));
        assertNotNull(result.registry().get("toxicity"));
    }

    @Test
    void invalidActionsAreSkippedWithWarnings(@TempDir Path dir) throws IOException {
        String yaml = """
                punishments:
                  messy:
                    actions:
                      - type: ban
                      - type: ban
                        duration: "0s"
                      - type: explode
                        duration: "3d"
                      - just-a-string
                      - type: mute
                        duration: "banana"
                      - type: warn
                      - type: warn
                        duration: "5m"
                      - type: mute
                        duration: "2w"
                      - type: kick
                        duration: "garbage-ignored"
                """;
        PunishmentRegistry.LoadResult result = writeAndLoad(dir, yaml);
        PunishmentRegistry.Entry e = result.registry().get("messy");
        assertNotNull(e);
        // name falls back to proper-cased key
        assertEquals("Messy", e.name());
        assertEquals(4, e.actions().size());
        assertEquals(PunishmentRegistry.ActionType.WARN, e.actions().get(0).type());
        assertEquals(Duration.PERMANENT, e.actions().get(0).duration());
        assertEquals(PunishmentRegistry.ActionType.WARN, e.actions().get(1).type());
        assertEquals(300L, e.actions().get(1).duration().seconds());
        assertEquals(PunishmentRegistry.ActionType.MUTE, e.actions().get(2).type());
        assertEquals(2L * 604_800L, e.actions().get(2).duration().seconds());
        assertEquals(PunishmentRegistry.ActionType.KICK, e.actions().get(3).type());
        // 5 skipped: missing duration, zero duration, unknown type, non-map, bad mute duration
        assertEquals(5, result.warnings().size(), () -> "warnings: " + result.warnings());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("missing 'duration'")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("greater than zero")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("unknown type 'explode'")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("expected a map")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("cannot read duration 'banana'")));
    }

    @Test
    void warnDurationZeroBecomesPermanentAndNumericDurationIsSeconds(@TempDir Path dir) throws IOException {
        String yaml = """
                punishments:
                  mixed:
                    name: "Mixed"
                    actions:
                      - type: warn
                        duration: "0s"
                      - type: ban
                        duration: 3600
                """;
        PunishmentRegistry.LoadResult result = writeAndLoad(dir, yaml);
        PunishmentRegistry.Entry e = result.registry().get("mixed");
        assertEquals(Duration.PERMANENT, e.actions().get(0).duration());
        assertEquals(3600L, e.actions().get(1).duration().seconds());
    }

    @Test
    void laddersWithNoValidActionsOrBadShapeAreSkipped(@TempDir Path dir) throws IOException {
        String yaml = """
                punishments:
                  empty-actions:
                    name: "Empty"
                    actions: []
                  not-a-map: "hello"
                  all-bad:
                    name: "All Bad"
                    actions:
                      - type: nope
                      - type: ban
                        duration: "soon"
                  good:
                    name: "Good"
                    actions:
                      - type: kick
                """;
        PunishmentRegistry.LoadResult result = writeAndLoad(dir, yaml);
        assertEquals(1, result.registry().size());
        assertNotNull(result.registry().get("good"));
        assertNull(result.registry().get("empty-actions"));
        assertNull(result.registry().get("not-a-map"));
        assertNull(result.registry().get("all-bad"));
        assertEquals(5, result.warnings().size(), () -> "warnings: " + result.warnings());
    }

    @Test
    void duplicateKeyOrNameNormalisingToSameTokenIsSkipped(@TempDir Path dir) throws IOException {
        String yaml = """
                punishments:
                  bad-stuff:
                    name: "Bad Stuff"
                    actions:
                      - type: kick
                  "bad stuff":
                    name: "Other Name"
                    actions:
                      - type: kick
                  other-key:
                    name: "bad_stuff"
                    actions:
                      - type: kick
                  fine:
                    name: "Fine"
                    actions:
                      - type: kick
                """;
        PunishmentRegistry.LoadResult result = writeAndLoad(dir, yaml);
        assertEquals(2, result.registry().size());
        assertNotNull(result.registry().get("bad-stuff"));
        assertNotNull(result.registry().get("fine"));
        assertNull(result.registry().get("other-key"));
        assertEquals(2, result.warnings().size(), () -> "warnings: " + result.warnings());
        assertTrue(result.warnings().stream().allMatch(w -> w.contains("duplicates 'bad-stuff'")));
    }

    @Test
    void brokenYamlAndMissingSectionsThrow(@TempDir Path dir) {
        assertThrows(IOException.class, () -> writeAndLoad(dir, "punishments: [unclosed"));
        assertThrows(IOException.class, () -> writeAndLoad(dir, "other: true"));
        assertThrows(IOException.class, () -> writeAndLoad(dir, "punishments: {}"));
        assertThrows(IOException.class, () -> writeAndLoad(dir, "punishments: []"));
        assertThrows(IOException.class, () -> writeAndLoad(dir, "- just\n- a list\n"));
        IOException allInvalid = assertThrows(IOException.class, () -> writeAndLoad(dir, """
                punishments:
                  broken:
                    actions:
                      - type: ban
                """));
        assertTrue(allInvalid.getMessage().contains("no valid punishment ladders"));
    }

    @Test
    void duplicateYamlKeysAreRejected(@TempDir Path dir) {
        assertThrows(IOException.class, () -> writeAndLoad(dir, """
                punishments:
                  same:
                    actions:
                      - type: kick
                  same:
                    actions:
                      - type: kick
                """));
    }

    @Test
    void emptyRegistryBehaviour() {
        PunishmentRegistry reg = PunishmentRegistry.empty();
        assertTrue(reg.isEmpty());
        assertEquals(0, reg.size());
        assertNull(reg.get("anything"));
        assertTrue(reg.entries().isEmpty());
        assertTrue(reg.displayNames().isEmpty());
    }
}
