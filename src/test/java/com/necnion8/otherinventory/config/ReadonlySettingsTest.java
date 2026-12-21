package com.necnion8.otherinventory.config;

import org.bukkit.ChatColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ReadonlySettingsTest {

    private static final Logger LOGGER = Logger.getLogger("ReadonlySettingsTest");

    @Test
    void loadsDefaultReadonlyTitlesWhenNotConfigured() {
        YamlConfiguration config = new YamlConfiguration();
        PluginSettings settings = PluginSettings.load(config, LOGGER);

        assertEquals("&8%player% のOIインベントリ (閲覧専用)", settings.titleReadonly());
        assertEquals("&8%player% のOIインベントリ (%page%/%pages%・閲覧専用)", settings.titleReadonlyPaged());
    }

    @Test
    void loadsCustomReadonlyTitles() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("inventory.title", "&8%player% の倉庫");
        config.set("inventory.title-paged", "&8%player% の倉庫 (%page%/%pages%)");
        config.set("inventory.title-readonly", "&7[確認用] %player%");
        config.set("inventory.title-readonly-paged", "&7[確認用] %player% %page%/%pages%");

        PluginSettings settings = PluginSettings.load(config, LOGGER);

        assertEquals("&7[確認用] %player%", settings.titleReadonly());
        assertEquals("&7[確認用] %player% %page%/%pages%", settings.titleReadonlyPaged());
    }

    @Test
    void fallsBackToNormalTitleWhenReadonlyTitleIsEmpty() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("inventory.title", "&8%player% の倉庫");
        config.set("inventory.title-paged", "&8%player% の倉庫 (%page%/%pages%)");
        config.set("inventory.title-readonly", "");
        config.set("inventory.title-readonly-paged", "");

        PluginSettings settings = PluginSettings.load(config, LOGGER);

        assertEquals("&8%player% の倉庫", settings.titleReadonly());
        assertEquals("&8%player% の倉庫 (%page%/%pages%)", settings.titleReadonlyPaged());
    }

    @Test
    void readonlyMessagesUseDefaultsCustomAndBlank() {
        Messages defaults = new Messages(null);
        assertFalse(defaults.get("opening-readonly", "player", "Steve").isEmpty());
        assertFalse(defaults.get("readonly", "player", "Steve").isEmpty());

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("messages.opening-readonly", "&b%player% の閲覧用を開きました");
        yaml.set("messages.readonly", "");
        Messages custom = new Messages(yaml.getConfigurationSection("messages"));

        assertEquals(ChatColor.AQUA + "Steve の閲覧用を開きました",
                custom.get("opening-readonly", "player", "Steve"));
        assertEquals("", custom.get("readonly", "player", "Steve"));
    }
}

