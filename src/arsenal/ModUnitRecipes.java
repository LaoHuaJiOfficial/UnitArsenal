package arsenal;

import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Log;
import mindustry.type.ItemStack;
import mindustry.type.UnitType;
import mindustry.world.Block;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static mindustry.Vars.content;

/** Recognizes unit recipes exposed as public data by custom production blocks. */
final class ModUnitRecipes {
    private static final Pattern timeField = Pattern.compile(
        "(?:build|craft|construct|production|spawn|assembly|upgrade|process|recipe|work)?(?:time|duration|ticks)");
    private final ObjectMap<Class<?>, Seq<Field>> fields = new ObjectMap<>();

    @FunctionalInterface
    interface Sink {
        void add(UnitType output, ItemStack[] items, UnitType previous, float time);
    }

    void read(Block block, Sink upgrades, Sink production) {
        for(Field field : fieldsOf(block.getClass())) {
            if(field.getDeclaringClass() == Block.class || !isContainer(field.getType())) continue;
            try {
                Object table = field.get(block);
                if(table instanceof ObjectMap<?, ?> map) {
                    float time = time(block, false);
                    for(var entry : map) readEntry(entry.key, entry.value, time, upgrades, production);
                } else if(table instanceof Map<?, ?> map) {
                    float time = time(block, false);
                    for(var entry : map.entrySet()) readEntry(entry.getKey(), entry.getValue(), time, upgrades, production);
                } else if(table instanceof Iterable<?> rows) {
                    for(Object row : rows) readPlan(row, production);
                } else if(table instanceof Object[] rows) {
                    for(Object row : rows) readPlan(row, production);
                }
            } catch(ReflectiveOperationException | LinkageError | RuntimeException error) {
                Log.warn("Unit Arsenal could not inspect @.@: @", block.name, field.getName(), error.toString());
            }
        }
    }

    private void readPlan(Object plan, Sink production) throws IllegalAccessException {
        if(plan == null || !isDescriptor(plan.getClass())) return;
        UnitType output = null;
        for(Field field : fieldsOf(plan.getClass())) {
            if(!UnitType.class.isAssignableFrom(field.getType()) || !(field.get(plan) instanceof UnitType unit)) continue;
            if(output != null && output != unit) return;
            output = unit;
        }
        if(!registered(output)) return;
        float time = time(plan, true);
        if(time <= 0f) return;
        ItemStack[] items = ingredients(plan, true);
        if(items != null) production.add(output, items, null, time);
    }

    private static void readEntry(Object key, Object value, float time, Sink upgrades, Sink production) {
        if(time <= 0f) return;
        if(key instanceof UnitType[] pair && pair.length == 2 && registered(pair[0]) && registered(pair[1]) && pair[0] != pair[1]) {
            ItemStack[] items = stacks(value);
            if(items != null) upgrades.add(pair[1], items, pair[0], time);
        } else if(key instanceof UnitType unit && registered(unit)) {
            ItemStack[] items = stacks(value);
            if(items != null && items.length > 0) production.add(unit, items, null, time);
        }
    }

    private ItemStack[] ingredients(Object data, boolean allowNested) throws IllegalAccessException {
        ItemStack[] match = null;
        for(Field field : fieldsOf(data.getClass())) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            if(name.contains("output") || name.contains("result") || name.contains("byproduct")) continue;
            Class<?> type = field.getType();
            ItemStack[] items = null;
            if(isContainer(type)) {
                items = stacks(field.get(data));
            } else if(allowNested && isDescriptor(type)) {
                Object nested = field.get(data);
                if(nested != null) items = ingredients(nested, false);
            }
            if(items == null || items.length == 0) continue;
            if(match != null) return null;
            match = items;
        }
        return match;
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

    private static ItemStack[] stacks(Object value) {
        if(value instanceof ItemStack[] items) return items;
        if(!(value instanceof Iterable<?> sequence)) return null;
        Seq<ItemStack> items = null;
        for(Object element : sequence) {
            if(!(element instanceof ItemStack item)) return null;
            if(items == null) items = new Seq<>();
            items.add(item);
        }
        return items == null ? null : items.toArray(ItemStack.class);
    }

    private static boolean registered(UnitType unit) {
        // Saved numeric IDs can be remapped while a world is loading.
        return unit != null && content.unit(unit.name) == unit;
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
