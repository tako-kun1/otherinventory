package com.necnion8.otherinventory.command;

import com.necnion8.otherinventory.OtherInventoryPlugin;
import com.necnion8.otherinventory.config.Messages;
import com.necnion8.otherinventory.inventory.ItemCodec;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

/**
 * /otherinventory (/oi) コマンド
 */
public final class OICommand implements TabExecutor {

    private static final String PERM_USE = "otherinventory.use";
    private static final String PERM_EDITABLE = "otherinventory.editable";
    private static final String PERM_OPEN_OTHER = "otherinventory.admin.open";
    private static final String PERM_INSPECT = "otherinventory.admin.inspect";
    private static final String PERM_RELOAD = "otherinventory.admin.reload";

    private final OtherInventoryPlugin plugin;

    public OICommand(OtherInventoryPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Messages messages = plugin.messages();

        if (args.length == 0) {
            openOwn(sender);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help":
                sendHelp(sender, label);
                break;
            case "open":
                if (!sender.hasPermission(PERM_OPEN_OTHER)) {
                    messages.send(sender, "no-permission");
                } else if (!(sender instanceof Player)) {
                    messages.send(sender, "players-only");
                } else if (args.length < 2) {
                    messages.send(sender, "usage-open", "label", label);
                } else {
                    openOther((Player) sender, args[1]);
                }
                break;
            case "inspect":
            case "info":
            case "check":
                if (!sender.hasPermission(PERM_INSPECT)) {
                    messages.send(sender, "no-permission");
                } else if (!(sender instanceof Player)) {
                    messages.send(sender, "players-only");
                } else {
                    inspectHandItem((Player) sender);
                }
                break;
            case "reload":
                if (!sender.hasPermission(PERM_RELOAD)) {
                    messages.send(sender, "no-permission");
                    return true;
                }
                boolean databaseChanged = plugin.reload();
                plugin.messages().send(sender, "reloaded");
                if (databaseChanged) {
                    plugin.messages().send(sender, "reload-db-note");
                }
                break;
            default:
                messages.send(sender, "unknown-subcommand", "label", label);
                break;
        }
        return true;
    }

    private void openOwn(CommandSender sender) {
        if (!(sender instanceof Player)) {
            plugin.messages().send(sender, "players-only");
            return;
        }
        Player player = (Player) sender;
        if (!player.hasPermission(PERM_USE)) {
            plugin.messages().send(player, "no-permission");
            return;
        }
        boolean editable = player.hasPermission(PERM_EDITABLE);
        plugin.sessionManager().open(player, player.getUniqueId(), player.getName(), editable);
    }

    private void openOther(Player viewer, String targetName) {
        Player online = Bukkit.getPlayerExact(targetName);
        if (online != null) {
            plugin.messages().send(viewer, "opening-other", "player", online.getName());
            plugin.sessionManager().open(viewer, online.getUniqueId(), online.getName());
            return;
        }

        // 他サーバーにしかいないプレイヤーも含めてデータベースから検索する
        plugin.sessionManager().query(
                repository -> repository.findPlayerByName(targetName),
                profile -> {
                    if (!viewer.isOnline()) return;
                    if (profile == null) {
                        plugin.messages().send(viewer, "player-not-found", "player", targetName);
                        return;
                    }
                    plugin.messages().send(viewer, "opening-other", "player", profile.name());
                    plugin.sessionManager().open(viewer, profile.uuid(), profile.name());
                },
                error -> {
                    plugin.getLogger().log(Level.WARNING, "プレイヤーの検索に失敗しました: " + targetName, error);
                    if (viewer.isOnline()) {
                        plugin.messages().send(viewer, "load-failed");
                    }
                });
    }

    private void inspectHandItem(Player player) {
        ItemStack item = player.getInventory().getItemInMainHand();
        if (ItemCodec.isEmpty(item)) {
            item = player.getInventory().getItemInOffHand();
        }
        if (ItemCodec.isEmpty(item)) {
            plugin.messages().send(player, "inspect-empty-hand");
            return;
        }

        String serverId = ItemCodec.getServerId(item);
        if (serverId == null || serverId.isEmpty()) {
            plugin.messages().send(player, "inspect-no-server");
            return;
        }

        String originServerId = ItemCodec.getOriginServerId(item);
        if (originServerId != null && !originServerId.isEmpty() && !originServerId.equals(serverId)) {
            plugin.messages().send(player, "inspect-server-with-origin",
                    "server", serverId,
                    "origin", originServerId);
        } else {
            plugin.messages().send(player, "inspect-server", "server", serverId);
        }
    }

    private void sendHelp(CommandSender sender, String label) {
        for (String line : plugin.messages().getList("help", "label", label)) {
            sender.sendMessage(line);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> candidates = new ArrayList<>();
            candidates.add("help");
            if (sender.hasPermission(PERM_OPEN_OTHER)) candidates.add("open");
            if (sender.hasPermission(PERM_INSPECT)) candidates.add("inspect");
            if (sender.hasPermission(PERM_RELOAD)) candidates.add("reload");
            return filter(candidates, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("open") && sender.hasPermission(PERM_OPEN_OTHER)) {
            List<String> names = new ArrayList<>();
            for (Player player : Bukkit.getOnlinePlayers()) {
                names.add(player.getName());
            }
            return filter(names, args[1]);
        }
        return Collections.emptyList();
    }

    private static List<String> filter(List<String> candidates, String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(candidate);
            }
        }
        return result;
    }
}
