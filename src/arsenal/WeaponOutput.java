package arsenal;

import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.entities.bullet.*;
import mindustry.entities.pattern.ShootMulti;
import mindustry.entities.pattern.ShootPattern;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.type.weapons.PointDefenseWeapon;
import mindustry.type.weapons.RepairBeamWeapon;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Locale;

/** Damage and repair estimates for a single physical mount. All durations are in game ticks. */
final class WeaponOutput {
    private static final double ticks = RefitEconomy.ticksPerSecond, targetHealth = 1000d;
    private static final double limit = 1e12;
    private static final int maxDepth = 16, maxNodes = 256;
    private static final ObjectMap<Weapon, Float> loads = new ObjectMap<>();
    private static final ObjectMap<Class<?>, Extension> extensions = new ObjectMap<>();

    private WeaponOutput() {}

    static void clear() {
        loads.clear();
    }

    static float load(Weapon weapon) {
        return loads.get(weapon, () -> {
            double output;
            if(weapon instanceof RepairBeamWeapon repair) {
                output = (positive(repair.repairSpeed) + positive(repair.fractionRepairSpeed) * targetHealth / 100d) * ticks;
            } else if(weapon instanceof PointDefenseWeapon) {
                // Interception only applies while there are incoming projectiles.
                output = 0.15d * positive(weapon.bullet.damage) * ticks / Math.max(1d, positive(weapon.reload));
            } else {
                double duration = weapon.alwaysContinuous ? Math.max(positive(weapon.bullet.lifetime), ticks * 3d)
                    : positive(weapon.bullet.lifetime);
                double volley = new Scan().projectile(weapon.bullet, duration, 0) * shots(weapon.shoot, 0);
                double cycle = Math.max(1d, positive(weapon.reload));
                if(weapon.continuous) cycle = Math.max(cycle, duration + positive(weapon.shoot.firstShotDelay));
                output = Math.max(volley * ticks / cycle, volley / 3d);
            }
            double range = positive(weapon.range());
            return (float)Math.max(1d, Math.min(limit, output * (1d + 0.5d * Math.min(1d, range / 320d))));
        });
    }

    private static double shots(ShootPattern pattern, int depth) {
        if(pattern == null || depth >= 4) return 1d;
        if(pattern instanceof ShootMulti multi) {
            double destinations = 0d;
            for(var child : multi.dest) destinations += shots(child, depth + 1);
            return Math.min(1024d, shots(multi.source, depth + 1) * destinations);
        }
        return Math.min(1024, Math.max(0, pattern.shots));
    }

    private static double positive(double value) {
        return Double.isFinite(value) ? Math.min(limit, Math.max(0d, value)) : 0d;
    }

    private static double pulses(double duration, double interval) {
        return interval > 0d ? Math.min(3600d, Math.floor(duration / Math.max(1d, interval))) : 0d;
    }

    private static double area(double radius) {
        return 1d + 1.5d * Math.min(1d, positive(radius) / 80d);
    }

    private static final class Scan {
        private final IdentityHashMap<Object, Boolean> path = new IdentityHashMap<>();
        private int remaining = maxNodes;

