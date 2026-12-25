package me.kixa.banhammer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ObjectComponent;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.object.PlayerHeadObjectContents;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesTest {

    private static final String BAR = "▊";

    private static List<Component> flatten(Component root) {
        List<Component> all = new ArrayList<>();
        collect(root, all);
        return all;
    }

    private static void collect(Component c, List<Component> out) {
        if (c == null) return;
        out.add(c);
        for (Component child : c.children()) collect(child, out);
    }

    /** Plain text with object heads rendered as [HEAD:Name] so positions can be asserted. */
    private static String tagged(Component c) {
        if (c instanceof ObjectComponent oc
                && oc.contents() instanceof PlayerHeadObjectContents ph) {
            return "[HEAD:" + ph.name() + "]";
        }
        StringBuilder sb = new StringBuilder();
        if (c instanceof TextComponent tc) sb.append(tc.content());
        for (Component child : c.children()) sb.append(tagged(child));
        return sb.toString();
    }

    private static List<String> headNames(Component c) {
        List<String> names = new ArrayList<>();
        for (Component part : flatten(c)) {
            if (part instanceof ObjectComponent oc
                    && oc.contents() instanceof PlayerHeadObjectContents ph) {
                names.add(ph.name());
            }
        }
        return names;
    }

    private static boolean hasShadow(Component c) {
        for (Component part : flatten(c)) {
            if (part.style().shadowColor() != null) return true;
        }
        return false;
    }

    private static void assertNoLiteralTags(String mini, Component parsed) {
        String plain = PlainTextComponentSerializer.plainText().serialize(parsed);
        assertFalse(plain.contains("</") || plain.contains("<gradient") || plain.contains("<shadow")
                        || plain.contains("<head") || plain.contains("<icon") || plain.contains("<white")
                        || plain.contains("<aqua") || plain.contains("<bold") || plain.contains("<gray"),
                "literal MiniMessage tag leaked into rendered text: " + plain);
    }

    @Test
    void iconCarriesTyprXNameIdAndTexture() {
        Component icon = Heads.icon();
        ObjectComponent oc = (ObjectComponent) icon;
        PlayerHeadObjectContents head = (PlayerHeadObjectContents) oc.contents();
        assertEquals("TyprX", head.name());
        assertEquals("b13504f2-318b-49cc-aadd-72aeabc25450", head.id().toString());
        assertTrue(head.profileProperties().stream()
                .anyMatch(p -> "textures".equals(p.name()) && Heads.ICON_TEXTURE.equals(p.value())));
    }

    @Test
    void broadcastHasIconPlayerAndPunisherHeadsWithTwoSpaceBannerGap() {
        Messages messages = new Messages(Config.defaults(), Lang.load(null, "en"));
        String mini = messages.broadcast("banned", "Notch", "Unfair Advantages", "Watchdog",
                "MHF_Question", "3 days");
        Component parsed = messages.toComponent(mini);
        assertNoLiteralTags(mini, parsed);

        assertEquals(List.of("Notch", "MHF_Question"), headNames(parsed));
        assertEquals("\nℹ BAN HAMMER  Player [HEAD:Notch] Notch has been banned for "
                + "'Unfair Advantages' by [HEAD:MHF_Question] Watchdog for 3 days\n", tagged(parsed));
        assertTrue(tagged(parsed).contains("BAN HAMMER  Player"));
        assertTrue(hasShadow(parsed));

        String warnMini = messages.broadcast("warned", "Notch", "Spam", "Watchdog", "MHF_Question", null);
        String warnText = tagged(messages.toComponent(warnMini));
        assertFalse(warnText.contains(" for null"));
        assertTrue(warnText.stripTrailing().endsWith("[HEAD:MHF_Question] Watchdog"));
    }

    @Test
    void clearedAndReloadBroadcastsUseIconAndHeads() {
        Messages messages = new Messages(Config.defaults(), Lang.load(null, "en"));

        String clearedMini = messages.cleared("Notch");
        Component cleared = messages.toComponent(clearedMini);
        assertNoLiteralTags(clearedMini, cleared);
        assertEquals(List.of("Notch"), headNames(cleared));
        assertEquals("\nℹ BAN HAMMER  [HEAD:Notch] Notch's punishments have been revoked\n",
                tagged(cleared));

        String reloadMini = messages.broadcastReload();
        Component reload = messages.toComponent(reloadMini);
        assertNoLiteralTags(reloadMini, reload);
        assertEquals(List.of(), headNames(reload));
        assertTrue(tagged(reload).contains("All punishments have been reloaded."));
    }

    @Test
    void screensHaveNoHeadsAndMatchSkriptLayout() {
        Messages messages = new Messages(Config.defaults(), Lang.load(null, "en"));
        String permanentMini = messages.screen("banned", "Unfair Advantages", "Watchdog", "Eternity", false);
        Component permanent = messages.toComponent(permanentMini);
        assertNoLiteralTags(permanentMini, permanent);
        assertTrue(headNames(permanent).isEmpty(), "punishment screens must not carry heads");

        String plain = PlainTextComponentSerializer.plainText().serialize(permanent);
        assertTrue(plain.contains("[ᴍᴏᴅᴇʀᴀᴛɪᴏɴ]"));
        assertTrue(plain.contains("You have been banned for 'Unfair Advantages'"));
        assertTrue(plain.contains("Banned by Watchdog"));
        assertTrue(plain.contains("(discord.gg/discordlink)"));
        assertFalse(plain.contains("Expires in"));
        assertTrue(plain.contains(BAR));

        String timedMini = messages.screen("muted", "Toxicity", "Watchdog", "1 week", true);
        Component timed = messages.toComponent(timedMini);
        assertNoLiteralTags(timedMini, timed);
        assertTrue(headNames(timed).isEmpty());
        String timedPlain = PlainTextComponentSerializer.plainText().serialize(timed);
        assertTrue(timedPlain.contains("You have been muted for 'Toxicity'"));
        assertTrue(timedPlain.contains("Expires in 1 week"));
        assertTrue(timedPlain.contains("Muted by Watchdog"));
    }

    @Test
    void listScreensAndFallbacksDoNotLeakLiteralTags() {
        Messages messages = new Messages(Config.defaults(), Lang.load(null, "en"));

        String altsMini = messages.listAlts("Notch", List.of(new Messages.AltStatus("Notch", false, false),
                new Messages.AltStatus("NotchAlt", true, false)), "None");
        Component alts = messages.toComponent(altsMini);
        assertNoLiteralTags(altsMini, alts);
        assertEquals(List.of("Notch", "Notch", "NotchAlt"), headNames(alts));
        String altsPlain = PlainTextComponentSerializer.plainText().serialize(alts);
        assertTrue(altsPlain.contains("Notch's alts:"));
        assertTrue(altsPlain.contains("NotchAlt"));

        for (String[] history : new String[][]{
                {"history", "Notch", "Never joined before"},
                {"warns", "Notch", "No active warnings"}}) {
            String mini = history[0].equals("history")
                    ? messages.listHistory(history[1], List.of(), history[2])
                    : messages.listWarns(history[1], List.of(), history[2]);
            Component parsed = messages.toComponent(mini);
            assertNoLiteralTags(mini, parsed);
            assertEquals(List.of("Notch"), headNames(parsed));
            String plain = PlainTextComponentSerializer.plainText().serialize(parsed);
            assertTrue(plain.contains(history[2]), "fallback missing: " + plain);
            assertTrue(plain.contains(BAR), "fallback bar missing: " + plain);
            assertFalse(plain.contains("</"), "literal closing tag leaked: " + plain);
        }
    }

    @Test
    void shadowCanBeDisabledWithoutLeakingTags() {
        Messages noShadow = new Messages(Config.fromMap(Map.of("use-shadow", false)), Lang.load(null, "en"));
        String mini = noShadow.broadcast("banned", "Notch", "Unfair Advantages", "Watchdog",
                "MHF_Question", "3 days");
        Component parsed = noShadow.toComponent(mini);
        assertNoLiteralTags(mini, parsed);
        assertFalse(hasShadow(parsed));
        assertTrue(tagged(parsed).startsWith("\nℹ BAN HAMMER  Player"));
    }

    @Test
    void playerNamesAreSanitizedBeforeBuildingHeadTags() {
        assertEquals("Notchgradient", Heads.sanitize("Notch</gradient>"));
        assertEquals("MHF_Question", Heads.sanitize("MHF_Question"));
        assertNotNull(Heads.head("<script>alert(1)</script>"));
        assertEquals("[HEAD:scriptalert1scri]",
                tagged(Heads.head("<script>alert(1)</script>")));
    }
}
