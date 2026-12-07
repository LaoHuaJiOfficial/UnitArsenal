package arsenal;

import arc.struct.ObjectMap;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import arc.util.Log;
import mindustry.ctype.UnlockableContent;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.PayloadStack;
import mindustry.type.UnitType;
import mindustry.world.Block;
import mindustry.world.blocks.units.Reconstructor;
import mindustry.world.blocks.units.UnitAssembler;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.consumers.ConsumeItems;
import mindustry.world.consumers.ConsumePayloads;
import mindustry.world.meta.BuildVisibility;

import java.util.Arrays;
import java.util.List;

import static mindustry.Vars.content;

/** Indexes production recipes and expands upgrades and assembler payloads into production totals. */
final class UnitProduction {
    private static final int maxRecipeItemAmount = 8_000_000;
    private static final ObjectMap<UnitType, Recipe> recipes = new ObjectMap<>();
    private static final ObjectMap<Block, Recipe> payloadRecipes = new ObjectMap<>();
    private static final ObjectMap<UnlockableContent, ProductionCost> costs = new ObjectMap<>();
    private static final ObjectMap<UnitType, Profile> profiles = new ObjectMap<>();
    private static final ObjectMap<Class<?>, Boolean> customRequirements = new ObjectMap<>();
    private static final ObjectSet<UnlockableContent> visiting = new ObjectSet<>();
    private static final ObjectSet<UnlockableContent> unresolved = new ObjectSet<>();
    private static boolean indexed;

    private UnitProduction() {}