        double projectile(BulletType bullet, double duration, int depth) {
            if(bullet == null || depth >= maxDepth || remaining <= 0 || path.put(bullet, Boolean.TRUE) != null) return 0d;
            remaining--;
            try {
                var mod = extensions.get(bullet.getClass(), () -> new Extension(bullet.getClass()));
                double declared = mod.declaredDamage(bullet, duration);
                if(declared >= 0d) return positive(declared);
                if(bullet instanceof MultiBulletType multi) {
                    double total = 0d;
                    for(BulletType child : multi.bullets) {
                        if(remaining <= 0) break;
                        total += child(child, depth);
                    }
                    return positive(total * positive(multi.repeat));
                }
                if(bullet.spawnUnit != null) return spawned(bullet.spawnUnit, depth + 1);

                if(bullet.instantDisappear) duration = 0d;
                double continuous = mod.continuous(bullet);
                boolean line = bullet instanceof LaserBulletType || bullet instanceof ShrapnelBulletType
                    || bullet instanceof RailBulletType || bullet instanceof ContinuousBulletType
                    || bullet instanceof PointLaserBulletType;
                boolean directHit = bullet.collides || line || bullet instanceof LightningBulletType
                    || bullet instanceof SapBulletType || bullet instanceof PointBulletType;
                double hits = 1d;
                if(bullet.pierce || bullet.pierceBuilding || line) {
                    double targets = bullet.pierceCap > 0 ? Math.min(4, bullet.pierceCap) : 4d;
                    hits += 0.38d * (targets - 1d) / (1d + 3d * positive(bullet.pierceDamageFactor));
                }
                double rawDirect = directHit ? positive(bullet.damage) : 0d;
                double direct = rawDirect;
                if(bullet.maxDamageFraction > 0f) direct = Math.min(direct, targetHealth * bullet.maxDamageFraction);
                double impacts = 1d;
                if(continuous > 0d) {
                    impacts = rawDirect > 0d ? pulses(duration, rawDirect * ticks / continuous) : 1d;
                    direct = continuous * duration / ticks * (rawDirect > 0d ? direct / rawDirect : 1d);
                }
                double impact = direct * hits;
                double splash = bullet.splashDamageRadius > 0f ? positive(bullet.splashDamage) * area(bullet.splashDamageRadius) : 0d;
                if(bullet instanceof EmpBulletType emp) {
                    splash += rawDirect * area(emp.radius) * (positive(emp.powerDamageScl) * 0.25d
                        + (emp.hitUnits ? positive(emp.unitDamageScl) * 0.75d : 0d));
                }
                double status = bullet.status == null || !(directHit || splash > 0d) ? 0d
                    : positive(bullet.status.damage) * statusTime(bullet, duration, continuous) * Math.min(1d, positive(bullet.statusChance));
                double lightning = arcDamage(bullet);
                double terrain = (bullet.makeFire ? 12d : 0d) + Math.min(4d, positive(bullet.incendAmount)) * 6d
                    * Math.min(1d, positive(bullet.incendChance));
                if(bullet.puddleLiquid != null && bullet.puddleLiquid.effect != null) {
                    terrain += positive(bullet.puddleLiquid.effect.damage) * 30d * Math.min(4d, positive(bullet.puddles));
                }
                double building = Math.min(5d, positive(bullet.buildingDamageMultiplier));
                double shield = Math.min(5d, positive(bullet.shieldDamageMultiplier));
                // Quote a mix of unit and building encounters. Shield and armor effects receive a smaller premium.
                double armor = Math.min(1.25d, 1d + 0.2d * (1d - positive(bullet.armorMultiplier)));
                double impactValue = (impact + (splash + lightning) * impacts) * (0.75d + 0.25d * building)
                    * (0.9d + 0.1d * shield) * (bullet.pierceArmor ? 1.15d : Math.max(0.6d, armor));
                double healing = (positive(bullet.healAmount) + positive(bullet.healPercent) * targetHealth / 100d)
                    * (splash > 0d ? area(bullet.splashDamageRadius) : 1d);
                double sustain = impact * Math.min(1d, positive(bullet.lifesteal)
                    + (bullet instanceof SapBulletType sap ? positive(sap.sapStrength) : 0d));
                return positive(impactValue + status + (terrain + healing) * impacts + children(bullet, duration, impacts, depth)
                    + sustain + mod.extraDamage(bullet, duration, this, depth));
            } finally {
                path.remove(bullet);
            }
        }

