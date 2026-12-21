package com.necnion8.otherinventory.inventory;

import com.necnion8.otherinventory.inventory.NbtCodec.NbtCompound;
import com.necnion8.otherinventory.inventory.NbtCodec.NbtList;
import com.necnion8.otherinventory.inventory.NbtCodec.NbtScalar;
import com.necnion8.otherinventory.inventory.NbtCodec.NbtString;
import com.necnion8.otherinventory.inventory.NbtCodec.NbtTag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class NbtCodecTest {

    @Test
    void roundTripAllTagTypes() throws Exception {
        NbtCompound root = new NbtCompound();
        root.put("b", new NbtScalar(NbtCodec.TAG_BYTE, (byte) 7));
        root.put("s", new NbtScalar(NbtCodec.TAG_SHORT, (short) 300));
        root.put("i", new NbtScalar(NbtCodec.TAG_INT, 123456));
        root.put("l", new NbtScalar(NbtCodec.TAG_LONG, 9876543210L));
        root.put("f", new NbtScalar(NbtCodec.TAG_FLOAT, 1.5f));
        root.put("d", new NbtScalar(NbtCodec.TAG_DOUBLE, 2.75d));
        root.put("ba", new NbtScalar(NbtCodec.TAG_BYTE_ARRAY, new byte[]{1, 2, 3}));
        root.put("str", new NbtString("テスト文字列"));
        root.put("ia", new NbtScalar(NbtCodec.TAG_INT_ARRAY, new int[]{10, 20, 30}));
        root.put("la", new NbtScalar(NbtCodec.TAG_LONG_ARRAY, new long[]{100L, 200L}));
        root.put("list", new NbtList(NbtCodec.TAG_STRING, Arrays.<NbtTag>asList(new NbtString("a"), new NbtString("b"))));

        byte[] compressed = NbtCodec.writeCompressed(root);
        NbtCompound decoded = NbtCodec.readCompressed(compressed);

        assertEquals("テスト文字列", decoded.getString("str"));
        assertEquals(123456, ((NbtScalar) decoded.get("i")).value());
        assertArrayEquals(new int[]{10, 20, 30}, (int[]) ((NbtScalar) decoded.get("ia")).value());
        assertArrayEquals(new long[]{100L, 200L}, (long[]) ((NbtScalar) decoded.get("la")).value());
        assertEquals(2, decoded.getList("list").elements().size());
    }

    @Test
    void customNbtBridgeFromModernComponentsToLegacyTag() throws Exception {
        // 1.20.5+ 形式のアイテム NBT を作成
        NbtCompound modernItem = new NbtCompound();
        modernItem.put("id", new NbtString("minecraft:diamond_sword"));
        modernItem.put("count", new NbtScalar(NbtCodec.TAG_INT, 1));
        NbtCompound components = modernItem.getOrCreateCompound("components");
        components.put("minecraft:custom_name", new NbtString("{\"text\":\"Sword\"}"));
        NbtCompound customData = components.getOrCreateCompound("minecraft:custom_data");
        customData.put("CustomPluginKey", new NbtString("custom_value"));
        NbtCompound pdc = customData.getOrCreateCompound("PublicBukkitValues");
        pdc.put("myplugin:level", new NbtScalar(NbtCodec.TAG_INT, 5));

        String extracted = NbtCodec.extractCustomNbt(NbtCodec.writeCompressed(modernItem));
        assertNotNull(extracted);

        // 1.12.2 形式のアイテム NBT に注入 (targetDataVersion = 1343)
        NbtCompound legacyItem = new NbtCompound();
        legacyItem.put("id", new NbtString("minecraft:diamond_sword"));
        legacyItem.put("Count", new NbtScalar(NbtCodec.TAG_BYTE, (byte) 1));
        byte[] mergedBytes = NbtCodec.injectCustomNbt(NbtCodec.writeCompressed(legacyItem), extracted, 1343);

        NbtCompound merged = NbtCodec.readCompressed(mergedBytes);
        NbtCompound tag = merged.getCompound("tag");
        assertNotNull(tag);
        assertEquals("custom_value", tag.getString("CustomPluginKey"));
        assertNotNull(tag.getCompound("PublicBukkitValues"));
        assertEquals(5, ((NbtScalar) tag.getCompound("PublicBukkitValues").get("myplugin:level")).value());
    }

    @Test
    void customNbtBridgeFromLegacyTagToModernComponents() throws Exception {
        // 1.12.2〜1.20.4 形式のアイテム NBT を作成 (バニラ標準タグ + カスタムタグ)
        NbtCompound legacyItem = new NbtCompound();
        legacyItem.put("id", new NbtString("minecraft:diamond_sword"));
        NbtCompound tag = legacyItem.getOrCreateCompound("tag");
        tag.getOrCreateCompound("display").put("Name", new NbtString("Sword"));
        tag.put("Damage", new NbtScalar(NbtCodec.TAG_INT, 10));
        tag.put("MyCustomTag", new NbtString("preserved"));

        String extracted = NbtCodec.extractCustomNbt(NbtCodec.writeCompressed(legacyItem));
        assertNotNull(extracted);

        // 1.21 形式のアイテム NBT に注入 (targetDataVersion = 3953)
        NbtCompound modernItem = new NbtCompound();
        modernItem.put("id", new NbtString("minecraft:diamond_sword"));
        byte[] mergedBytes = NbtCodec.injectCustomNbt(NbtCodec.writeCompressed(modernItem), extracted, 3953);

        NbtCompound merged = NbtCodec.readCompressed(mergedBytes);
        NbtCompound customData = merged.getCompound("components").getCompound("minecraft:custom_data");
        assertNotNull(customData);
        assertEquals("preserved", customData.getString("MyCustomTag"));
        // display や Damage 等のバニラ標準タグは混入しない
        assertNull(customData.get("display"));
        assertNull(customData.get("Damage"));
    }

    @Test
    void normalizeBeforeUpgradeFillsMissingShulkerBlockEntityId() throws Exception {
        NbtCompound shulker = new NbtCompound();
        shulker.put("id", new NbtString("minecraft:purple_shulker_box"));
        NbtCompound blockEntityTag = shulker.getOrCreateCompound("tag").getOrCreateCompound("BlockEntityTag");
        NbtCompound innerItem = new NbtCompound();
        innerItem.put("id", new NbtString("minecraft:chest"));
        innerItem.getOrCreateCompound("tag").getOrCreateCompound("BlockEntityTag");
        blockEntityTag.put("Items", new NbtList(NbtCodec.TAG_COMPOUND, Collections.<NbtTag>singletonList(innerItem)));

        byte[] normalized = NbtCodec.normalizeBeforeUpgrade(NbtCodec.writeCompressed(shulker));
        NbtCompound result = NbtCodec.readCompressed(normalized);
        NbtCompound resultBe = result.getCompound("tag").getCompound("BlockEntityTag");
        assertEquals("minecraft:shulker_box", resultBe.getString("id"));

        NbtCompound nestedResult = (NbtCompound) resultBe.getList("Items").elements().get(0);
        assertEquals("minecraft:chest", nestedResult.getCompound("tag").getCompound("BlockEntityTag").getString("id"));
    }

    @Test
    void attributeModifiersTranslateAcross1_12And1_16And1_21_2() throws Exception {
        // 1.21.2+ (DataVersion = 4080) の components."minecraft:attribute_modifiers" を作成
        NbtCompound modernItem = new NbtCompound();
        modernItem.put("id", new NbtString("minecraft:diamond_sword"));
        NbtCompound mod = new NbtCompound();
        mod.put("type", new NbtString("minecraft:attack_damage"));
        mod.put("id", new NbtString("minecraft:base_attack_damage"));
        mod.put("amount", new NbtScalar(NbtCodec.TAG_DOUBLE, 12.5));
        mod.put("operation", new NbtString("add_value"));
        mod.put("slot", new NbtString("mainhand"));
        modernItem.getOrCreateCompound("components")
                .getOrCreateCompound("minecraft:attribute_modifiers")
                .put("modifiers", new NbtList(NbtCodec.TAG_COMPOUND, Collections.<NbtTag>singletonList(mod)));

        java.util.List<NbtCodec.AttributeEntry> extracted = NbtCodec.extractAttributes(NbtCodec.writeCompressed(modernItem));
        assertEquals(1, extracted.size());
        assertEquals("attack_damage", extracted.get(0).attribute());
        assertEquals(12.5, extracted.get(0).amount(), 1e-6);
        assertEquals(0, extracted.get(0).operation());
        assertEquals("mainhand", extracted.get(0).slot());

        // 1.12.2 (DataVersion = 1343) へ注入
        NbtCompound item112 = new NbtCompound();
        item112.put("id", new NbtString("minecraft:diamond_sword"));
        byte[] bytes112 = NbtCodec.injectAttributes(NbtCodec.writeCompressed(item112), extracted, 1343);
        NbtCompound decoded112 = NbtCodec.readCompressed(bytes112);
        NbtCompound mod112 = (NbtCompound) decoded112.getCompound("tag").getList("AttributeModifiers").elements().get(0);
        assertEquals("generic.attackDamage", mod112.getString("AttributeName"));
        assertEquals(12.5, mod112.getDouble("Amount", 0), 1e-6);
        assertEquals(0, mod112.getInt("Operation", -1));
        assertEquals("mainhand", mod112.getString("Slot"));
        assertNotNull(mod112.get("UUIDMost"));
        assertNotNull(mod112.get("UUIDLeast"));

        // 1.16.5 (DataVersion = 2586) へ注入
        NbtCompound item116 = new NbtCompound();
        item116.put("id", new NbtString("minecraft:diamond_sword"));
        byte[] bytes116 = NbtCodec.injectAttributes(NbtCodec.writeCompressed(item116), extracted, 2586);
        NbtCompound decoded116 = NbtCodec.readCompressed(bytes116);
        NbtCompound mod116 = (NbtCompound) decoded116.getCompound("tag").getList("AttributeModifiers").elements().get(0);
        assertEquals("minecraft:generic.attack_damage", mod116.getString("AttributeName"));
        assertTrue(((NbtScalar) mod116.get("UUID")).value() instanceof int[]);

        // 1.21.0 (DataVersion = 3953) へ注入 (直接リスト形式 + generic. プレフィックスあり + id)
        NbtCompound item121 = new NbtCompound();
        item121.put("id", new NbtString("minecraft:diamond_sword"));
        byte[] bytes121 = NbtCodec.injectAttributes(NbtCodec.writeCompressed(item121), extracted, 3953);
        NbtCompound decoded121 = NbtCodec.readCompressed(bytes121);
        NbtCompound mod121 = (NbtCompound) decoded121.getCompound("components")
                .getList("minecraft:attribute_modifiers").elements().get(0);
        assertEquals("minecraft:generic.attack_damage", mod121.getString("type"));
        assertEquals("minecraft:base_attack_damage", mod121.getString("id"));
        assertEquals("add_value", mod121.getString("operation"));
    }

    @Test
    void normalizeBeforeUpgradeExtractsAndStripsLegacyAttributeModifiers() throws Exception {
        // 1.12 で UUIDMost/UUIDLeast が欠落し Amount が int で書かれた不完全な AttributeModifiers
        NbtCompound legacySword = new NbtCompound();
        legacySword.put("id", new NbtString("minecraft:diamond_sword"));
        legacySword.put("DataVersion", new NbtScalar(NbtCodec.TAG_INT, 1343));
        NbtCompound rawMod = new NbtCompound();
        rawMod.put("AttributeName", new NbtString("minecraft:attack_damage"));
        rawMod.put("Amount", new NbtScalar(NbtCodec.TAG_INT, 20));
        rawMod.put("Operation", new NbtScalar(NbtCodec.TAG_BYTE, (byte) 0));
        legacySword.getOrCreateCompound("tag")
                .put("AttributeModifiers", new NbtList(NbtCodec.TAG_COMPOUND, Collections.<NbtTag>singletonList(rawMod)));

        byte[] rawBytes = NbtCodec.writeCompressed(legacySword);
        java.util.List<NbtCodec.AttributeEntry> extracted = NbtCodec.extractAttributes(rawBytes);
        assertEquals(1, extracted.size());
        assertEquals("attack_damage", extracted.get(0).attribute());
        assertEquals(20.0, extracted.get(0).amount(), 1e-6);
        assertNotNull(extracted.get(0).uuid());

        // DataFixer に渡す前のバイト列からは AttributeModifiers が除去され、DataFixer 側でのパース例外を防止する
        byte[] normalized = NbtCodec.normalizeBeforeUpgrade(rawBytes, 1343);
        NbtCompound result = NbtCodec.readCompressed(normalized);
        assertNull(result.getCompound("tag").get("AttributeModifiers"));
    }

    @Test
    void serverIdInjectionAndOriginTrackingAcrossLegacyAndModern() throws Exception {
        // 1.12.2 シュルカーボックス (内部にダイヤモンドを含む)
        NbtCompound shulker = new NbtCompound();
        shulker.put("id", new NbtString("minecraft:purple_shulker_box"));
        NbtCompound innerDiamond = new NbtCompound();
        innerDiamond.put("id", new NbtString("minecraft:diamond"));
        innerDiamond.put("Count", new NbtScalar(NbtCodec.TAG_BYTE, (byte) 64));
        shulker.getOrCreateCompound("tag")
                .getOrCreateCompound("BlockEntityTag")
                .put("Items", new NbtList(NbtCodec.TAG_COMPOUND, Collections.<NbtTag>singletonList(innerDiamond)));

        byte[] raw = NbtCodec.writeCompressed(shulker);
        assertNull(NbtCodec.extractServerId(raw));

        // 初回サーバー "lobby-1" で投入
        byte[] tagged1 = NbtCodec.injectServerId(raw, "lobby-1", true, 1343);
        assertEquals("lobby-1", NbtCodec.extractServerId(tagged1));
        assertEquals("lobby-1", NbtCodec.extractOriginServerId(tagged1));

        // 同じサーバー "lobby-1" で再度呼んでも不要な変更が発生しない
        byte[] sameTag = NbtCodec.injectServerId(tagged1, "lobby-1", true, 1343);
        assertSame(tagged1, sameTag);

        // 別サーバー "survival-2" で overwrite=false の場合は "lobby-1" が維持される
        byte[] kept = NbtCodec.injectServerId(tagged1, "survival-2", false, 1343);
        assertEquals("lobby-1", NbtCodec.extractServerId(kept));

        // 別サーバー "survival-2" で再投入 (overwrite=true) すると server="survival-2", origin="lobby-1"
        byte[] retagged = NbtCodec.injectServerId(tagged1, "survival-2", true, 1343);
        assertEquals("survival-2", NbtCodec.extractServerId(retagged));
        assertEquals("lobby-1", NbtCodec.extractOriginServerId(retagged));

        // シュルカーボックス内部のダイヤモンドにもサーバー ID が再帰付与されていることを確認
        NbtCompound decodedShulker = NbtCodec.readCompressed(retagged);
        NbtCompound decodedInner = (NbtCompound) decodedShulker.getCompound("tag")
                .getCompound("BlockEntityTag")
                .getList("Items").elements().get(0);
        byte[] innerBytes = NbtCodec.writeCompressed(decodedInner);
        assertEquals("survival-2", NbtCodec.extractServerId(innerBytes));
        assertEquals("lobby-1", NbtCodec.extractOriginServerId(innerBytes));

        // extractAllItemIds で親と子の両方のマテリアル ID が取得できることを確認
        java.util.List<String> allIds = NbtCodec.extractAllItemIds(retagged);
        assertTrue(allIds.contains("minecraft:purple_shulker_box"));
        assertTrue(allIds.contains("minecraft:diamond"));

        // 1.21+ (components."minecraft:custom_data") へのブリッジ後も維持されることを確認
        String customNbt = NbtCodec.extractCustomNbt(retagged);
        NbtCompound modernItem = new NbtCompound();
        modernItem.put("id", new NbtString("minecraft:purple_shulker_box"));
        byte[] modernBytes = NbtCodec.injectCustomNbt(NbtCodec.writeCompressed(modernItem), customNbt, 3953);
        assertEquals("survival-2", NbtCodec.extractServerId(modernBytes));
        assertEquals("lobby-1", NbtCodec.extractOriginServerId(modernBytes));
    }

    @Test
    void disabledItemsWildcardAndNormalizationMatching() {
        org.bukkit.configuration.file.YamlConfiguration config = new org.bukkit.configuration.file.YamlConfiguration();
        config.set("inventory.disabled-items", Arrays.asList(
                "bedrock",
                "minecraft:barrier",
                "*_SHULKER_BOX",
                "GOLDEN_APPLE:1"
        ));
        com.necnion8.otherinventory.config.PluginSettings settings =
                com.necnion8.otherinventory.config.PluginSettings.load(config, java.util.logging.Logger.getAnonymousLogger());

        assertTrue(settings.isDisabledMaterialName("BEDROCK"));
        assertTrue(settings.isDisabledMaterialName("minecraft:bedrock"));
        assertTrue(settings.isDisabledMaterialName("BARRIER"));
        assertTrue(settings.isDisabledMaterialName("PURPLE_SHULKER_BOX"));
        assertTrue(settings.isDisabledMaterialName("minecraft:white_shulker_box"));
        assertTrue(settings.isDisabledMaterialName("GOLDEN_APPLE:1"));
        assertFalse(settings.isDisabledMaterialName("GOLDEN_APPLE"));
        assertFalse(settings.isDisabledMaterialName("GOLDEN_APPLE:0"));
        assertFalse(settings.isDisabledMaterialName("DIAMOND_SWORD"));
    }
}
