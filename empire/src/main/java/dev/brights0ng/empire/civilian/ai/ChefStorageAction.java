// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianFulfilmentMeters;
import dev.brights0ng.empire.rules.ChefUtility;
import dev.brights0ng.empire.rules.CivilianSkill;
import dev.brights0ng.empire.rules.CivilianSkills;
import dev.brights0ng.empire.rules.FarmerUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * Level-4 Cookhouse-aware container transfer action:
 * <ul>
 *   <li>Deposits food safely into cooling blocks' food slots (1..9) or regular storage blocks.</li>
 *   <li>Deposits ice/snow coolants strictly into cooling blocks' coolant slot (0).</li>
 *   <li>Withdraws ingredients oldest non-rotting cohort first (skipping rotting stacks and cooler ice slots).</li>
 *   <li>Withdraws fuels (preferring {@code charred_scrap} &amp; coal/charcoal) and coolants from regular storage.</li>
 *   <li>Scales duration with {@code routingEfficiencyMultiplier}, Fulfilment {@code productivity}, and
 *       {@link CivilianSkill#LOGISTICS}, handles rookie Logistics spills, and awards Logistics XP.</li>
 * </ul>
 */
public final class ChefStorageAction implements CivilianAction {

    public enum Mode {
        DEPOSIT_ITEMS,
        DEPOSIT_COOLANT,
        WITHDRAW_OLDEST_ITEM,
        WITHDRAW_FUEL,
        WITHDRAW_COOLANT
    }

    private static final double REACH_MARGIN = 1.1;

    private final ChefWorkScanner scanner;
    private final BlockPos storagePos;
    private final Mode mode;
    @Nullable
    private final Item targetItem;
    private final int maxCount;
    @Nullable
    private final Map<Item, Integer> depositMap;
    @Nullable
    private final BlockPos coolantTargetPos;

    private int ticks;
    private int durationTicks = 1;
    private boolean opened;
    private int movedItems;

    public static ChefStorageAction depositItems(ChefWorkScanner scanner, BlockPos storagePos, Map<Item, Integer> counts) {
        return new ChefStorageAction(scanner, storagePos, Mode.DEPOSIT_ITEMS, null, 0, new HashMap<>(counts), null);
    }

    public static ChefStorageAction depositCoolant(ChefWorkScanner scanner, BlockPos coolerPos, int maxCount) {
        return new ChefStorageAction(scanner, coolerPos, Mode.DEPOSIT_COOLANT, null, maxCount, null, coolerPos);
    }

    public static ChefStorageAction withdrawOldestItem(ChefWorkScanner scanner, BlockPos storagePos, Item item, int maxCount) {
        return new ChefStorageAction(scanner, storagePos, Mode.WITHDRAW_OLDEST_ITEM, item, maxCount, null, null);
    }

    public static ChefStorageAction withdrawFuel(ChefWorkScanner scanner, BlockPos storagePos, int maxCount) {
        return new ChefStorageAction(scanner, storagePos, Mode.WITHDRAW_FUEL, null, maxCount, null, null);
    }

    public static ChefStorageAction withdrawCoolant(ChefWorkScanner scanner, BlockPos storagePos, BlockPos targetCooler, int maxCount) {
        return new ChefStorageAction(scanner, storagePos, Mode.WITHDRAW_COOLANT, null, maxCount, null, targetCooler);
    }

    private ChefStorageAction(ChefWorkScanner scanner, BlockPos storagePos, Mode mode,
                              @Nullable Item targetItem, int maxCount,
                              @Nullable Map<Item, Integer> depositMap, @Nullable BlockPos coolantTargetPos) {
        this.scanner = Objects.requireNonNull(scanner, "scanner");
        this.storagePos = Objects.requireNonNull(storagePos, "storagePos").immutable();
        this.mode = mode;
        this.targetItem = targetItem;
        this.maxCount = Math.max(0, maxCount);
        this.depositMap = depositMap;
        this.coolantTargetPos = coolantTargetPos != null ? coolantTargetPos.immutable() : null;
    }

    public int movedItems() {
        return movedItems;
    }

    @Override
    public String name() {
        return "chef_" + mode.name().toLowerCase(java.util.Locale.ROOT) + "(" + storagePos.toShortString() + ")";
    }

    @Override
    public void start(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        ticks = 0;
        movedItems = 0;
        opened = false;
        civ.getNavigation().stop();
        double routing = civ.derivedStats().routingEfficiencyMultiplier();
        double productivity = CivilianFulfilmentMeters.evaluate(ctx.level(), civ).productivity();
        double skillSpeed = CivilianSkills.speedMultiplier(civ.skills().level(CivilianSkill.LOGISTICS));
        durationTicks = FarmerUtility.scaledWorkTicks(ChefUtility.TRANSFER_BASE_TICKS, routing, productivity, skillSpeed);

        if (ctx.level().hasChunkAt(storagePos)) {
            CookhouseContainers.signalStorageOpen(ctx.level(), storagePos, true);
            opened = true;
        }
    }

    @Override
    public Status tick(AiContext ctx) {
        ServerLevel level = ctx.level();
        CivilianEntity civ = ctx.civilian();
        if (!level.hasChunkAt(storagePos)) {
            closeIfOpen(level);
            return Status.FAILED;
        }
        double maxReach = civ.derivedStats().blockReach() + REACH_MARGIN;
        if (!storagePos.closerToCenterThan(civ.position(), maxReach)) {
            closeIfOpen(level);
            return Status.FAILED;
        }

        ticks++;
        civ.getLookControl().setLookAt(
                storagePos.getX() + 0.5, storagePos.getY() + 0.5, storagePos.getZ() + 0.5, 30.0F, 30.0F);
        if (ticks == 1) {
            civ.swing(InteractionHand.MAIN_HAND);
        }
        civ.schedule().addWorkDoneTicks(1);

        if (ticks < durationTicks) {
            return Status.RUNNING;
        }

        boolean attemptFumble = civ.getRandom().nextDouble() < civ.currentFumbleChance(CivilianSkill.LOGISTICS);
        movedItems = switch (mode) {
            case DEPOSIT_ITEMS -> executeDepositItems(level, civ, attemptFumble);
            case DEPOSIT_COOLANT -> executeDepositCoolant(level, civ);
            case WITHDRAW_OLDEST_ITEM -> executeWithdrawOldestItem(level, civ, attemptFumble);
            case WITHDRAW_FUEL -> executeWithdrawFuel(level, civ);
            case WITHDRAW_COOLANT -> executeWithdrawCoolant(level, civ);
        };
        closeIfOpen(level);
        scanner.invalidate();
        if (movedItems > 0) {
            civ.awardSkillActionXp(level, CivilianSkill.LOGISTICS, CivilianSkills.transferBaseXp(movedItems));
            return Status.SUCCEEDED;
        }
        return Status.FAILED;
    }

    @Override
    public void stop(AiContext ctx) {
        closeIfOpen(ctx.level());
    }

    @Override
    public boolean canYieldCleanly() {
        return ticks >= durationTicks;
    }

    private int executeDepositItems(ServerLevel level, CivilianEntity civ, boolean attemptFumble) {
        if (depositMap == null || depositMap.isEmpty()) {
            return 0;
        }
        int totalMoved = 0;
        boolean spilledOnce = false;
        SimpleContainer inv = civ.inventory();
        for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            ItemStack st = inv.getItem(slot);
            if (st.isEmpty()) {
                continue;
            }
            int want = depositMap.getOrDefault(st.getItem(), 0);
            if (want <= 0) {
                continue;
            }
            int toDeposit = Math.min(st.getCount(), want);
            int spill = (attemptFumble && !spilledOnce && st.getMaxStackSize() > 1 && !st.isDamageableItem()
                    && CookhouseContainers.canStoreItem(level, storagePos, st))
                    ? Math.min(toDeposit >= 4 ? 2 : 1, toDeposit)
                    : 0;
            int insertCount = toDeposit - spill;
            int inserted = 0;
            if (insertCount > 0) {
                ItemStack batch = st.copyWithCount(insertCount);
                ItemStack rem = CookhouseContainers.storeItem(level, storagePos, batch, false);
                inserted = insertCount - rem.getCount();
            }
            int spilled = 0;
            if (spill > 0 && (inserted > 0 || CookhouseContainers.canStoreItem(level, storagePos, st))) {
                Block.popResource(level, civ.blockPosition(), st.copyWithCount(spill));
                spilled = spill;
                spilledOnce = true;
            }
            int removed = inserted + spilled;
            if (removed > 0) {
                Item item = st.getItem();
                st.shrink(removed);
                if (st.isEmpty()) {
                    inv.setItem(slot, ItemStack.EMPTY);
                }
                depositMap.put(item, Math.max(0, want - removed));
                scanner.markStoredOutput(item, inserted);
                totalMoved += removed;
            }
        }
        // Check main hand too if non-empty.
        ItemStack main = civ.getMainHandItem();
        if (!main.isEmpty() && !civ.isUsingItem()) {
            int want = depositMap.getOrDefault(main.getItem(), 0);
            if (want > 0) {
                int toDeposit = Math.min(main.getCount(), want);
                ItemStack rem = CookhouseContainers.storeItem(level, storagePos, main.copyWithCount(toDeposit), false);
                int inserted = toDeposit - rem.getCount();
                if (inserted > 0) {
                    Item item = main.getItem();
                    main.shrink(inserted);
                    if (main.isEmpty()) {
                        civ.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    }
                    depositMap.put(item, Math.max(0, want - inserted));
                    scanner.markStoredOutput(item, inserted);
                    totalMoved += inserted;
                }
            }
        }
        return totalMoved;
    }

    private int executeDepositCoolant(ServerLevel level, CivilianEntity civ) {
        int want = maxCount;
        int totalMoved = 0;
        SimpleContainer inv = civ.inventory();
        for (int slot = 0; slot < inv.getContainerSize() && want > 0; slot++) {
            ItemStack st = inv.getItem(slot);
            if (st.isEmpty() || !CookhouseContainers.isCoolantFor(level, storagePos, st)) {
                continue;
            }
            int move = Math.min(want, st.getCount());
            ItemStack rem = CookhouseContainers.insertCoolant(level, storagePos, st.copyWithCount(move), false);
            int inserted = move - rem.getCount();
            if (inserted > 0) {
                st.shrink(inserted);
                if (st.isEmpty()) {
                    inv.setItem(slot, ItemStack.EMPTY);
                }
                want -= inserted;
                totalMoved += inserted;
            }
        }
        return totalMoved;
    }

    private int executeWithdrawOldestItem(ServerLevel level, CivilianEntity civ, boolean attemptFumble) {
        if (targetItem == null || maxCount <= 0) {
            return 0;
        }
        int totalMoved = 0;
        int need = maxCount;
        boolean spilledOnce = false;
        while (need > 0) {
            int space = TransferItemsAction.availableSpaceFor(civ.inventory(), new ItemStack(targetItem));
            int toTake = Math.min(need, space);
            if (toTake <= 0) {
                break;
            }
            ItemStack extracted = CookhouseContainers.extractOldestNonRottingItem(level, storagePos, targetItem, toTake);
            if (extracted.isEmpty()) {
                break;
            }
            int got = extracted.getCount();
            if (attemptFumble && !spilledOnce && extracted.getMaxStackSize() > 1 && !extracted.isDamageableItem()) {
                int spill = Math.min(got >= 4 ? 2 : 1, got);
                Block.popResource(level, civ.blockPosition(), extracted.split(spill));
                spilledOnce = true;
            }
            if (!extracted.isEmpty()) {
                ItemStack leftover = civ.inventory().addItem(extracted);
                if (!leftover.isEmpty()) {
                    CookhouseContainers.storeItem(level, storagePos, leftover, false);
                    got -= leftover.getCount();
                }
            }
            if (got <= 0) {
                break;
            }
            totalMoved += got;
            need -= got;
        }
        return totalMoved;
    }

    private int executeWithdrawFuel(ServerLevel level, CivilianEntity civ) {
        IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, storagePos, null);
        if (handler == null || maxCount <= 0) {
            return 0;
        }
        // Find highest-priority fuel slot in this storage block.
        int bestSlot = -1;
        int bestPriority = -1;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack st = handler.getStackInSlot(slot);
            if (CookhouseContainers.isChefFuel(st, RecipeType.SMOKING)) {
                int p = CookhouseContainers.fuelPriority(st);
                if (p > bestPriority) {
                    bestPriority = p;
                    bestSlot = slot;
                }
            }
        }
        if (bestSlot < 0) {
            return 0;
        }
        ItemStack sample = handler.getStackInSlot(bestSlot);
        int space = TransferItemsAction.availableSpaceFor(civ.inventory(), sample);
        int toTake = Math.min(Math.min(maxCount, sample.getCount()), space);
        if (toTake <= 0) {
            return 0;
        }
        ItemStack extracted = handler.extractItem(bestSlot, toTake, false);
        if (extracted.isEmpty()) {
            return 0;
        }
        int got = extracted.getCount();
        ItemStack leftover = civ.inventory().addItem(extracted);
        if (!leftover.isEmpty()) {
            CookhouseContainers.storeItem(level, storagePos, leftover, false);
            got -= leftover.getCount();
        }
        return got;
    }

    private int executeWithdrawCoolant(ServerLevel level, CivilianEntity civ) {
        IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, storagePos, null);
        if (handler == null || maxCount <= 0 || coolantTargetPos == null) {
            return 0;
        }
        int totalMoved = 0;
        int need = maxCount;
        for (int slot = 0; slot < handler.getSlots() && need > 0; slot++) {
            ItemStack st = handler.getStackInSlot(slot);
            if (st.isEmpty() || !CookhouseContainers.isCoolantFor(level, coolantTargetPos, st)) {
                continue;
            }
            int space = TransferItemsAction.availableSpaceFor(civ.inventory(), st);
            int toTake = Math.min(Math.min(need, st.getCount()), space);
            if (toTake <= 0) {
                continue;
            }
            ItemStack extracted = handler.extractItem(slot, toTake, false);
            if (extracted.isEmpty()) {
                continue;
            }
            int got = extracted.getCount();
            ItemStack leftover = civ.inventory().addItem(extracted);
            if (!leftover.isEmpty()) {
                CookhouseContainers.storeItem(level, storagePos, leftover, false);
                got -= leftover.getCount();
            }
            totalMoved += got;
            need -= got;
        }
        return totalMoved;
    }

    private void closeIfOpen(ServerLevel level) {
        if (opened) {
            opened = false;
            CookhouseContainers.signalStorageOpen(level, storagePos, false);
        }
    }
}
