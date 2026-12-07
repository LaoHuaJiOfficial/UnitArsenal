package arsenal;

import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Log;
import mindustry.type.ItemStack;
import mindustry.type.PayloadStack;
import mindustry.type.UnitType;
import mindustry.world.Block;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static mindustry.Vars.content;

/** Recognizes unit and payload recipes exposed as public data by custom production blocks. */
final class ModUnitRecipes {
    private static final Pattern timeField = Pattern.compile(
        "(?:build|craft|construct|production|spawn|assembly|upgrade|process|recipe|work)?(?:time|duration|ticks)");
    private final ObjectMap<Class<?>, Seq<Field>> fields = new ObjectMap<>();

    @FunctionalInterface
    interface Sink {
        void add(UnitType output, ItemStack[] items, UnitType previous, Seq<PayloadStack> payloads, float time);
    }

    @FunctionalInterface
    interface PayloadSink {
        void add(Block output, int count, ItemStack[] items, Seq<PayloadStack> payloads, float time);
    }

    void read(Block block, Sink recipes, PayloadSink payloadRecipes) {
        for(Field field : fieldsOf(block.getClass())) {
            if(field.getDeclaringClass() == Block.class || !isContainer(field.getType())) continue;
            try {
                Object table = field.get(block);
                if(table instanceof ObjectMap<?, ?> map) {
                    float time = time(block, false);
                    for(var entry : map) readEntry(entry.key, entry.value, time, recipes);
                } else if(table instanceof Map<?, ?> map) {
                    float time = time(block, false);
                    for(var entry : map.entrySet()) readEntry(entry.getKey(), entry.getValue(), time, recipes);
                } else if(table instanceof Iterable<?> rows) {
                    for(Object row : rows) readPlan(row, recipes, payloadRecipes);
                } else if(table instanceof Object[] rows) {
                    for(Object row : rows) readPlan(row, recipes, payloadRecipes);
                }
            } catch(ReflectiveOperationException | LinkageError | RuntimeException error) {
                Log.warn("Unit Arsenal could not inspect @.@: @", block.name, field.getName(), error.toString());
            }
        }
    }

    private void readPlan(Object plan, Sink production, PayloadSink payloadRecipes) throws IllegalAccessException {
        if(plan == null || !isDescriptor(plan.getClass())) return;
        UnitType output = null;
        for(Field field : fieldsOf(plan.getClass())) {
            if(!UnitType.class.isAssignableFrom(field.getType()) || !(field.get(plan) instanceof UnitType unit)) continue;
            if(output != null && output != unit) return;
            output = unit;
        }
        float time = time(plan, true);
        if(time <= 0f) return;
        if(output == null) {
            readPayloadPlan(plan, time, payloadRecipes);
            return;
        }
        if(!registered(output)) return;
        ItemStack[] items = ingredients(plan, true, ItemStack.class).toArray(ItemStack.class);
        Seq<PayloadStack> payloads = ingredients(plan, true, PayloadStack.class);
        if(items.length > 0 || payloads.any()) production.add(output, items, null, payloads, time);
    }

