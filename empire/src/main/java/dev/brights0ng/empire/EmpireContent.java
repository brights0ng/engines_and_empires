// Written by Gemini; loot condition type, creative tab, bonfire solidity and the civilian entity added by Claude; Administrative Ledger, civilian inventory menu, and Charred Scrap added by Gemini.
package dev.brights0ng.empire;

import dev.brights0ng.empire.bonfire.BonfireBlock;
import dev.brights0ng.empire.bonfire.BonfireBlockEntity;
import dev.brights0ng.empire.bonfire.BonfireItem;
import dev.brights0ng.empire.bonfire.BonfirePartBlock;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianFishingHook;
import dev.brights0ng.empire.civilian.CivilianInventoryMenu;
import dev.brights0ng.empire.cook.CharredScrapItem;
import dev.brights0ng.empire.ledger.AdministrativeLedgerItem;
import dev.brights0ng.empire.loot.CorrectToolForDrops;
import dev.brights0ng.empire.talc.BlessedTalcItem;
import dev.brights0ng.empire.talc.TarnishedTalcItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.loot.predicates.LootItemConditionType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.function.Supplier;

public final class EmpireContent {

    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(Empire.MODID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Empire.MODID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITY_TYPES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, Empire.MODID);
    public static final DeferredRegister<LootItemConditionType> LOOT_CONDITION_TYPES =
            DeferredRegister.create(Registries.LOOT_CONDITION_TYPE, Empire.MODID);
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, Empire.MODID);
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, Empire.MODID);
    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, Empire.MODID);

    /** {@code empire:correct_tool_for_drops} (levitite's loot tables). */
    public static final DeferredHolder<LootItemConditionType, LootItemConditionType> CORRECT_TOOL_FOR_DROPS =
            LOOT_CONDITION_TYPES.register("correct_tool_for_drops", () -> new LootItemConditionType(CorrectToolForDrops.CODEC));

    public static final DeferredBlock<BonfireBlock> BONFIRE = BLOCKS.register("bonfire",
            () -> new BonfireBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.WOOD)
                    .strength(50.0F, 1200.0F)
                    .sound(SoundType.WOOD)
                    .noOcclusion()
                    // Solid whatever its shape, so water and lava cannot wash it away.
                    .forceSolidOn()
                    .isViewBlocking((state, level, pos) -> false)
                    .isSuffocating((state, level, pos) -> false)
                    .isRedstoneConductor((state, level, pos) -> false)
                    .requiresCorrectToolForDrops()
                    .lightLevel(state -> state.getValue(BonfireBlock.ROARING) ? BonfireBlock.LIGHT_ROARING
                            : (state.getValue(BonfireBlock.LIT) ? BonfireBlock.LIGHT_LIT : BonfireBlock.LIGHT_UNLIT))));

    public static final DeferredBlock<BonfirePartBlock> BONFIRE_PART = BLOCKS.register("bonfire_part",
            () -> new BonfirePartBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.WOOD)
                    .strength(50.0F, 1200.0F)
                    .sound(SoundType.WOOD)
                    .noOcclusion()
                    // The flame-only parts have no shape; forced solid, fluids still cannot flow in and break the bonfire.
                    .forceSolidOn()
                    .isViewBlocking((state, level, pos) -> false)
                    .isSuffocating((state, level, pos) -> false)
                    .isRedstoneConductor((state, level, pos) -> false)
                    .noLootTable()
                    .requiresCorrectToolForDrops()));

    public static final DeferredBlock<Block> TALC_ORE = BLOCKS.register("talc_ore",
            () -> new Block(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.STONE)
                    .strength(3.0F, 3.0F)
                    .sound(SoundType.STONE)
                    .requiresCorrectToolForDrops()));

    public static final DeferredBlock<Block> DEEPSLATE_TALC_ORE = BLOCKS.register("deepslate_talc_ore",
            () -> new Block(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.DEEPSLATE)
                    .strength(4.5F, 3.0F)
                    .sound(SoundType.DEEPSLATE)
                    .requiresCorrectToolForDrops()));

    public static final DeferredHolder<Item, BonfireItem> BONFIRE_ITEM = ITEMS.register("bonfire",
            () -> new BonfireItem(BONFIRE.get(), new Item.Properties()));

    public static final DeferredItem<BlockItem> TALC_ORE_ITEM = ITEMS.register("talc_ore",
            () -> new BlockItem(TALC_ORE.get(), new Item.Properties()));

    public static final DeferredItem<BlockItem> DEEPSLATE_TALC_ORE_ITEM = ITEMS.register("deepslate_talc_ore",
            () -> new BlockItem(DEEPSLATE_TALC_ORE.get(), new Item.Properties()));

    public static final DeferredItem<Item> RAW_TALC = ITEMS.register("raw_talc",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<BlessedTalcItem> BLESSED_TALC = ITEMS.register("blessed_talc",
            () -> new BlessedTalcItem(new Item.Properties()));

    public static final DeferredItem<TarnishedTalcItem> TARNISHED_TALC = ITEMS.register("tarnished_talc",
            () -> new TarnishedTalcItem(new Item.Properties()));

    public static final DeferredItem<AdministrativeLedgerItem> ADMINISTRATIVE_LEDGER = ITEMS.register(
            "administrative_ledger",
            () -> new AdministrativeLedgerItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<CharredScrapItem> CHARRED_SCRAP = ITEMS.register(
            "charred_scrap",
            () -> new CharredScrapItem(new Item.Properties()));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<BonfireBlockEntity>> BONFIRE_BE =
            BLOCK_ENTITY_TYPES.register("bonfire",
                    () -> BlockEntityType.Builder.of(BonfireBlockEntity::new, BONFIRE.get()).build(null));

    /** {@code empire:civilian}. No spawn egg and no creative-tab entry. */
    public static final DeferredHolder<EntityType<?>, EntityType<CivilianEntity>> CIVILIAN =
            ENTITY_TYPES.register("civilian", () -> EntityType.Builder.of(CivilianEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.8F)
                    .eyeHeight(1.62F)
                    .clientTrackingRange(10)
                    .build("civilian"));

    /** {@code empire:civilian_fishing_bobber}. Mirrors vanilla {@code EntityType.FISHING_BOBBER} for civilians. */
    public static final DeferredHolder<EntityType<?>, EntityType<CivilianFishingHook>> CIVILIAN_FISHING_BOBBER =
            ENTITY_TYPES.register("civilian_fishing_bobber", () -> EntityType.Builder.<CivilianFishingHook>of(
                            CivilianFishingHook::new, MobCategory.MISC)
                    .noSave()
                    .noSummon()
                    .sized(0.25F, 0.25F)
                    .clientTrackingRange(4)
                    .updateInterval(5)
                    .build("civilian_fishing_bobber"));

    /** Debug chest-style menu for viewing and editing a civilian's hands and 9 pocket slots. */
    public static final DeferredHolder<MenuType<?>, MenuType<CivilianInventoryMenu>> CIVILIAN_INVENTORY_MENU =
            MENUS.register("civilian_inventory",
                    () -> new MenuType<>(CivilianInventoryMenu::new, FeatureFlags.DEFAULT_FLAGS));

    /**
     * The creative tab for everything Empire registers, icon the bonfire. The items are only in this tab, not also in the
     * game's own (same pattern as Seismic Surveyance's tab). The bonfire's structure part has no item.
     */
    public static final Supplier<CreativeModeTab> EMPIRE_TAB = TABS.register("empire",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.empire.empire"))
                    .icon(() -> new ItemStack(BONFIRE_ITEM.get()))
                    .displayItems((parameters, output) -> {
                        output.accept(BONFIRE_ITEM.get());
                        output.accept(TALC_ORE_ITEM.get());
                        output.accept(DEEPSLATE_TALC_ORE_ITEM.get());
                        output.accept(RAW_TALC.get());
                        output.accept(BLESSED_TALC.get());
                        output.accept(TARNISHED_TALC.get());
                        output.accept(ADMINISTRATIVE_LEDGER.get());
                        output.accept(CHARRED_SCRAP.get());
                    })
                    .build());

    public static void register(IEventBus modEventBus) {
        BLOCKS.register(modEventBus);
        ITEMS.register(modEventBus);
        BLOCK_ENTITY_TYPES.register(modEventBus);
        LOOT_CONDITION_TYPES.register(modEventBus);
        TABS.register(modEventBus);
        ENTITY_TYPES.register(modEventBus);
        MENUS.register(modEventBus);
        modEventBus.addListener(EmpireContent::onEntityAttributes);
    }

    private static void onEntityAttributes(EntityAttributeCreationEvent event) {
        event.put(CIVILIAN.get(), CivilianEntity.createAttributes().build());
    }

    private EmpireContent() {
    }
}
