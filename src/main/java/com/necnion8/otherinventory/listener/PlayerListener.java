package com.necnion8.otherinventory.listener;

import com.necnion8.otherinventory.OtherInventoryPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.UUID;

/**
 * プレイヤー名をデータベースに記録する (他サーバーから名前で検索できるようにするため)
 */
public final class PlayerListener implements Listener {

    private final OtherInventoryPlugin plugin;

    public PlayerListener(OtherInventoryPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        plugin.sessionManager().execute(repository -> {
            repository.updatePlayerName(uuid, name);
            return null;
        });
    }
}