    private void readPayloadPlan(Object plan, float time, PayloadSink recipes) throws IllegalAccessException {
        for(Field field : fieldsOf(plan.getClass())) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            if(!isContainer(field.getType()) || !isOutput(name) || name.contains("byproduct")) continue;
            var outputs = stacks(field.get(plan), PayloadStack.class);
            if(outputs.size != 1 || !(outputs.first().item instanceof Block output)
                || content.block(output.name) != output || outputs.first().amount <= 0) continue;
            var items = ingredients(plan, true, ItemStack.class);
            var payloads = ingredients(plan, true, PayloadStack.class);
            if(items.isEmpty() && payloads.isEmpty()) continue;
            recipes.add(output, outputs.first().amount, items.toArray(ItemStack.class), payloads, time);
        }
    }

    private void readEntry(Object key, Object value, float time, Sink recipes) throws IllegalAccessException {
        if(time <= 0f) return;
        UnitType output, previous = null;
        if(key instanceof UnitType[] pair && pair.length == 2 && registered(pair[0]) && registered(pair[1]) && pair[0] != pair[1]) {
            previous = pair[0];
            output = pair[1];
        } else if(key instanceof UnitType unit && registered(unit)) {
            output = unit;
        } else {
            return;
        }
        if(value == null) return;
        var items = ingredients(value, true, ItemStack.class);
        var payloads = ingredients(value, true, PayloadStack.class);
        if(items.any() || payloads.any() || (previous != null && value instanceof ItemStack[])) {
            recipes.add(output, items.toArray(ItemStack.class), previous, payloads, time);
        }
    }

    private <T> Seq<T> ingredients(Object data, boolean allowNested, Class<T> ingredientType) throws IllegalAccessException {
        var direct = stacks(data, ingredientType);
        if(direct.any() || !isDescriptor(data.getClass())) return direct;
        Seq<T> match = null;
        for(Field field : fieldsOf(data.getClass())) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            if(isOutput(name)) continue;
            Class<?> type = field.getType();
            Seq<T> items = null;
            if(isContainer(type)) {
                items = stacks(field.get(data), ingredientType);
            } else if(allowNested && isDescriptor(type)) {
                Object nested = field.get(data);
                if(nested != null) items = ingredients(nested, false, ingredientType);
            }
            if(items == null || items.isEmpty()) continue;
            if(match != null) return new Seq<>();
            match = items;
        }
        return match == null ? new Seq<>() : match;
    }

    private float time(Object data, boolean allowUnnamed) throws IllegalAccessException {
        float named = 0f, only = 0f;
        int namedCount = 0, count = 0;
        for(Field field : fieldsOf(data.getClass())) {
            if(field.getDeclaringClass() == Block.class || !numeric(field.getType())) continue;
            if(!(field.get(data) instanceof Number value)) continue;
            float ticks = value.floatValue();
            if(!Float.isFinite(ticks) || ticks <= 0f) continue;
            only = ticks;
            count++;
            String name = field.getName().toLowerCase(Locale.ROOT);
            if(timeField.matcher(name).matches()) {
                named = ticks;
                namedCount++;
            }
        }
        if(namedCount == 1) return named;
        return namedCount == 0 && count == 1 && allowUnnamed ? only : 0f;
    }

    private Seq<Field> fieldsOf(Class<?> type) {
        return fields.get(type, () -> {
            var result = new Seq<Field>();
            for(Field field : type.getFields()) {
                if(Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) continue;
                if(!Modifier.isPublic(field.getDeclaringClass().getModifiers())) field.setAccessible(true);
                result.add(field);
            }
            return result;
        });
    }

    private static <T> Seq<T> stacks(Object value, Class<T> ingredientType) {
        var items = new Seq<T>();
        Iterable<?> sequence;
        if(value instanceof Object[] array) sequence = java.util.Arrays.asList(array);
        else if(value instanceof Iterable<?> iterable) sequence = iterable;
        else return items;
        for(Object element : sequence) {
            if(!ingredientType.isInstance(element)) {
                items.clear();
                break;
            }
            items.add(ingredientType.cast(element));
        }
        return items;
    }

    private static boolean registered(UnitType unit) {
        // Saved numeric IDs can be remapped while a world is loading.
        return unit != null && content.unit(unit.name) == unit;
    }

    private static boolean isOutput(String name) {
        return name.contains("output") || name.contains("result") || name.contains("byproduct");
    }

    private static boolean isContainer(Class<?> type) {
        return Object[].class.isAssignableFrom(type) || Iterable.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type);
    }

    private static boolean numeric(Class<?> type) {
        return type == int.class || type == long.class || type == float.class || type == double.class || Number.class.isAssignableFrom(type);
    }

    private static boolean isDescriptor(Class<?> type) {
        String name = type.getName();
        return !type.isPrimitive() && !type.isArray() && !type.isEnum() && !type.isInterface()
            && !name.startsWith("java.") && !name.startsWith("arc.") && !name.startsWith("mindustry.");
    }
}
