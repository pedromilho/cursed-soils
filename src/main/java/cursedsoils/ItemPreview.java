package cursedsoils;

import com.hypixel.hytale.server.core.asset.type.item.config.ItemQuality;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.ui.ItemGridSlot;
import com.hypixel.hytale.server.core.ui.Value;
import java.util.Set;

final class ItemPreview {
    private static final String STYLES = "CursedSoils/Library/ItemGridStyles.ui";
    private static final Set<String> BACKGROUNDS = Set.of(
            "SlotCommon", "SlotDeveloper", "SlotEpic", "SlotJunk",
            "SlotLegendary", "SlotRare", "SlotTool", "SlotUncommon");

    private ItemPreview() {}

    static void set(ItemGridSlot slot, ItemStack item, int quantity) {
        // CustomUI rejects QualityOverride even when the stack has no metadata.
        slot.setItemStack(new ItemStack(item.getItemId(), quantity, item.getDurability(), item.getMaxDurability(), null));
        var definition = item.getItem();
        int qualityIndex = item.getQualityIndex();
        if (qualityIndex == definition.getQualityIndex()) {
            return;
        }

        var quality = ItemQuality.getAssetMap().getAsset(qualityIndex);
        if (quality == null) {
            return;
        }
        String texture = definition.hasBlockType() ? quality.getBlockSlotTexture() : quality.getSlotTexture();
        if (texture == null || !texture.startsWith("UI/ItemQualities/Slots/") || !texture.endsWith(".png")) {
            return;
        }
        String background = texture.substring(texture.lastIndexOf('/') + 1, texture.length() - 4);
        if (BACKGROUNDS.contains(background)) {
            slot.setBackground(Value.ref(STYLES, background));
            slot.setSkipItemQualityBackground(true);
        }
    }
}
