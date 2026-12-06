package arsenal;

import arc.struct.ObjectMap;
import arc.struct.ObjectSet;
import arc.util.Log;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.PayloadStack;
import mindustry.type.UnitType;
import mindustry.world.Block;
import mindustry.world.blocks.units.Reconstructor;
import mindustry.world.blocks.units.UnitAssembler;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.consumers.ConsumeItems;
import mindustry.world.meta.BuildVisibility;

import java.util.Arrays;
import java.util.List;

import static mindustry.Vars.content;

/** Indexes production recipes and expands upgrades and assembler payloads into production totals. */
final class UnitProduction {
    private static final int maxRecipeItemAmount = 8_000_000;
    private static final ObjectMap<UnitType, Recipe> recipes = new ObjectMap<>();
    private static final ObjectMap<UnitType, Profile> profiles = new ObjectMap<>();
    private static final ObjectMap<Class<?>, Boolean> customRequirements = new ObjectMap<>();
    private static final ObjectSet<UnitType> visiting = new ObjectSet<>();
    private static boolean indexed;

    private UnitProduction() {}

    static void clear() {
        recipes.clear();
        profiles.clear();
        visiting.clear();
        indexed = false;
    }

    static void indexIfNeeded() {
        if(indexed) return;

        var modUpgrades = new ObjectMap<UnitType, Recipe>();
        var modProduction = new ObjectMap<UnitType, Recipe>();
        var factories = new ObjectMap<UnitType, Recipe>();
        var assemblers = new ObjectMap<UnitType, Recipe>();
        var custom = new ModUnitRecipes();

        for(Block block : content.blocks()) {
            if(block.buildVisibility == BuildVisibility.sandboxOnly) continue;
            if(block instanceof Reconstructor upgrade) {
                var consumer = upgrade.findConsumer(cons -> cons instanceof ConsumeItems);
                ItemStack[] items = consumer instanceof ConsumeItems materials ? materials.items : ItemStack.empty;
                for(UnitType[] pair : upgrade.upgrades) {
                    if(pair != null && pair.length >= 2) {
                        register(recipes, pair[1], items, pair[0], upgrade.constructTime);
                    }
                }
            } else if(block instanceof UnitFactory factory) {
                for(var plan : factory.plans) register(factories, plan.unit, plan.requirements, null, plan.time);
            } else if(block instanceof UnitAssembler assembler) {
                for(var plan : assembler.plans) {
                    if(plan.unit != null && plan.requirements != null && plan.requirements.any()) {
                        assemblers.get(plan.unit, () -> new Recipe(null, null, plan.requirements, plan.time));
                    }
                }
            } else if(block.isModded()) {
                custom.read(block, (unit, items, previous, time) -> register(modUpgrades, unit, items, previous, time),
                    (unit, items, previous, time) -> register(modProduction, unit, items, previous, time));
            }
        }

        // Prefer upgrades, then direct factory and mod recipes, then assemblers.
        for(var group : List.of(modUpgrades, factories, modProduction, assemblers)) {
            for(var entry : group) if(!recipes.containsKey(entry.key)) recipes.put(entry.key, entry.value);
        }
        for(UnitType unit : content.units()) {
            if(recipes.containsKey(unit)) continue;
            Recipe recipe = declaredRecipe(unit);
            if(recipe != null) recipes.put(unit, recipe);
        }
        indexed = true;
    }

    static Profile profile(UnitType unit) {
        indexIfNeeded();
        Profile cached = profiles.get(unit);
        if(cached != null) return cached;
        if(!visiting.add(unit)) return new Profile(unit, ItemStack.empty, fallbackTime(unit));
        try {
            Recipe recipe = recipes.get(unit);
            Profile result = recipe == null
                ? new Profile(unit, ItemStack.empty, fallbackTime(unit))
                : expand(unit, recipe);
            profiles.put(unit, result);
            return result;
        } finally {
            visiting.remove(unit);
        }
    }

