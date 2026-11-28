// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.Optional;
import java.util.Set;

import javax.annotation.Nullable;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.AbstractFish;
import net.minecraft.world.entity.animal.WaterAnimal;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.common.ItemAbilities;

/**
 * World-side classification for fishing rods, raw fish food guards, fishing catches/loot, and live fish entity
 * resolution for rookie Angling fumbles (supports vanilla and modded fish such as Naturalist catfish/bass without
 * compile-time mod dependencies).
 */
public final class FishingItems {

    /** Vanilla fishing junk and treasure items stowed by fishers (never includes cooked/prepared personal meals). */
    private static final Set<Item> FISHING_LOOT_NON_FISH = Set.of(
            Items.LILY_PAD,
            Items.BOWL,
            Items.LEATHER,
            Items.LEATHER_BOOTS,
            Items.ROTTEN_FLESH,
            Items.STICK,
            Items.STRING,
            Items.POTION,
            Items.BONE,
            Items.INK_SAC,
            Items.TRIPWIRE_HOOK,
            Items.BAMBOO,
            Items.BOW,
            Items.ENCHANTED_BOOK,
            Items.NAME_TAG,
            Items.NAUTILUS_SHELL,
            Items.SADDLE
    );

    /** True if {@code stack} is a fishing rod usable for casting. */
    public static boolean isFishingRod(ItemStack stack) {
        return !stack.isEmpty()
                && (stack.getItem() instanceof FishingRodItem || stack.canPerformAction(ItemAbilities.FISHING_ROD_CAST));
    }

    /** True if {@code stack} is a poisonous/unsafe fish that civilians must never eat (e.g. pufferfish). */
    public static boolean isUnsafeFishFood(ItemStack stack) {
        return !stack.isEmpty() && stack.is(Items.PUFFERFISH);
    }

    /**
     * True if {@code stack} is raw edible fish (vanilla cod, salmon, tropical fish, or modded raw fish such as
     * Naturalist catfish/bass). Treated as emergency-only food (same policy as raw farm produce) so fishers store
     * their catch instead of eating it casually at mealtime.
     */
    public static boolean isRawFishFood(ItemStack stack) {
        if (stack.isEmpty() || isUnsafeFishFood(stack)) {
            return false;
        }
        Item item = stack.getItem();
        if (item == Items.COD || item == Items.SALMON || item == Items.TROPICAL_FISH) {
            return true;
        }
        if (item == Items.COOKED_COD || item == Items.COOKED_SALMON) {
            return false;
        }
        if (stack.is(ItemTags.FISHES) && stack.getFoodProperties(null) != null) {
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
            if (key != null) {
                String path = key.getPath();
                return !path.contains("cooked") && !path.contains("fried")
                        && !path.contains("baked") && !path.contains("grilled")
                        && !path.contains("smoked") && !path.contains("dried");
            }
        }
        return false;
    }

    /** True if {@code stack} is any raw fish item (including pufferfish) caught while fishing. */
    public static boolean isRawFish(ItemStack stack) {
        return isRawFishFood(stack) || isUnsafeFishFood(stack);
    }

    /** True if {@code stack} is a fishing catch (raw fish, fishing junk, or fishing treasure; excludes rods and cooked meals). */
    public static boolean isFishingCatch(ItemStack stack) {
        if (stack.isEmpty() || isFishingRod(stack)) {
            return false;
        }
        if (isRawFish(stack)) {
            return true;
        }
        return FISHING_LOOT_NON_FISH.contains(stack.getItem());
    }

    /** True if {@code stack} is a fisher work item to stow into shed storage (catches, plus rods when stowing gear). */
    public static boolean isFisherWorkItem(ItemStack stack, boolean includeRod) {
        if (stack.isEmpty()) {
            return false;
        }
        if (isFishingRod(stack)) {
            return includeRod;
        }
        return isFishingCatch(stack);
    }

    /** True if {@code stack} corresponds to a spawnable live fish entity (for rookie flopping-fish fumbles). */
    public static boolean canSpawnFishEntity(ItemStack stack) {
        return resolveFishEntityType(stack) != null;
    }

    /**
     * Spawns (unadded to level) the live fish {@link Mob} matching {@code stack} (e.g. Cod, Salmon, Tropical Fish,
     * Pufferfish, or modded fish like Naturalist Catfish/Bass), or {@code null} if {@code stack} is not a live fish.
     */
    @Nullable
    public static Mob createFishEntityForItem(ServerLevel level, ItemStack stack) {
        EntityType<?> type = resolveFishEntityType(stack);
        if (type == null) {
            return null;
        }
        Entity entity = type.create(level);
        if (entity instanceof Mob mob && (mob instanceof AbstractFish || mob instanceof WaterAnimal)) {
            return mob;
        }
        return null;
    }

    @Nullable
    private static EntityType<?> resolveFishEntityType(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        Item item = stack.getItem();
        if (item == Items.COD) {
            return EntityType.COD;
        }
        if (item == Items.SALMON) {
            return EntityType.SALMON;
        }
        if (item == Items.TROPICAL_FISH) {
            return EntityType.TROPICAL_FISH;
        }
        if (item == Items.PUFFERFISH) {
            return EntityType.PUFFERFISH;
        }
        if (!isRawFish(stack)) {
            return null;
        }
        ResourceLocation itemKey = BuiltInRegistries.ITEM.getKey(item);
        if (itemKey == null) {
            return null;
        }
        Optional<EntityType<?>> direct = BuiltInRegistries.ENTITY_TYPE.getOptional(itemKey);
        if (direct.isPresent()) {
            return direct.get();
        }
        // Fallback for items named raw_<fish> -> <fish> entity type.
        if (itemKey.getPath().startsWith("raw_")) {
            ResourceLocation stripped = ResourceLocation.fromNamespaceAndPath(
                    itemKey.getNamespace(), itemKey.getPath().substring(4));
            return BuiltInRegistries.ENTITY_TYPE.getOptional(stripped).orElse(null);
        }
        return null;
    }

    private FishingItems() {
    }
}
