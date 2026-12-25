package me.kixa.banhammer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A punishment GUI opened with `/punishments <player>`. Staff click a ladder
 * type to apply the next punishment on that ladder to the target. Skulls are
 * used for player heads where available.
 */
public final class PunishmentGui implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final BanHammerPlugin plugin;

    /** Open inventories keyed by viewer UUID -> target name. */
    private static final java.util.Map<UUID, String> open = new java.util.concurrent.ConcurrentHashMap<>();

    PunishmentGui(BanHammerPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player viewer, String targetName) {
        plugin.service().resolveAsync(targetName, target -> {
            if (target == null) {
                viewer.sendMessage(plugin.messages().toComponent(
                        plugin.messages().missingArg("player")));
                return;
            }
            Inventory gui = Bukkit.createInventory(null, 54,
                    MM.deserialize("<aqua>" + target.name() + "'s <white>Punishments"));
            open.put(viewer.getUniqueId(), target.name());

            int slot = 0;
            for (String name : plugin.registry().displayNames()) {
                PunishmentRegistry.Entry entry = plugin.registry().get(name);
                if (entry == null) continue;
                ItemStack icon = ladderIcon(entry);
                ItemMeta meta = icon.getItemMeta();
                if (meta != null) {
                    List<Component> lore = new ArrayList<>();
                    lore.add(MM.deserialize(plugin.messages().lang().get("gui-lore-click-to-apply", entry.name())));
                    lore.add(MM.deserialize(plugin.messages().lang().get("gui-lore-ladder-key", entry.key())));
                    meta.lore(lore);
                    meta.displayName(MM.deserialize("<white>" + entry.name()));
                    icon.setItemMeta(meta);
                }
                gui.setItem(slot++, icon);
            }

            // Filler glass
            for (int i = slot; i < 54; i++) {
                if (gui.getItem(i) == null) {
                    ItemStack glass = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
                    ItemMeta gm = glass.getItemMeta();
                    if (gm != null) {
                        gm.displayName(Component.empty());
                        glass.setItemMeta(gm);
                    }
                    gui.setItem(i, glass);
                }
            }

            viewer.openInventory(gui);
        });
    }

    private static ItemStack ladderIcon(PunishmentRegistry.Entry entry) {
        Material mat = switch (entry.actionFor(1).type()) {
            case BAN -> Material.RED_BED;
            case MUTE -> Material.PAPER;
            case WARN -> Material.GOLD_INGOT;
            case KICK -> Material.BARRIER;
            case SMITE -> Material.TOTEM_OF_UNDYING;
        };
        return new ItemStack(mat);
    }

    /** Returns true if the viewer has an open punishment GUI. */
    static boolean hasGui(Player viewer) {
        return open.containsKey(viewer.getUniqueId());
    }

    /** Closes and removes the viewer's GUI tracking. */
    static void closeGui(Player viewer) {
        open.remove(viewer.getUniqueId());
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        Player viewer = (Player) event.getWhoClicked();
        String targetName = open.get(viewer.getUniqueId());
        if (targetName == null) return;

        if (event.getClickedInventory() == null || event.getCurrentItem() == null) return;
        if (!event.getCurrentItem().hasItemMeta()) return;

        ItemStack clicked = event.getCurrentItem();
        String display = clicked.getItemMeta().displayName() == null ? ""
                : clicked.getItemMeta().displayName().toString();

        // Find which ladder entry this slot represents
        PunishmentRegistry.Entry match = null;
        for (String name : plugin.registry().displayNames()) {
            PunishmentRegistry.Entry entry = plugin.registry().get(name);
            if (entry != null && entry.name().equalsIgnoreCase(display.replaceAll("<[^>]+>", ""))) {
                match = entry;
                break;
            }
        }

        if (match == null) {
            event.setCancelled(true);
            return;
        }

        event.setCancelled(true);
        viewer.closeInventory();
        PunishmentRegistry.Entry chosen = match;

        plugin.service().resolveAsync(targetName, target -> {
            if (target == null) {
                viewer.sendMessage(plugin.messages().toComponent(
                        plugin.messages().missingArg("player")));
                return;
            }
            plugin.service().punishTarget(target, chosen, viewer.getName());
        });
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player p) {
            closeGui(p);
        }
    }
}
