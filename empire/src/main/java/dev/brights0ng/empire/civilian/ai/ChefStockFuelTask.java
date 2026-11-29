// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;

/**
 * Level-3 Chef task: keeps valid Smoker and Furnace cooking stations stocked with burnable fuel from cookhouse
 * storage (preferring {@code empire:charred_scrap} first, then coal/charcoal/wood; Bright, 2026-11-28).
 */
public final class ChefStockFuelTask implements CivilianTask {

    private enum Phase {
        FETCH_MOVE,
        FETCH_TAKE,
        LOAD_MOVE,
        LOAD_PUT
    }

    private final ChefWorkScanner scanner;
    @Nullable
    private BlockPos targetStation;
    @Nullable
    private BlockPos sourceStorage;
    private int neededFuel;
    private Phase phase = Phase.FETCH_MOVE;
    @Nullable
    private CivilianAction currentAction;

    public ChefStockFuelTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_stock_fuel";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || (snap.emptyFuelStations() <= 0 && snap.lowFuelStations() <= 0)) {
            return false;
        }
        if (pickNeediestStation(snap) == null) {
            return false;
        }
        if (hasCarriedFuel(ctx.civilian())) {
            return true;
        }
        return ChefWorkScanner.findFuelSourceStorage(ctx.level(), snap) != null;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_STOCK_FUEL_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        return ChefUtility.stockFuelUrgency(snap.emptyFuelStations(), snap.lowFuelStations());
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        targetStation = null;
        sourceStorage = null;
        currentAction = null;
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return;
        }
        ChefWorkScanner.StationEntry st = pickNeediestStation(snap);
        if (st == null) {
            return;
        }
        targetStation = st.pos();
        neededFuel = Math.max(1, CookhouseContainers.STATION_TARGET_FUEL - st.fuelCount());

        if (hasCarriedFuel(ctx.civilian())) {
            startLoadFuel(ctx);
        } else {
            sourceStorage = ChefWorkScanner.findFuelSourceStorage(ctx.level(), snap);
            if (sourceStorage == null) {
                return;
            }
            startFetchFuel(ctx);
        }
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null || targetStation == null) {
            return CivilianAction.Status.FAILED;
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status == CivilianAction.Status.RUNNING) {
            return CivilianAction.Status.RUNNING;
        }
        currentAction.stop(ctx);
        currentAction = null;

        if (status != CivilianAction.Status.SUCCEEDED) {
            return CivilianAction.Status.FAILED;
        }
        switch (phase) {
            case FETCH_MOVE -> {
                if (sourceStorage == null) {
                    return CivilianAction.Status.FAILED;
                }
                phase = Phase.FETCH_TAKE;
                currentAction = ChefStorageAction.withdrawFuel(scanner, sourceStorage, neededFuel);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            case FETCH_TAKE -> {
                if (!hasCarriedFuel(ctx.civilian())) {
                    return CivilianAction.Status.FAILED;
                }
                startLoadFuel(ctx);
                return currentAction != null ? CivilianAction.Status.RUNNING : CivilianAction.Status.FAILED;
            }
            case LOAD_MOVE -> {
                phase = Phase.LOAD_PUT;
                currentAction = new ChefStationAction(scanner, targetStation,
                        ChefStationAction.Mode.LOAD_FUEL, null, neededFuel);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            case LOAD_PUT -> {
                scanner.invalidate();
                return CivilianAction.Status.SUCCEEDED;
            }
        }
        return CivilianAction.Status.SUCCEEDED;
    }

    @Override
    public void stop(AiContext ctx) {
        if (currentAction != null) {
            currentAction.stop(ctx);
            currentAction = null;
        }
        targetStation = null;
        sourceStorage = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_stock_fuel";
    }

    private void startFetchFuel(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        double reach = FarmWorkScanner.workReach(civ);
        if (!sourceStorage.closerToCenterThan(civ.position(), reach)) {
            phase = Phase.FETCH_MOVE;
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), sourceStorage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            phase = Phase.FETCH_TAKE;
            currentAction = ChefStorageAction.withdrawFuel(scanner, sourceStorage, neededFuel);
        }
        currentAction.start(ctx);
    }

    private void startLoadFuel(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        double reach = FarmWorkScanner.workReach(civ);
        if (!targetStation.closerToCenterThan(civ.position(), reach)) {
            phase = Phase.LOAD_MOVE;
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), targetStation, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            phase = Phase.LOAD_PUT;
            currentAction = new ChefStationAction(scanner, targetStation,
                    ChefStationAction.Mode.LOAD_FUEL, null, neededFuel);
        }
        currentAction.start(ctx);
    }

    @Nullable
    private static ChefWorkScanner.StationEntry pickNeediestStation(ChefWorkScanner.CookhouseSnapshot snap) {
        ChefWorkScanner.StationEntry best = null;
        for (ChefWorkScanner.StationEntry st : snap.stations()) {
            if (st.fuelCount() > CookhouseContainers.STATION_LOW_FUEL) {
                continue;
            }
            if (best == null || st.fuelCount() < best.fuelCount()
                    || (st.fuelCount() == best.fuelCount() && st.smoker() && !best.smoker())) {
                best = st;
            }
        }
        return best;
    }

    private static boolean hasCarriedFuel(CivilianEntity civ) {
        SimpleContainer inv = civ.inventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (CookhouseContainers.isChefFuel(inv.getItem(i), RecipeType.SMOKING)) {
                return true;
            }
        }
        ItemStack main = civ.getMainHandItem();
        return !main.isEmpty() && !civ.isUsingItem() && CookhouseContainers.isChefFuel(main, RecipeType.SMOKING);
    }
}
