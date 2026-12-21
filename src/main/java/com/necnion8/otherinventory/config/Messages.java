package com.necnion8.otherinventory.config;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * config.yml の messages セクションを扱うクラス
 */
public final class Messages {

    private static final Map<String, String> DEFAULTS;

    static {
        Map<String, String> map = new HashMap<>();
        map.put("opening-readonly", "&e閲覧専用モードでインベントリを開きます。アイテムの出し入れや移動はできません。");
        map.put("readonly", "&c閲覧専用のため、インベントリを編集できません。");
        map.put("lock-lost", "&c他のサーバーでこのインベントリが開かれたため、インベントリを閉じました。");
        map.put("disabled-item", "&cこのアイテムは共有インベントリに入れられません。");
        map.put("inspect-empty-hand", "&c調べるアイテムを手に持ってください。");
        map.put("inspect-no-server", "&eこのアイテムには共有インベントリの投入サーバー情報が記録されていません。");
        map.put("inspect-server", "&a投入サーバー: &f%server%");
        map.put("inspect-server-with-origin", "&a投入サーバー: &f%server% &7(初回投入: &f%origin%&7)");
        DEFAULTS = Collections.unmodifiableMap(map);
    }

    private final ConfigurationSection section;
    private final String prefix;

    public Messages(ConfigurationSection section) {
        this.section = section;
        this.prefix = section != null ? color(section.getString("prefix", "")) : "";
    }

    /**
     * 色コード (&amp;) を変換する
     */
    public static String color(String text) {
        return text == null ? "" : ChatColor.translateAlternateColorCodes('&', text);
    }

    /**
     * プレースホルダーを置換する。replacements は「キー, 値, キー, 値...」の形式
     */
    public static String replace(String text, String... replacements) {
        String result = text;
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            result = result.replace("%" + replacements[i] + "%", replacements[i + 1]);
        }
        return result;
    }

    public String get(String key, String... replacements) {
        String raw = section != null ? section.getString(key) : null;
        if (raw == null) {
            raw = DEFAULTS.containsKey(key) ? DEFAULTS.get(key) : key;
        }
        return color(replace(raw, replacements));
    }

    public void send(CommandSender sender, String key, String... replacements) {
        String message = get(key, replacements);
        if (!message.isEmpty()) {
            sender.sendMessage(prefix + message);
        }
    }

    public List<String> getList(String key, String... replacements) {
        if (section == null) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        for (String line : section.getStringList(key)) {
            result.add(color(replace(line, replacements)));
        }
        return result;
    }
}
