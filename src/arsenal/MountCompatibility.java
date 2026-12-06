package arsenal;

import arc.math.Mathf;
import arc.struct.ObjectMap;
import mindustry.type.ItemStack;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.type.weapons.RepairBeamWeapon;

final class MountCompatibility {
    private static final float chassisTolerance = 1.35f;
    private static final float minimumWeaponShare = 0.45f;
    private static final float stockOutputTolerance = 2f;
    private static final ObjectMap<UnitType, Chassis> chassis = new ObjectMap<>();

    private MountCompatibility() {}

    static void clear() {
        chassis.clear();
        WeaponOutput.clear();
    }

    static boolean allows(UnitType hull, UnitType donor, Weapon weapon) {
        if(hull == donor) return true;
        Chassis receiver = chassis.get(hull, () -> new Chassis(hull));
        Chassis source = chassis.get(donor, () -> new Chassis(donor));
        float load = WeaponOutput.load(weapon);
        boolean repair = weapon instanceof RepairBeamWeapon;
        float sourcePeak = repair ? source.repair : source.attack;
        float share = Mathf.clamp((float)Math.sqrt(load / Math.max(1f, sourcePeak)), minimumWeaponShare, 1f);
        float receiverPeak = repair ? receiver.repair : receiver.attack;
        float limit = Math.max(receiverPeak * stockOutputTolerance, 24f * receiver.strength);
        return source.strength * share <= receiver.strength * chassisTolerance && load <= limit;
    }

    private static float finitePositive(float value) {
        return Float.isFinite(value) ? Math.max(0f, value) : 0f;
    }

    private static final class Chassis {
        final float strength, attack, repair;

        Chassis(UnitType unit) {
            double materials = 0.0;
            for(ItemStack stack : RefitEconomy.productionMaterials(unit)) {
                materials += stack.amount * (double)Math.max(0.1f, finitePositive(stack.item.cost));
            }
            strength = (float)(
                Math.pow(Math.max(1f, finitePositive(unit.health)) / 200f, 0.40) *
                Math.pow((8f + finitePositive(unit.armor)) / 8f, 0.15) *
                Math.pow(Math.max(1f, finitePositive(unit.hitSize)) / 8f, 0.20) *
                Math.pow(Math.max(25.0, materials) / 25.0, 0.20) *
                Math.pow(Math.max(600f, finitePositive(RefitEconomy.productionTime(unit))) / 600f, 0.05)
            );
            float attackLoad = 0f, repairLoad = 0f;
            for(Weapon weapon : unit.weapons) {
                if(!Refit.eligible(weapon)) continue;
                if(weapon instanceof RepairBeamWeapon) repairLoad = Math.max(repairLoad, WeaponOutput.load(weapon));
                else attackLoad = Math.max(attackLoad, WeaponOutput.load(weapon));
            }
            attack = attackLoad;
            repair = repairLoad;
        }
    }
}
