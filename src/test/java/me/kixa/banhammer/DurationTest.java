package me.kixa.banhammer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurationTest {

    @Test
    void parsesCompactUnits() {
        assertEquals(new Duration(3L * 86400L, false), Duration.parse("3d"));
        assertEquals(new Duration(86_400L + 43_200L, false), Duration.parse("1d12h"));
        assertEquals(new Duration(2L * 604_800L, false), Duration.parse("2 weeks"));
        assertEquals(new Duration(2_592_000L, false), Duration.parse("1mo"));
        assertEquals(new Duration(31_536_000L, false), Duration.parse("1y"));
        assertEquals(new Duration(90L, false), Duration.parse("90s"));
        assertEquals(new Duration(3600L, false), Duration.parse("3600"));
        assertEquals(new Duration(129_600L, false), Duration.parse("1d 12h"));
        assertEquals(new Duration(129_600L, false), Duration.parse("1d  12h"));
        assertNull(Duration.parse("2, 30m"));
    }

    @Test
    void parsesPermanentAliases() {
        for (String s : new String[]{"permanent", "PERM", "forever", "eternal", "eternity", "never", "-1", " permanent "}) {
            Duration d = Duration.parse(s);
            assertNotNull(d, s);
            assertTrue(d.permanent(), s);
            assertTrue(d.neverExpires(), s);
        }
    }

    @Test
    void zeroIsAValidDurationWithNoExpiry() {
        Duration z = Duration.parse("0");
        assertNotNull(z);
        assertEquals(0L, z.seconds());
        assertFalse(z.permanent());
        assertTrue(z.neverExpires());
        assertEquals(0L, z.expiryFrom(1_000_000L));
    }

    @Test
    void rejectsGarbageAndOverflow() {
        assertNull(Duration.parse(null));
        assertNull(Duration.parse(""));
        assertNull(Duration.parse("   "));
        assertNull(Duration.parse("banana"));
        assertNull(Duration.parse("3x"));
        assertNull(Duration.parse("d3"));
        assertNull(Duration.parse("3d 4"));
        assertNull(Duration.parse("3d4"));
        assertNull(Duration.parse("99999999999999999999d"));
        assertNull(Duration.parse("999999999999999999999999999999"));
        assertNull(Duration.parse("3d banana"));
    }

    @Test
    void millisecondRoundingNeverReturnsZeroForPositiveInput() {
        assertEquals(new Duration(1L, false), Duration.parse("1ms"));
        assertEquals(new Duration(2L, false), Duration.parse("1500ms"));
    }

    @Test
    void displayAndExpiry() {
        assertEquals("3 days", Duration.parse("3d").display());
        assertEquals("1 hour 30 minutes", Duration.parse("90m").display());
        assertEquals("Eternity", Duration.PERMANENT.display());
        long now = 1_700_000_000_000L;
        assertEquals(now + 3_600_000L, Duration.parse("1h").expiryFrom(now));
        assertEquals(0L, Duration.PERMANENT.expiryFrom(now));
        assertFalse(Duration.parse("1h").neverExpires());
    }

    @Test
    void humanizeEdgeCases() {
        assertEquals("0 seconds", Util.humanize(0));
        assertEquals("1 year 2 days", Util.humanize(31_536_000L + 2L * 86_400L));
        assertEquals("Eternity", Util.humanize(Util.ETERNITY_SECONDS + 1L));
        assertEquals("Eternity", Util.humanize(-1));
        assertEquals("1 second", Util.humanize(1));
    }
}
