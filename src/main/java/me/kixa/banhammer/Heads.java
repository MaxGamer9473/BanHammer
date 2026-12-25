package me.kixa.banhammer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.object.ObjectContents;
import net.kyori.adventure.text.object.PlayerHeadObjectContents;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Player-head chat objects (Paper's Adventure object components). The Skript used
 * {@code <head:Name>} tags everywhere; MiniMessage has no built-in head tag, so
 * {@link Messages} registers {@code <head:Name>} and {@code <icon>} backed by this.
 */
final class Heads {

    /** The "TyprX" head icon the Skript placed at the start of every message (textures property value). */
    static final String ICON_TEXTURE =
            "ewogICJ0aW1lc3RhbXAiIDogMTc1NDA3ODU2Mzg1MywKICAicHJvZmlsZUlkIiA6ICJiMTM1MDRmMjMxOGI0OWNjYWFkZDcyYWVhYmMyNTQ1MCIsCiAgInByb2ZpbGVOYW1lIiA6ICJUeXByWCIsCiAgInNpZ25hdHVyZVJlcXVpcmVkIiA6IHRydWUsCiAgInRleHR1cmVzIiA6IHsKICAgICJTS0lOIiA6IHsKICAgICAgInVybCIgOiAiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS81ZDEzMWQyMjhlZWM4ZTI1NjM4NzQwM2IxNzBlZWU5YWU1M2UyZjQwMmZiNGY2MjBiNzU1MGFjZmZhZTYzYzQiLAogICAgICAibWV0YWRhdGEiIDogewogICAgICAgICJtb2RlbCIgOiAic2xpbSIKICAgICAgfQogICAgfQogIH0KfQ==";

    private static final UUID ICON_ID =
            UUID.fromString("b13504f2-318b-49cc-aadd-72aeabc25450");

    private static final Component ICON = buildIcon();

    private Heads() {}

    /** The banner icon head; empty only if the runtime rejects the component (message still sends). */
    static Component icon() {
        return ICON;
    }

    private static Component buildIcon() {
        try {
            PlayerHeadObjectContents head = ObjectContents.playerHead()
                    .name("TyprX")
                    .id(ICON_ID)
                    .profileProperty(PlayerHeadObjectContents.property("textures", ICON_TEXTURE))
                    .build();
            return Component.object(head);
        } catch (RuntimeException e) {
            return Component.empty();
        }
    }

    /** Head for a player name (online profile when possible, cached profile, then name-only). */
    static Component head(String rawName) {
        String name = sanitize(rawName);
        if (name.isEmpty()) name = "Steve";
        // Online player: use the profile's asObjectContents which includes signed skin.
        try {
            if (Bukkit.getServer() != null) {
                Player online = Bukkit.getPlayerExact(name);
                if (online != null) {
                    var profile = online.getPlayerProfile();
                    // Try to get the textures property from the profile
                    for (var prop : profile.getProperties()) {
                        if ("textures".equalsIgnoreCase(prop.getName())) {
                            String value = prop.getValue();
                            String sig = prop.getSignature();
                            if (value != null && !value.isEmpty()) {
                                PlayerHeadObjectContents.Builder builder = ObjectContents.playerHead()
                                        .name(online.getName())
                                        .id(online.getUniqueId());
                                if (sig != null && !sig.isEmpty()) {
                                    builder.profileProperty(PlayerHeadObjectContents.property("textures", value, sig));
                                } else {
                                    builder.profileProperty(PlayerHeadObjectContents.property("textures", value));
                                }
                                return Component.object(builder.build());
                            }
                        }
                    }
                    // No textures property; try asObjectContents
                    try {
                        return Component.object(profile.asObjectContents());
                    } catch (RuntimeException ignored) {
                    }
                    // Fallback: UUID-based head
                    return Component.object(ObjectContents.playerHead(online.getUniqueId()));
                }
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        // Offline: try UUID-based resolution first (more reliable than name).
        try {
            if (Util.looksLikeUuid(name)) {
                return Component.object(ObjectContents.playerHead(UUID.fromString(name)));
            }
        } catch (RuntimeException ignored) {
        }
        // Last resort: let the client fetch the skin by name.
        try {
            if (PlayerHeadObjectContents.isValidName(name)) {
                return Component.object(ObjectContents.playerHead(name));
            }
        } catch (RuntimeException ignored) {
        }
        return Component.object(ObjectContents.playerHead("Steve"));
    }

    /** Keeps only characters a Minecraft user name may contain (so MiniMessage tags stay intact). */
    static String sanitize(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.length() == 36 && Util.looksLikeUuid(trimmed)) return trimmed;
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < trimmed.length() && sb.length() < 16; i++) {
            char c = trimmed.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
