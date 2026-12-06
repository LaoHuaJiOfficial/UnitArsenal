package arsenal;

import arc.Events;
import arc.math.Mathf;
import arc.struct.IntMap;
import arc.struct.ObjectMap;
import arsenal.UnitProduction.Profile;
import mindustry.game.EventType.DataPatchLoadEvent;
import mindustry.game.EventType.WorldLoadBeginEvent;
import mindustry.game.EventType.WorldLoadEvent;
import mindustry.game.Team;
import mindustry.type.ItemStack;
import mindustry.type.UnitType;

import static mindustry.Vars.state;

/** Material prices, work times and mount requirements used by the workshop and server. */
public final class RefitEconomy {
    public static final float ticksPerSecond = 60f;
    private static final double installMultiplier = 1.10;
    private static final float donorTimeFraction = 0.30f, hullTimeFraction = 0.12f;
    private static final float researchTimeFraction = 0.65f;
    private static final int priceStep = 50;
    private static final int maxItemCost = 8_000_000;

    private static final ObjectMap<UnitType, IntMap<ItemStack[]>> installPrices = new ObjectMap<>();
    private static final ObjectMap<UnitType, IntMap<ItemStack[]>> researchPrices = new ObjectMap<>();

    private RefitEconomy() {}

    static void init() {
        Events.on(WorldLoadBeginEvent.class, event -> clear());
        Events.on(DataPatchLoadEvent.class, event -> clear());
        Events.on(WorldLoadEvent.class, event -> UnitProduction.indexIfNeeded());
    }

    private static void clear() {
        UnitProduction.clear();
        installPrices.clear();
        researchPrices.clear();
        MountCompatibility.clear();
    }

    public static boolean available(UnitType type) {
        return type != null && !state.rules.isBanned(type) && type.unlockedNowHost();
    }

    public static ItemStack[] researchCost(UnitType donor, int index) {
        return weaponCost(researchPrices, donor, index, 1d);
    }

    public static ItemStack[] installCost(UnitType donor, int index) {
        return weaponCost(installPrices, donor, index, installMultiplier);
    }

    private static ItemStack[] weaponCost(ObjectMap<UnitType, IntMap<ItemStack[]>> cache,
                                          UnitType donor, int index, double multiplier) {
        int canonical = WeaponResearch.canonical(donor, index);
        return cache.get(donor, IntMap::new).get(canonical, () -> {
            Profile source = UnitProduction.profile(donor);
            if(source.materials.length == 0) return ItemStack.empty;
            double rate = multiplier * priceMultiplier(donor, canonical) / source.mounts;
            ItemStack[] price = new ItemStack[source.materials.length];
            for(int item = 0; item < price.length; item++) {
                ItemStack ingredient = source.materials[item];
                double steps = Math.ceil((ingredient.amount * rate - 1e-8) / priceStep);
                int amount = (int)Math.min(maxItemCost, Math.max(1, steps) * priceStep);
                price[item] = new ItemStack(ingredient.item, amount);
            }
            return price;
        });
    }

    private static double priceMultiplier(UnitType donor, int canonical) {
        double load = WeaponOutput.load(donor.weapons.get(canonical));
        return 3.15 + 2.45 * (load / (load + 140d));
    }

    public static float productionTime(UnitType type) {
        return UnitProduction.profile(type).time;
    }

    static ItemStack[] productionMaterials(UnitType type) {
        return UnitProduction.profile(type).materials;
    }

    public static boolean canMount(UnitType hull, UnitType donor, int weapon) {
        return MountCompatibility.allows(hull, donor, donor.weapons.get(weapon));
    }

    static float mountTime(UnitType hull, UnitType donor) {
        Profile frame = UnitProduction.profile(hull), weapon = UnitProduction.profile(donor);
        return hullTimeFraction * frame.time / frame.mounts + donorTimeFraction * weapon.time / weapon.mounts;
    }

    static float installTime(float work, Team team) {
        return timed(work, team, 3f, 180f);
    }

    public static float researchTime(UnitType donor, Team team) {
        Profile weapon = UnitProduction.profile(donor);
        return timed(researchTimeFraction * weapon.time / weapon.mounts, team, 10f, 240f);
    }

    private static float timed(float work, Team team, float min, float max) {
        float speed = state.rules.unitBuildSpeed(team);
        if(!Float.isFinite(speed) || speed <= 0f) speed = 1f;
        return Mathf.clamp(work / speed, min * ticksPerSecond, max * ticksPerSecond);
    }
}