        private double children(BulletType bullet, double duration, double impacts, int depth) {
            double total = 0d;
            if(bullet.fragBullet != null) {
                double lifeScale = (positive(bullet.fragLifeMin) + positive(bullet.fragLifeMax)) / 2d;
                double bursts = bullet.fragOnHit ? Math.max(1d, impacts) : 1d;
                if(bullet.pierceFragCap >= 0) bursts = Math.min(bursts, bullet.pierceFragCap);
                total += projectile(bullet.fragBullet, positive(bullet.fragBullet.lifetime) * lifeScale, depth + 1)
                    * bursts * positive(bullet.fragBullets) * (bullet.fragSpread == 0f && bullet.fragRandomSpread <= 12f ? 0.85d : 0.55d);
            }
            if(bullet.intervalBullet != null) {
                double count = pulses(duration, bullet.bulletInterval)
                    - Math.max(0d, pulses(positive(bullet.intervalDelay) - 1d, bullet.bulletInterval));
                if(count > 0d) total += child(bullet.intervalBullet, depth) * positive(bullet.intervalBullets) * count * 0.55d;
            }
            if(bullet.spawnBullets != null) {
                for(BulletType child : bullet.spawnBullets) {
                    if(remaining <= 0) break;
                    total += child(child, depth);
                }
            }
            if(bullet.despawnUnit != null) {
                total += spawned(bullet.despawnUnit, depth + 1) * Math.max(1d, impacts) * positive(bullet.despawnUnitCount)
                    * Math.min(1d, positive(bullet.despawnUnitChance));
            }
            return total;
        }

        private double child(BulletType bullet, int depth) {
            return bullet == null ? 0d : projectile(bullet, positive(bullet.lifetime), depth + 1);
        }

        private double spawned(UnitType unit, int depth) {
            if(depth >= maxDepth || remaining <= 0 || path.put(unit, Boolean.TRUE) != null) return 0d;
            remaining--;
            try {
                double total = unit.flying && !unit.lowAltitude ? Math.pow(positive(unit.hitSize), 0.75d)
                    * positive(unit.crashDamageMultiplier) * 2.5d : 0d;
                double life = unit.lifetime > 0f ? positive(unit.lifetime) : ticks * 3d;
                for(Weapon weapon : unit.weapons) {
                    if(remaining <= 0) break;
                    if(weapon.bullet == null) continue;
                    double count = weapon.bullet.killShooter ? 1d
                        : 1d + pulses(life - positive(weapon.shoot.firstShotDelay), Math.max(1d, positive(weapon.reload)));
                    total += child(weapon.bullet, depth) * shots(weapon.shoot, 0) * count;
                }
                return total;
            } finally {
                path.remove(unit);
            }
        }
    }

    private static double statusTime(BulletType bullet, double duration, double continuous) {
        // Reapplying a status refreshes its duration instead of stacking every damage tick.
        return positive(bullet.statusDuration) + (continuous > 0d ? duration : 0d);
    }

    private static double arcDamage(BulletType bullet) {
        double count = positive(bullet.lightning);
        if(bullet instanceof LaserBulletType laser && laser.lightningSpacing > 0f) {
            count += 2d * (1d + positive(laser.length) / Math.max(1d, laser.lightningSpacing));
        }
        double length = positive(bullet.lightningLength) + positive(bullet.lightningLengthRand) / 2d;
        return count * positive(bullet.lightningDamage < 0f ? bullet.damage : bullet.lightningDamage)
            * (0.6d + Math.min(1d, length / 24d));
    }

    /**
     * A public arsenalDamage(float lifetimeTicks) can provide total expected damage per projectile,
     * including scripted effects. A negative value uses the standard estimate instead.
     */
    private static final class Extension {
        final Seq<Field> damage = new Seq<>(), projectiles = new Seq<>();
        Field interval, radius;
        Method declaration;