    private static Profile expand(UnitType unit, Recipe recipe) {
        var materials = new ObjectMap<Item, Double>();
        float time = recipe.time;
        addMaterials(materials, recipe.items, 1);
        if(recipe.previous != null) {
            Profile base = profile(recipe.previous);
            addMaterials(materials, base.materials, 1);
            time += base.time;
        }
        if(recipe.payloads != null) {
            for(PayloadStack payload : recipe.payloads) {
                if(payload.amount <= 0) continue;
                if(payload.item instanceof UnitType child) {
                    Profile component = profile(child);
                    addMaterials(materials, component.materials, payload.amount);
                    time += component.time * payload.amount;
                } else if(payload.item instanceof Block block) {
                    addMaterials(materials, block.requirements, payload.amount);
                    time += Math.max(0f, block.buildTime) * payload.amount;
                }
            }
        }
        return new Profile(unit, sortedMaterials(materials),
            Float.isFinite(time) && time > 0f ? time : fallbackTime(unit));
    }

    private static void register(ObjectMap<UnitType, Recipe> target, UnitType output, ItemStack[] items, UnitType previous, float time) {
        if(output == null || (previous == null && !hasMaterials(items))) return;
        target.get(output, () -> new Recipe(items, previous, null, time));
    }

    private static Recipe declaredRecipe(UnitType unit) {
        if(!customRequirements.get(unit.getClass(), () -> {
            try {
                return unit.getClass().getMethod("getRequirements", UnitType[].class, float[].class).getDeclaringClass() != UnitType.class;
            } catch(ReflectiveOperationException | LinkageError error) {
                return false;
            }
        })) return null;

        UnitType[] previous = {null};
        float[] time = {0f};
        try {
            ItemStack[] items = unit.getRequirements(previous, time);
            return previous[0] != null || hasMaterials(items) ? new Recipe(items, previous[0], null, time[0]) : null;
        } catch(RuntimeException | LinkageError error) {
            Log.warn("Unit Arsenal could not read production requirements for @: @", unit.name, error.toString());
            return null;
        }
    }

    private static boolean hasMaterials(ItemStack[] items) {
        if(items == null) return false;
        for(ItemStack stack : items) if(isIngredient(stack)) return true;
        return false;
    }

    private static float fallbackTime(UnitType unit) {
        return (float)Math.sqrt(Math.max(1f, unit.health)) * RefitEconomy.ticksPerSecond;
    }

    private static void addMaterials(ObjectMap<Item, Double> bill, ItemStack[] items, int count) {
        if(items == null) return;
        for(ItemStack stack : items) {
            if(isIngredient(stack)) {
                bill.put(stack.item, bill.get(stack.item, 0.0) + (double)stack.amount * count);
            }
        }
    }

    private static boolean isIngredient(ItemStack stack) {
        return stack != null && stack.item != null && stack.amount > 0;
    }

    private static ItemStack[] sortedMaterials(ObjectMap<Item, Double> materials) {
        ItemStack[] result = new ItemStack[materials.size];
        int index = 0;
        for(var entry : materials) {
            result[index++] = new ItemStack(entry.key, (int)Math.min(maxRecipeItemAmount, entry.value));
        }
        Arrays.sort(result, (a, b) -> Integer.compare(a.item.id, b.item.id));
        return result;
    }

    private static final class Recipe {
        final ItemStack[] items;
        final UnitType previous;
        final Iterable<PayloadStack> payloads;
        final float time;

        Recipe(ItemStack[] items, UnitType previous, Iterable<PayloadStack> payloads, float time) {
            this.items = items;
            this.previous = previous;
            this.payloads = payloads;
            this.time = time;
        }
    }

    static final class Profile {
        final ItemStack[] materials;
        final float time;
        final int mounts;

        Profile(UnitType type, ItemStack[] materials, float time) {
            this.materials = materials;
            this.time = time;
            mounts = Math.max(1, type.weapons.count(Refit::eligible));
        }
    }
}