    static void clear() {
        recipes.clear();
        payloadRecipes.clear();
        costs.clear();
        profiles.clear();
        visiting.clear();
        unresolved.clear();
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
                for(UnitType[] pair : upgrade.upgrades) {
                    if(pair != null && pair.length >= 2) {
                        register(recipes, pair[1], recipe(block, null, pair[0], null, upgrade.constructTime));
                    }
                }
            } else if(block instanceof UnitFactory factory) {
                for(var plan : factory.plans) {
                    register(factories, plan.unit, recipe(block, plan.requirements, null, null, plan.time));
                }
            } else if(block instanceof UnitAssembler assembler) {
                for(var plan : assembler.plans) {
                    register(assemblers, plan.unit, recipe(block, plan.itemReq, null, plan.requirements, plan.time));
                }
            } else if(block.isModded()) {
                custom.read(block, (unit, items, previous, payloads, time) -> register(
                    previous == null ? modProduction : modUpgrades, unit, recipe(block, items, previous, payloads, time)),
                    (output, count, items, payloads, time) ->
                        register(payloadRecipes, output, recipe(block, items, null, payloads, time, count)));
            }
        }

        // Prefer explicit upgrade and assembler plans over alternate item-only mod recipes.
        for(var group : List.of(modUpgrades, factories, assemblers, modProduction)) {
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
        ProductionCost cost = productionCost(unit);
        float time = cost == null ? 0f : cost.time;
        var result = new Profile(unit, cost == null ? ItemStack.empty : sortedMaterials(cost.materials),
            Float.isFinite(time) && time > 0f ? time : fallbackTime(unit));
        profiles.put(unit, result);
        return result;
    }

    private static ProductionCost productionCost(UnlockableContent part) {
        ProductionCost cached = costs.get(part);
        if(cached != null) return cached;
        if(unresolved.contains(part) || !visiting.add(part)) return null;
        try {
            Recipe recipe = part instanceof UnitType unit ? recipes.get(unit) : payloadRecipes.get((Block)part);
            if(recipe == null && part instanceof Block block && hasMaterials(block.requirements)) {
                recipe = new Recipe(block.requirements, null, null, Math.max(0f, block.buildTime), 1);
            }
            ProductionCost result = recipe == null ? null : expand(recipe);
            if(result == null) unresolved.add(part);
            else costs.put(part, result);
            return result;
        } finally {
            visiting.remove(part);
        }
    }

    private static ProductionCost expand(Recipe recipe) {
        var materials = new ObjectMap<Item, Double>();
        float time = recipe.time;
        addMaterials(materials, recipe.items);
        if(recipe.previous != null) {
            ProductionCost previous = productionCost(recipe.previous);
            if(previous == null) return null;
            addMaterials(materials, previous.materials, 1);
            time += previous.time;
        }
        if(recipe.payloads != null) {
            for(PayloadStack payload : recipe.payloads) {
                if(payload == null || payload.amount <= 0) continue;
                if(!(payload.item instanceof UnitType || payload.item instanceof Block)) return null;
                ProductionCost component = productionCost(payload.item);
                if(component == null) return null;
                addMaterials(materials, component.materials, payload.amount);
                time += component.time * payload.amount;
            }
        }
        if(recipe.count != 1) {
            for(var entry : materials) materials.put(entry.key, entry.value / recipe.count);
        }
        return new ProductionCost(materials, time / recipe.count);
    }

    private static Recipe recipe(Block block, ItemStack[] items, UnitType previous, Seq<PayloadStack> payloads, float time) {
        return recipe(block, items, previous, payloads, time, 1);
    }

    private static Recipe recipe(Block block, ItemStack[] items, UnitType previous, Seq<PayloadStack> payloads, float time, int count) {
        var materials = new Seq<ItemStack>();
        if(items != null) materials.addAll(items);
        var parts = new Seq<PayloadStack>();
        if(payloads != null) parts.addAll(payloads);
        for(var consumer : block.nonOptionalConsumers) {
            if(consumer instanceof ConsumeItems fixed && fixed.items != items) materials.addAll(fixed.items);
            if(consumer instanceof ConsumePayloads fixed && fixed.payloads != payloads) parts.addAll(fixed.payloads);
        }
        return new Recipe(materials.toArray(ItemStack.class), previous, parts, time, count);
    }

    private static <T> void register(ObjectMap<T, Recipe> target, T output, Recipe recipe) {
        if(output == null || (recipe.previous == null && !hasMaterials(recipe.items) && !recipe.hasPayloads())) return;
        target.get(output, () -> recipe);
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
            return previous[0] != null || hasMaterials(items) ? new Recipe(items, previous[0], null, time[0], 1) : null;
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

    private static void addMaterials(ObjectMap<Item, Double> bill, ItemStack[] items) {
        if(items == null) return;
        for(ItemStack stack : items) {
            if(isIngredient(stack)) {
                bill.put(stack.item, bill.get(stack.item, 0.0) + stack.amount);
            }
        }
    }

    private static void addMaterials(ObjectMap<Item, Double> bill, ObjectMap<Item, Double> items, int count) {
        for(var entry : items) bill.put(entry.key, bill.get(entry.key, 0.0) + entry.value * count);
    }

    private static boolean isIngredient(ItemStack stack) {
        return stack != null && stack.item != null && stack.amount > 0;
    }

    private static ItemStack[] sortedMaterials(ObjectMap<Item, Double> materials) {
        ItemStack[] result = new ItemStack[materials.size];
        int index = 0;
        for(var entry : materials) {
            int amount = (int)Math.min(maxRecipeItemAmount, Math.max(1, Math.ceil(entry.value - 1e-8)));
            result[index++] = new ItemStack(entry.key, amount);
        }
        Arrays.sort(result, (a, b) -> Integer.compare(a.item.id, b.item.id));
        return result;
    }

    private static final class ProductionCost {
        final ObjectMap<Item, Double> materials;
        final float time;

        ProductionCost(ObjectMap<Item, Double> materials, float time) {
            this.materials = materials;
            this.time = time;
        }
    }

    private static final class Recipe {
        final ItemStack[] items;
        final UnitType previous;
        final Seq<PayloadStack> payloads;
        final float time;
        final int count;

        Recipe(ItemStack[] items, UnitType previous, Seq<PayloadStack> payloads, float time, int count) {
            this.items = items;
            this.previous = previous;
            this.payloads = payloads;
            this.time = time;
            this.count = count;
        }

        boolean hasPayloads() {
            return payloads != null && payloads.contains(stack -> stack != null && stack.item != null && stack.amount > 0);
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