        Extension(Class<?> type) {
            if(type.getName().startsWith("mindustry.")) return;
            try {
                declaration = type.getMethod("arsenalDamage", float.class);
                declaration.setAccessible(true);
            } catch(ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
            try {
                Field[] fields = type.getFields();
                Arrays.sort(fields, Comparator.comparing(Field::getName).thenComparing(f -> f.getDeclaringClass().getName()));
                for(Field field : fields) {
                    if(Modifier.isStatic(field.getModifiers()) || field.getDeclaringClass().getName().startsWith("mindustry.")) continue;
                    String name = field.getName().toLowerCase(Locale.ROOT);
                    field.setAccessible(true);
                    if(BulletType.class.isAssignableFrom(field.getType())
                        || (field.getType().isArray() && BulletType.class.isAssignableFrom(field.getType().getComponentType()))
                        || (Seq.class.isAssignableFrom(field.getType()) && (name.contains("bullet") || name.contains("projectile")))) {
                        projectiles.add(field);
                    } else if(field.getType() == float.class || field.getType() == double.class || field.getType() == int.class) {
                        if(!name.equals("damage") && name.endsWith("damage")) damage.add(field);
                        if(name.equals("damageinterval") || name.equals("dotinterval")) interval = field;
                        if(name.equals("dotradius") || name.equals("damageradius")) radius = field;
                    }
                }
            } catch(RuntimeException | LinkageError ignored) {}
        }

        double declaredDamage(BulletType bullet, double duration) {
            if(declaration == null) return -1d;
            try {
                Object result = declaration.invoke(bullet, (float)duration);
                if(result instanceof Number number && Double.isFinite(number.doubleValue())) return number.doubleValue();
            } catch(ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
            return -1d;
        }

        double continuous(BulletType bullet) {
            try {
                return positive(bullet.continuousDamage());
            } catch(RuntimeException | StackOverflowError | LinkageError ignored) {
                return 0d;
            }
        }

        double extraDamage(BulletType bullet, double duration, Scan scan, int depth) {
            if(damage.isEmpty() && projectiles.isEmpty()) return 0d;
            double extra = 0d;
            try {
                double period = interval != null ? interval.getDouble(bullet)
                    : bullet instanceof ContinuousBulletType beam ? beam.damageInterval : ticks;
                for(Field field : damage) {
                    String name = field.getName().toLowerCase(Locale.ROOT);
                    double amount = positive(field.getDouble(bullet));
                    if(name.contains("dot") || name.contains("tick") || name.contains("pulse")) {
                        extra += amount * pulses(duration, period) * (radius == null ? 1d : area(radius.getDouble(bullet)));
                    } else {
                        extra += amount * (name.contains("shield") ? 0.25d : 1d);
                    }
                }
                if(projectiles.isEmpty()) return extra;
                var seen = new IdentityHashMap<BulletType, Boolean>();
                seen.put(bullet.fragBullet, Boolean.TRUE);
                seen.put(bullet.intervalBullet, Boolean.TRUE);
                seen.put(bullet.lightningType, Boolean.TRUE);
                if(bullet.spawnBullets != null) for(var child : bullet.spawnBullets) seen.put(child, Boolean.TRUE);
                for(Field field : projectiles) {
                    if(scan.remaining <= 0) break;
                    Object value = field.get(bullet);
                    if(value instanceof BulletType child) extra += extraChild(child, scan, depth, seen);
                    else if(value instanceof Object[] children) {
                        for(Object child : children) {
                            if(scan.remaining <= 0) break;
                            if(child instanceof BulletType nested) extra += extraChild(nested, scan, depth, seen);
                        }
                    } else if(value instanceof Seq<?> children) {
                        for(Object child : children) {
                            if(scan.remaining <= 0) break;
                            if(child instanceof BulletType nested) extra += extraChild(nested, scan, depth, seen);
                        }
                    }
                }
            } catch(IllegalAccessException | RuntimeException | LinkageError ignored) {}
            return extra;
        }

        private double extraChild(BulletType child, Scan scan, int depth, IdentityHashMap<BulletType, Boolean> seen) {
            return seen.put(child, Boolean.TRUE) == null ? scan.child(child, depth) * 0.55d : 0d;
        }
    }
}
