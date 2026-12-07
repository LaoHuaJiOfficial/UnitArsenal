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
    private static final float donorTimeFraction = 0.08f, hullTimeFraction = 0.04f;
    private static final float researchTimeFraction = 0.65f;
    private static final float minHullWorkload = 0.8f, maxHullWorkload = 1.2f;
    private static final double researchPriceScale = 1.60, installFraction = 0.40;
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
        int canonical = WeaponResearch.canonical(donor, index);
        return researchPrices.get(donor, IntMap::new).get(canonical, () -> researchQuote(donor, canonical));
    }

    public static ItemStack[] installCost(UnitType donor, int index) {
        int canonical = WeaponResearch.canonical(donor, index);
        return installPrices.get(donor, IntMap::new).get(canonical, () -> installQuote(researchCost(donor, canonical)));
    }

    private static ItemStack[] researchQuote(UnitType donor, int canonical) {
        Profile source = UnitProduction.profile(donor);
        if(source.materials.length == 0) return ItemStack.empty;
        double rate = (0.25 + 0.55 * outputWeight(donor, canonical)) / source.mounts;
        ItemStack[] price = new ItemStack[source.materials.length];
        for(int item = 0; item < price.length; item++) {
            ItemStack ingredient = source.materials[item];
            // Scale the previous payable quote, including its two-step minimum.
            int base = Math.max(2 * priceStep, roundedCost(ingredient.amount * rate));
            price[item] = new ItemStack(ingredient.item, roundedCost(base * researchPriceScale));
        }
        return price;
    }

    private static ItemStack[] installQuote(ItemStack[] research) {
        if(research.length == 0) return ItemStack.empty;
        ItemStack[] price = new ItemStack[research.length];
        for(int item = 0; item < price.length; item++) {
            ItemStack license = research[item];
            price[item] = new ItemStack(license.item, roundedCost(license.amount * installFraction));
        }
        return price;
    }

    private static int roundedCost(double raw) {
        double steps = Math.ceil((raw - 1e-8) / priceStep);
        return (int)Math.min(maxItemCost, Math.max(1, steps) * priceStep);
    }

    private static double outputWeight(UnitType donor, int canonical) {
        double load = WeaponOutput.load(donor.weapons.get(canonical));
        return load / (load + 140d);
    }

    private static float hullWorkload(UnitType hull, UnitType donor, int canonical) {
        return Mathf.lerp(minHullWorkload, maxHullWorkload, MountCompatibility.capacityUsed(hull, donor.weapons.get(canonical)));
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

    static float mountTime(UnitType hull, UnitType donor, int index) {
        Profile frame = UnitProduction.profile(hull), weapon = UnitProduction.profile(donor);
        int canonical = WeaponResearch.canonical(donor, index);
        float baseline = hullTimeFraction * frame.time / frame.mounts + donorTimeFraction * weapon.time / weapon.mounts;
        return baseline * hullWorkload(hull, donor, canonical);
    }

    public static float singleInstallTime(UnitType hull, UnitType donor, int index, Team team) {
        return installTime(mountTime(hull, donor, index), team);
    }

    static float installTime(float work, Team team) {
        return timed(work, team, 3f, 60f);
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
