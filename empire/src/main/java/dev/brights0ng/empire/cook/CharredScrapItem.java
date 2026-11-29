// Written by Gemini.
package dev.brights0ng.empire.cook;

import javax.annotation.Nullable;

import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;

/**
 * Burnt food byproduct from rookie Chef cooking fumbles (Bright, 2026-11-28).
 *
 * <p>Only two uses:
 * <ul>
 *   <li>Eaten for {@value #NUTRITION} nutrition points (1 drumstick) plus {@value #HUNGER_EFFECT_TICKS} ticks (15s) of
 *       Hunger.</li>
 *   <li>Burned as furnace/smoker fuel for {@value #BURN_TIME_TICKS} ticks (1 item's worth of cook time).</li>
 * </ul>
 */
public final class CharredScrapItem extends Item {

    /** 2 nutrition points = 1 full drumstick. */
    public static final int NUTRITION = 2;
    /** Low saturation modifier for charred scrap. */
    public static final float SATURATION_MODIFIER = 0.1F;
    /** 15 seconds (300 ticks) of Hunger I on consumption. */
    public static final int HUNGER_EFFECT_TICKS = 300;
    /** 1 item's worth of furnace/smoker cook time (200 ticks in vanilla furnace, 100 ticks at 2x speed in smoker). */
    public static final int BURN_TIME_TICKS = 200;

    public static final FoodProperties FOOD = new FoodProperties.Builder()
            .nutrition(NUTRITION)
            .saturationModifier(SATURATION_MODIFIER)
            .effect(() -> new MobEffectInstance(MobEffects.HUNGER, HUNGER_EFFECT_TICKS, 0), 1.0F)
            .build();

    public CharredScrapItem(Properties properties) {
        super(properties.food(FOOD));
    }

    @Override
    public int getBurnTime(ItemStack itemStack, @Nullable RecipeType<?> recipeType) {
        return BURN_TIME_TICKS;
    }
}
