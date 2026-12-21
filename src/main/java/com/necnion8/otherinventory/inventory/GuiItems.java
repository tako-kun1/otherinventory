package com.necnion8.otherinventory.inventory;

import com.necnion8.otherinventory.config.Messages;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * GUI で使用する操作用アイテム (枠・ページボタン等) を生成する。
 * <p>
 * 1.12.2 でも動作するよう、以下の互換処理を行う。
 * <ul>
 *   <li>{@code GRAY_STAINED_GLASS_PANE} 等の 1.13+ マテリアル名が 1.12.2 に存在しない場合、
 *       {@code STAINED_GLASS_PANE} + ダメージ値 (色) に自動変換する。</li>
 *   <li>{@code PersistentDataContainer} は 1.14+ 専用のため使用せず、
 *       表示名の先頭に不可視の色コードマーカーを付与して操作用アイテムを識別する。</li>
 * </ul>
 */
public final class GuiItems {

    /** 操作用アイテムであることを示す不可視マーカー (色コードの並び) */
    private static final String CONTROL_MARKER = ChatColor.COLOR_CHAR + "0"
            + ChatColor.COLOR_CHAR + "o"
            + ChatColor.COLOR_CHAR + "i"
            + ChatColor.COLOR_CHAR + "r";

    private final ConfigurationSection section;
    private final Logger logger;

    private final ItemStack filler;
    private final ItemStack unreadable;

    public GuiItems(Plugin plugin, ConfigurationSection section) {
        this.section = section;
        this.logger = plugin.getLogger();
        this.filler = build("filler", "GRAY_STAINED_GLASS_PANE");
        this.unreadable = build("unreadable", "BARRIER");
    }

    public ItemStack filler() {
        return filler.clone();
    }

    public ItemStack unreadable() {
        return unreadable.clone();
    }

    public ItemStack previousPage(int targetPage) {
        return build("previous-page", "ARROW", "page", String.valueOf(targetPage));
    }

    public ItemStack nextPage(int targetPage) {
        return build("next-page", "ARROW", "page", String.valueOf(targetPage));
    }

    public ItemStack pageInfo(int page, int pages) {
        return build("page-info", "BOOK", "page", String.valueOf(page), "pages", String.valueOf(pages));
    }

    /**
     * プラグインが生成した操作用アイテムか
     */
    public boolean isControlItem(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.hasDisplayName() && meta.getDisplayName().startsWith(CONTROL_MARKER);
    }

    private ItemStack build(String key, String fallbackMaterial, String... replacements) {
        ConfigurationSection s = section != null ? section.getConfigurationSection(key) : null;
        String configured = s != null ? s.getString("material") : null;

        ItemStack item = createMaterialStack(configured != null ? configured : fallbackMaterial);
        if (item == null) {
            logger.warning("gui." + key + ".material が不正です: " + configured);
            item = createMaterialStack(fallbackMaterial);
            if (item == null) {
                item = new ItemStack(Material.STONE);
            }
        }

        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            String rawName = s != null ? s.getString("name") : " ";
            String displayName = rawName != null ? Messages.color(Messages.replace(rawName, replacements)) : " ";
            meta.setDisplayName(CONTROL_MARKER + displayName);

            if (s != null) {
                List<String> lore = new ArrayList<>();
                for (String line : s.getStringList("lore")) {
                    lore.add(Messages.color(Messages.replace(line, replacements)));
                }
                if (!lore.isEmpty()) {
                    meta.setLore(lore);
                }
            }
            meta.addItemFlags(ItemFlag.values());
            item.setItemMeta(meta);
        }
        return item;
    }

    /**
     * マテリアル名から ItemStack を作成する。1.12.2 向けに色付き板ガラスのフォールバックに対応する。
     */
    @SuppressWarnings("deprecation")
    private static ItemStack createMaterialStack(String name) {
        if (name == null) return null;
        String upper = name.trim().toUpperCase(Locale.ROOT);

        Material direct = Material.matchMaterial(upper);
        if (direct != null && direct != Material.AIR) {
            return new ItemStack(direct, 1);
        }

        // 1.12.2 フォールバック: <COLOR>_STAINED_GLASS_PANE → STAINED_GLASS_PANE (durability)
        if (upper.endsWith("_STAINED_GLASS_PANE")) {
            Material legacyPane = Material.getMaterial("STAINED_GLASS_PANE");
            if (legacyPane != null) {
                String color = upper.substring(0, upper.length() - "_STAINED_GLASS_PANE".length());
                return new ItemStack(legacyPane, 1, dyeData(color));
            }
        }
        if ("GLASS_PANE".equals(upper)) {
            Material legacyThin = Material.getMaterial("THIN_GLASS");
            if (legacyThin != null) {
                return new ItemStack(legacyThin, 1);
            }
        }
        return null;
    }

    private static short dyeData(String color) {
        switch (color) {
            case "WHITE": return 0;
            case "ORANGE": return 1;
            case "MAGENTA": return 2;
            case "LIGHT_BLUE": return 3;
            case "YELLOW": return 4;
            case "LIME": return 5;
            case "PINK": return 6;
            case "GRAY": return 7;
            case "LIGHT_GRAY":
            case "SILVER": return 8;
            case "CYAN": return 9;
            case "PURPLE": return 10;
            case "BLUE": return 11;
            case "BROWN": return 12;
            case "GREEN": return 13;
            case "RED": return 14;
            case "BLACK": return 15;
            default: return 7;
        }
    }
}
