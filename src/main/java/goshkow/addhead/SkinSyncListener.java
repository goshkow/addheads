package goshkow.addhead;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Keeps the skin cache in sync with player lifecycle events.
 */
public final class SkinSyncListener implements Listener {

    private final AddHeads plugin;
    private final SkinService skinService;

    public SkinSyncListener(AddHeads plugin, SkinService skinService) {
        this.plugin = plugin;
        this.skinService = skinService;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.captureTabBaseName(player);
        plugin.syncPremiumDefaults(player);
        refreshTab(player);
        // Allow other tab formatters to finish their join setup. Later skin
        // changes already refresh the affected entry through SkinService.
        Schedulers.runForLater(plugin, player, () -> {
            if (player.isOnline()) {
                refreshTab(player);
            }
        }, 40L);
        skinService.refresh(player.getUniqueId(), player.getName());
        // Recheck once after other plugins have had time to apply a custom skin.
        skinService.refreshLater(player.getUniqueId(), player.getName(), 400L);
    }

    private void refreshTab(Player player) {
        plugin.refreshTabView(player);
        plugin.refreshTabListName(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        skinService.invalidate(event.getPlayer().getUniqueId());
        plugin.forgetTabBaseName(event.getPlayer().getUniqueId());
    }
}
