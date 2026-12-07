package arsenal;

import arc.Core;
import arc.Events;
import arc.func.Boolc;
import arc.math.Mathf;
import arc.struct.IntIntMap;
import arc.struct.IntMap;
import arc.struct.IntSet;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.entities.units.WeaponMount;
import mindustry.game.EventType.*;
import mindustry.game.Team;
import mindustry.gen.Call;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.Unit;
import mindustry.io.SaveFileReader.CustomChunk;
import mindustry.io.SaveVersion;
import mindustry.net.Administration.ActionType;
import mindustry.type.ItemSeq;
import mindustry.type.StatusEffect;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.type.ItemStack;
import mindustry.type.weapons.RepairBeamWeapon;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.modules.ItemModule;

import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

import static mindustry.Vars.*;

/** Server-authoritative refit orders and their synchronized loadouts. */
public final class Refit {
    private static final float legacyDuration = 180f;
    private static final int stripAll = -1, stripOriginals = -2, removedWeapon = -1;
    private static final int saveVersionWithWeaponKeys = -6, backupVersionWithWeaponKeys = -2;

    public static final int maxBatchUnits = 256;
    private static final String requestPacket = "unit-arsenal-refit-request-v7";
    private static final String statePacket = "unit-arsenal-refit-state-v7";
    private static final String errorPacket = "unit-arsenal-refit-error-v1";

    private static final IntMap<Job> jobs = new IntMap<>();
    private static final IntMap<Seq<Change>> loadouts = new IntMap<>();
    private static final IntMap<Seq<Snapshot>> snapshots = new IntMap<>();
    private static final IntMap<Unit> synchronizedUnits = new IntMap<>();
    private static final IntMap<WeaponMount[]> synchronizedMounts = new IntMap<>();
    private static final IntMap<Boolc> pendingBatches = new IntMap<>();
    private static final IntMap<ItemSeq> pendingRefunds = new IntMap<>();
    private static int batchSequence, nextOrder, clientOrder;
    private static boolean readRefitChunk;
    private static StatusEffect refitting;
    private static final Weapon emptyMount = new Weapon() {
        {
            noAttack = true;
            controllable = mirror = alternate = false;
            useAttackRange = false;
        }

        @Override public void update(Unit unit, WeaponMount mount) {}
        @Override public void draw(Unit unit, WeaponMount mount) {}
        @Override public void drawOutline(Unit unit, WeaponMount mount) {}
        @Override public float range() { return 0f; }
    };

    private static final RefitEffects effects = new RefitEffects();

    public static final class Replacement {
        public final int slot, weapon;
        public final UnitType source;

        public Replacement(int slot, UnitType source, int weapon) {
            this.slot = slot;
            this.source = source;
            this.weapon = weapon;
        }

        private boolean bulkRemoval() {
            return source == null && (slot == stripAll || slot == stripOriginals) && weapon == removedWeapon;
        }
    }

    public static final class Quote {
        public final int units, mounts;
        public final ItemStack[] cost;
        public final String problem;
        public final float duration;

        private Quote(int units, int mounts, ItemStack[] cost, String problem, float duration) {
            this.units = units;
            this.mounts = mounts;
            this.cost = cost;
            this.problem = problem;
            this.duration = duration;
        }
    }

    private static class Batch {
        final Seq<Job> jobs = new Seq<>();
        final ObjectMap<ItemModule, ItemSeq> bills = new ObjectMap<>();
        final ItemSeq total = new ItemSeq();
        int mounts;
        String problem;
        float duration;
    }

    private static class PricedEdit {
        final Change change;
        final Weapon weapon;
        final ItemStack[] cost;
        final float work;

        PricedEdit(Replacement edit, UnitType hull, boolean free) {
            weapon = edit.source.weapons.get(edit.weapon);
            change = new Change(edit.slot, edit.source.name, edit.weapon, weaponKey(weapon), false, 0f, 0f, false, -1);
            cost = free ? ItemStack.empty : RefitEconomy.installCost(edit.source, edit.weapon);
            work = free ? 0f : RefitEconomy.mountTime(hull, edit.source, edit.weapon);
        }
    }

    private static class Change {
        final int slot, weapon;
        final String source, key;
        final boolean placed, flipped;
        final float x, y;
        final int group;

        Change(int slot, String source, int weapon) {
            this(slot, source, weapon, "", false, 0f, 0f, false, -1);
        }

        Change(int slot, String source, int weapon, String key, boolean placed, float x, float y, boolean flipped, int group) {
            this.slot = slot;
            this.source = source;
            this.weapon = weapon;
            this.key = key;
            this.placed = placed;
            this.x = x;
            this.y = y;
            this.flipped = flipped;
            this.group = group;
        }

        boolean removed() {
            return !placed && source.isEmpty() && weapon == removedWeapon;
        }

        Change withPlacement(int slot, int group) {
            return new Change(slot, source, weapon, key, placed, x, y, flipped, group);
        }
    }

    private static class Snapshot {
        final String hull;
        final Change change;

        Snapshot(String hull, Change change) {
            this.hull = hull;
            this.change = change;
        }
    }

    private static class Job {
        final int unit;
        final String hull;
        final Seq<Change> changes;
        float x, y;
        final float duration;
        float remaining;
        int order, team, corePosition;
        String owner = "";
        ItemStack[] paid = ItemStack.empty;

        Job(int unit, String hull, Seq<Change> changes, float x, float y, float duration, float remaining) {
            this.unit = unit;
            this.hull = hull;
            this.changes = changes;
            this.x = x;
            this.y = y;
            this.duration = duration;
            this.remaining = remaining;
        }
    }

    public static void loadContent() {
        refitting = new StatusEffect("refitting") {{
            speedMultiplier = 0f;
            disarm = true;
            show = false;
        }};
    }

    public static void init() {
        netServer.addPacketHandler(requestPacket, (sender, payload) -> {
            if(payload.length() > 16384) return;
            String[] values = payload.split("\t", -1);
            try {
                if(values.length == 4 && values[0].equals("U")) {
                    undo(sender, Integer.parseInt(values[1]), Integer.parseInt(values[2]), values[3]);
                } else if(values.length == 9 && values[0].equals("P")) {
                    place(sender, Integer.parseInt(values[1]), Integer.parseInt(values[2]), values[3],
                        Integer.parseInt(values[4]), Float.parseFloat(values[5]), Float.parseFloat(values[6]),
                        Boolean.parseBoolean(values[7]), values[8]);
                } else if(values.length >= 7 && values[0].equals("B") && (values.length - 4) % 3 == 0) {
                    receiveBatch(sender, values);
                } else if(values.length == 2 && values[0].equals("C")) {
                    cancel(sender, Integer.parseInt(values[1]));
                }
            } catch(NumberFormatException ignored) {
                // Ignore malformed requests.
            }
        });

        if(!headless) {
            netClient.addPacketHandler(statePacket, Refit::receive);
            netClient.addPacketHandler(errorPacket, message -> ui.showInfoToast(Core.bundle.get(message, message), 3f));
            Events.run(Trigger.draw, Refit::draw);
        }

        Events.on(PlayerConnectionConfirmed.class, event -> {
            if(!net.server()) return;
            for(var entry : loadouts) {
                Unit unit = Groups.unit.getByID(entry.key);
                if(unit != null) {
                    for(Change change : entry.value) {
                        Call.clientPacketReliable(event.player.con, statePacket, completed(entry.key, unit.type.name, change));
                    }
                }
            }
            for(Job job : jobs.values()) Call.clientPacketReliable(event.player.con, statePacket, started(job));
            syncOrder(event.player);
        });
        Events.on(WorldLoadBeginEvent.class, event -> clear());
        Events.on(ResetEvent.class, event -> clear());
        Events.on(UnitDestroyEvent.class, event -> {
            int id = event.unit.id;
            if(!net.client()) synchronizedMounts.remove(id);
            if(loadouts.remove(id) != null && net.server()) {
                Call.clientPacketReliable(statePacket, "R\t" + id);
            }
        });
        Events.run(Trigger.beforeGameUpdate, Refit::beforeUpdate);
        Events.run(Trigger.afterGameUpdate, Refit::afterUpdate);
        registerSaveChunk();
        Events.on(SaveWriteEvent.class, event -> {
            if(!net.client() && !loadouts.isEmpty()) LoadoutBackup.write(Refit::writeLoadoutBackup);
        });
        Events.on(SaveLoadEvent.class, event -> {
            if(event.isMap || net.client()) return;
            if(readRefitChunk) LoadoutBackup.remove();
            else LoadoutBackup.read(Refit::readLoadoutBackup);
        });
    }

    private static void clear() {
        jobs.clear();
        loadouts.clear();
        snapshots.clear();
        synchronizedUnits.clear();
        synchronizedMounts.clear();
        pendingBatches.clear();
        pendingRefunds.clear();
        clientOrder = nextOrder = 0;
        readRefitChunk = false;
    }

    public static float progress(Unit unit) {
        Job job = jobs.get(unit.id);
        return job == null ? -1f : Mathf.clamp(1f - job.remaining / job.duration);
    }

    public static boolean canCancel() {
        return state.isGame() && player != null && cancelOrder(player) != 0;
    }

    public static void requestCancel() {
        int order = cancelOrder(player);
        if(order == 0) return;
        if(net.client()) Call.serverPacketReliable(requestPacket, "C\t" + order);
        else cancel(player, order);
    }

    private static int cancelOrder(Player sender) {
        if(net.client()) return clientOrder;
        int latest = 0;
        for(Job job : jobs.values()) if(ownsOrder(sender, job)) latest = Math.max(latest, job.order);
        return latest;
    }

    private static boolean ownsOrder(Player sender, Job job) {
        return job.order != 0 && sender.team().id == job.team && job.owner.equals(sender.uuid());
    }

    private static void syncOrder(Player sender) {
        if(net.server() && sender.con != null) {
            Call.clientPacketReliable(sender.con, statePacket, "C\t" + cancelOrder(sender));
        }
    }

    private static void cancel(Player sender, int order) {
        if(!state.isGame() || order <= 0) return;
        var iterator = jobs.iterator();
        boolean canceled = false;
        while(iterator.hasNext()) {
            Job job = iterator.next().value;
            if(job.order != order || !ownsOrder(sender, job)) continue;
            iterator.remove();
            stopJob(job, Groups.unit.getByID(job.unit));
            canceled = true;
        }
        syncOrder(sender);
        if(canceled) reject(sender, "arsenal.install-canceled");
    }

    private static void stopJob(Job job, Unit unit) {
        if(unit != null) unit.unapply(refitting);
        if(job.paid.length > 0) {
            Team team = Team.get(job.team);
            var building = world.build(job.corePosition);
            CoreBuild core = building instanceof CoreBuild original && original.team == team ? original : team.core();
            if(core == null) pendingRefunds.get(job.team, ItemSeq::new).add(job.paid);
            else for(ItemStack item : job.paid) core.items.add(item.item, item.amount);
        }
        if(net.server()) Call.clientPacketReliable(statePacket, "X\t" + job.unit);
    }

    public static boolean eligible(Weapon weapon) {
        if(weapon.bullet == null || weapon.bullet.killShooter) return false;
        if(weapon instanceof RepairBeamWeapon repair) {
            return repair.range() > 0f && (repair.targetUnits && repair.autoTarget || repair.targetBuildings);
        }
        return !weapon.noAttack;
    }

    public static boolean sandbox() {
        return state.rules.infiniteResources;
    }

    public static void requestPlacement(Unit unit, UnitType source, int weapon, float x, float y, boolean mirror) {
        if(net.client()) {
            Call.serverPacketReliable(requestPacket, "P\t" + unit.id + "\t" + unit.mounts.length + "\t"
                + source.name + "\t" + weapon + "\t" + x + "\t" + y + "\t" + mirror + "\t" + unit.type.name);
        } else {
            place(player, unit.id, unit.mounts.length, source.name, weapon, x, y, mirror, unit.type.name);
        }
    }

    public static void requestUndo(Unit unit) {
        if(net.client()) Call.serverPacketReliable(requestPacket, "U\t" + unit.id + "\t" + unit.mounts.length + "\t" + unit.type.name);
        else undo(player, unit.id, unit.mounts.length, unit.type.name);
    }

    public static boolean canUndo(Unit unit) {
        return sandbox() && unit.mounts.length > unit.type.weapons.size;
    }

    private static boolean owns(Player sender, Unit unit, int id) {
        return sender != null && unit != null && unit.id == id && unit.isValid() && unit.team == sender.team();
    }

    private static void place(Player sender, int id, int expected, String sourceName, int weapon, float x, float y,
                              boolean mirror, String hull) {
        if(net.client() || !state.isGame() || !sandbox()) return;
        Unit unit = sender == null ? null : sender.unit();
        UnitType source = content.unit(sourceName);
        if(!owns(sender, unit, id) || !unit.type.name.equals(hull) || expected != unit.mounts.length
            || source == null || weapon < 0 || weapon >= source.weapons.size || !eligible(source.weapons.get(weapon))
            || !Float.isFinite(x) || !Float.isFinite(y) || Math.abs(x) > 128f || Math.abs(y) > 128f) return;
        int count = mirror && Math.abs(x) > 0.01f ? 2 : 1;
        // Vanilla mount snapshots encode the count in a signed byte.
        if(expected + count > 120) {
            reject(sender, "This unit has reached the limit of 120 weapon mounts.");
            return;
        }
        if(jobs.containsKey(id)) return;
        Weapon selected = source.weapons.get(weapon);
        String key = weaponKey(selected);
        boolean flip = selected.flipSprite;
        remember(unit, new Change(expected, sourceName, weapon, key, true, x, y, flip, expected));
        if(count == 2) remember(unit, new Change(expected + 1, sourceName, weapon, key, true, -x, y, !flip, expected));
    }

    private static void undo(Player sender, int id, int expected, String hull) {
        if(net.client() || !sandbox()) return;
        Unit unit = sender == null ? null : sender.unit();
        Seq<Change> changes = loadouts.get(id);
        if(!owns(sender, unit, id) || !unit.type.name.equals(hull) || expected != unit.mounts.length || changes == null) return;
        int group = -1;
        for(Change change : changes) if(change.placed) group = Math.max(group, change.group);
        if(group < unit.type.weapons.size) return;
        clearPlacements(unit, changes, group);
    }

    private static void truncate(Unit unit, int length) {
        if(length < unit.type.weapons.size || length > unit.mounts.length) return;
        for(int i = length; i < unit.mounts.length; i++) stopMount(unit.mounts[i]);
        unit.mounts = Arrays.copyOf(unit.mounts, length);
        synchronizedMounts.put(unit.id, unit.mounts);
    }

    private static void stopMount(WeaponMount mount) {
        if(mount == null) return;
        if(mount.bullet != null && mount.weapon.continuous) mount.bullet.remove();
        if(mount.sound != null) mount.sound.stop();
    }

    public static boolean canTarget(Player sender, Unit unit) {
        return sender != null && unit != null && unit.isValid() && unit.team == sender.team()
            && (unit == sender.unit() || unit.allowCommand());
    }

    public static Quote quote(UnitType hull, Seq<Unit> targets, Seq<Replacement> edits) {
        Batch batch = plan(player, hull, targets, edits);
        return new Quote(batch.jobs.size, batch.mounts, batch.total.toArray(), batch.problem, batch.duration);
    }

    public static void request(Unit unit, int slot, UnitType source, int weapon) {
        requestBatch(unit.type, Seq.with(unit), Seq.with(new Replacement(slot, source, weapon)));
    }

    public static void requestBatch(UnitType hull, Seq<Unit> targets, Seq<Replacement> edits) {
        requestBatch(hull, targets, edits, accepted -> {});
    }

    public static void requestStrip(UnitType hull, Seq<Unit> targets, boolean originalsOnly, Boolc result) {
        requestBatch(hull, targets, Seq.with(new Replacement(originalsOnly ? stripOriginals : stripAll, null, removedWeapon)), result);
    }

    public static void requestBatch(UnitType hull, Seq<Unit> targets, Seq<Replacement> edits, Boolc result) {
        if(!net.client()) {
            result.get(startBatch(player, hull, targets, edits));
            return;
        }
        int id = ++batchSequence;
        StringBuilder packet = new StringBuilder("B\t").append(id).append('\t').append(hull.name).append('\t');
        for(int i = 0; i < targets.size; i++) {
            if(i > 0) packet.append(',');
            packet.append(targets.get(i).id);
        }
        for(Replacement edit : edits) {
            packet.append('\t').append(edit.slot).append('\t').append(edit.source == null ? "" : edit.source.name)
                .append('\t').append(edit.weapon);
        }
        if(packet.length() > 16384) {
            reject(player, "arsenal.batch-too-large");
            result.get(false);
        } else {
            pendingBatches.put(id, result);
            Call.serverPacketReliable(requestPacket, packet.toString());
        }
    }

    private static void receiveBatch(Player sender, String[] values) {
        int request = Integer.parseInt(values[1]);
        String[] ids = values[3].split(",", -1);
        if(ids.length > maxBatchUnits) {
            reject(sender, "arsenal.batch-too-large");
            Call.clientPacketReliable(sender.con, statePacket, "A\t" + request + "\tfalse");
            return;
        }
        Seq<Unit> targets = new Seq<>(ids.length);
        for(String id : ids) targets.add(Groups.unit.getByID(Integer.parseInt(id)));
        Seq<Replacement> edits = new Seq<>((values.length - 4) / 3);
        for(int i = 4; i < values.length; i += 3) {
            String source = values[i + 1];
            UnitType donor = source.isEmpty() ? null : content.unit(source);
            if(!source.isEmpty() && donor == null) {
                reject(sender, "arsenal.invalid-edit");
                Call.clientPacketReliable(sender.con, statePacket, "A\t" + request + "\tfalse");
                return;
            }
            edits.add(new Replacement(Integer.parseInt(values[i]), donor, Integer.parseInt(values[i + 2])));
        }
        boolean accepted = startBatch(sender, content.unit(values[2]), targets, edits);
        Call.clientPacketReliable(sender.con, statePacket, "A\t" + request + "\t" + accepted);
    }

    private static Batch plan(Player sender, UnitType hull, Seq<Unit> targets, Seq<Replacement> edits) {
        Batch batch = new Batch();
        if(hull == null || targets.isEmpty() || edits.isEmpty()) {
            batch.problem = "arsenal.no-edits";
            return batch;
        }
        Replacement bulk = edits.size == 1 && edits.first().bulkRemoval() ? edits.first() : null;
        if(targets.size > maxBatchUnits || (bulk == null && edits.size > hull.weapons.size)) {
            batch.problem = "arsenal.batch-too-large";
            return batch;
        }
        boolean free = sandbox();
        if(!free && !RefitEconomy.available(hull)) {
            batch.problem = "arsenal.target-unit-locked";
            return batch;
        }
        Seq<PricedEdit> changes = new Seq<>(edits.size);
        IntSet slots = new IntSet();
        for(Replacement edit : edits) {
            if(bulk != null) break;
            if(edit.slot < 0 || edit.slot >= hull.weapons.size || !slots.add(edit.slot)
                || !eligible(hull.weapons.get(edit.slot)) || edit.source == null
                || edit.weapon < 0 || edit.weapon >= edit.source.weapons.size || !eligible(edit.source.weapons.get(edit.weapon))) {
                batch.problem = "arsenal.invalid-edit";
                return batch;
            }
            if(!free) {
                if(!RefitEconomy.canMount(hull, edit.source, edit.weapon)) {
                    batch.problem = "arsenal.hull-too-light";
                    return batch;
                }
                var status = WeaponResearch.status(sender.team(), edit.source, edit.weapon);
                if(status != WeaponResearch.Status.unlocked) {
                    batch.problem = switch(status) {
                        case unitLocked -> "arsenal.unit-locked";
                        case noRecipe -> "arsenal.no-material-recipe";
                        default -> "arsenal.weapon-locked";
                    };
                    return batch;
                }
            }
            changes.add(new PricedEdit(edit, hull, free));
        }

        IntSet seen = new IntSet();
        for(Unit unit : targets) {
            if(!canTarget(sender, unit) || unit.type != hull || !seen.add(unit.id)) {
                batch.problem = "arsenal.invalid-target";
                return batch;
            }
            Seq<Change> pending = new Seq<>();
            float work = 0f;
            int removedPlacements = 0;
            if(bulk != null) {
                for(int i = 0; i < hull.weapons.size; i++) {
                    if(!isRemovableSlot(unit, i) || isEmptyMount(unit.mounts[i].weapon)) continue;
                    if(bulk.slot == stripAll || sameWeapon(unit.mounts[i].weapon, hull.weapons.get(i))) {
                        pending.add(new Change(i, "", removedWeapon));
                    }
                }
                if(bulk.slot == stripAll && unit.mounts.length > hull.weapons.size) {
                    removedPlacements = unit.mounts.length - hull.weapons.size;
                    pending.add(new Change(stripAll, "", removedWeapon));
                }
            }
            for(PricedEdit edit : changes) {
                if(!isSlot(unit, edit.change.slot)) {
                    batch.problem = "arsenal.invalid-edit";
                    return batch;
                }
                if(!sameWeapon(unit.mounts[edit.change.slot].weapon, edit.weapon)) {
                    pending.add(edit.change);
                    work += edit.work;
                }
            }
            if(pending.isEmpty()) continue;
            if(jobs.containsKey(unit.id)) {
                batch.problem = "arsenal.target-busy";
                return batch;
            }
            float duration = free ? 0f : RefitEconomy.installTime(work, unit.team);
            Job job = new Job(unit.id, hull.name, pending, unit.x, unit.y, duration, duration);
            if(!free && bulk == null) {
                var core = unit.closestCore();
                if(core == null) {
                    batch.problem = "arsenal.no-core";
                    return batch;
                }
                ItemSeq bill = batch.bills.get(core.items, ItemSeq::new);
                ItemSeq unitBill = new ItemSeq();
                for(PricedEdit edit : changes) {
                    if(sameWeapon(unit.mounts[edit.change.slot].weapon, edit.weapon)) continue;
                    for(ItemStack item : edit.cost) {
                        if(batch.total.get(item.item) > Integer.MAX_VALUE - item.amount) {
                            batch.problem = "arsenal.batch-too-large";
                            return batch;
                        }
                        bill.add(item);
                        unitBill.add(item);
                        batch.total.add(item);
                    }
                }
                job.corePosition = core.pos();
                job.paid = unitBill.toArray();
            }
            batch.jobs.add(job);
            batch.mounts += pending.size + (removedPlacements == 0 ? 0 : removedPlacements - 1);
            batch.duration = Math.max(batch.duration, duration);
        }
        if(batch.jobs.isEmpty()) batch.problem = bulk == null ? "arsenal.same-weapon" : "arsenal.nothing-to-strip";
        for(var entry : batch.bills) {
            if(!entry.key.has(entry.value)) {
                batch.problem = "arsenal.insufficient";
                break;
            }
        }
        return batch;
    }

    private static boolean startBatch(Player sender, UnitType hull, Seq<Unit> targets, Seq<Replacement> edits) {
        if(net.client() || sender == null || !state.isGame()) return false;
        Batch batch = plan(sender, hull, targets, edits);
        if(batch.problem != null) {
            reject(sender, batch.problem);
            return false;
        }
        if(net.server() && targets.contains(unit -> unit != sender.unit())
            && !netServer.admins.allowAction(sender, ActionType.commandUnits, event -> event.unitIDs = targets.mapInt(unit -> unit.id).toArray())) {
            reject(sender, "arsenal.command-denied");
            return false;
        }
        boolean free = sandbox();
        int order = free ? 0 : ++nextOrder;
        for(var entry : batch.bills) entry.key.remove(entry.value);
        for(Job job : batch.jobs) {
            Unit unit = Groups.unit.getByID(job.unit);
            if(free) {
                for(Change change : job.changes) remember(unit, change);
                continue;
            }
            job.order = order;
            job.team = sender.team().id;
            job.owner = sender.uuid();
            jobs.put(unit.id, job);
            lock(unit, job);
            if(net.server()) {
                if(unit == sender.unit() && sender.con != null) Call.setPosition(sender.con, job.x, job.y);
                Call.clientPacketReliable(statePacket, started(job));
            }
        }
        if(!free) syncOrder(sender);
        return true;
    }

    static void reject(Player sender, String message) {
        if(sender.isLocal() && !headless) ui.showInfoToast(Core.bundle.get(message, message), 3f);
        else if(sender.con != null) Call.clientPacketReliable(sender.con, errorPacket, message);
    }

    private static boolean valid(Unit unit, Change change) {
        if(change.removed()) {
            return change.slot == stripAll ? unit.mounts.length > unit.type.weapons.size : isRemovableSlot(unit, change.slot);
        }
        if(change.placed) {
            if(change.slot < unit.type.weapons.size || change.slot > unit.mounts.length || change.slot >= 120
                || !Float.isFinite(change.x) || !Float.isFinite(change.y)
                || Math.abs(change.x) > 128f || Math.abs(change.y) > 128f) return false;
        } else if(!isSlot(unit, change.slot)) return false;
        UnitType source = content.unit(change.source);
        return source != null && change.weapon >= 0 && change.weapon < source.weapons.size && eligible(source.weapons.get(change.weapon));
    }

    public static boolean isSlot(Unit unit, int index) {
        return hasMount(unit, index) && eligible(unit.type.weapons.get(index));
    }

    public static boolean isRemovableSlot(Unit unit, int index) {
        if(!hasMount(unit, index)) return false;
        Weapon weapon = unit.type.weapons.get(index);
        return !weapon.noAttack || weapon instanceof RepairBeamWeapon;
    }

    private static boolean hasMount(Unit unit, int index) {
        return index >= 0 && index < unit.type.weapons.size && index < unit.mounts.length && unit.mounts[index] != null;
    }

    public static boolean isEmptyMount(Weapon weapon) {
        return weapon == emptyMount;
    }

    public static Weapon atSlot(Weapon source, Weapon original) {
        Weapon replacement = source.copy();
        if(flipsAtSlot(source, original) != source.flipSprite) replacement.flip();
        replacement.x = original.x;
        replacement.y = original.y;
        replacement.mirror = false;
        replacement.alternate = false;
        replacement.otherSide = -1;
        return replacement;
    }

    public static boolean flipsAtSlot(Weapon source, Weapon original) {
        // A paired mount dictates the side. A centre mount keeps the donor's orientation.
        return original.otherSide >= 0 ? original.flipSprite : source.flipSprite;
    }

    public static boolean sameWeapon(Weapon installed, Weapon source) {
        return installed.bullet == source.bullet && Objects.equals(installed.name, source.name);
    }

    private static String weaponKey(Weapon weapon) {
        // Sprite names can be shared by several guns on the same donor. Include the donor mount and side.
        return Objects.toString(weapon.name, "") + "\n" + weapon.x + "\n" + weapon.y + "\n" + weapon.flipSprite;
    }

    private static Change resolveSavedWeapon(Change change) {
        if(change.removed()) return change;
        UnitType source = content.unit(change.source);
        if(source == null) return null;

        int index = change.weapon;
        boolean atSavedIndex = index >= 0 && index < source.weapons.size && eligible(source.weapons.get(index));
        if(change.key.isEmpty()) {
            if(!atSavedIndex) return null;
        } else if(!atSavedIndex || !change.key.equals(weaponKey(source.weapons.get(index)))) {
            index = source.weapons.indexOf(weapon -> eligible(weapon) && change.key.equals(weaponKey(weapon)));
            if(index < 0) return null;
        }
        return new Change(change.slot, change.source, index, weaponKey(source.weapons.get(index)),
            change.placed, change.x, change.y, change.flipped, change.group);
    }

    private static void apply(Unit unit, Change change, Change partnerChange) {
        if(change.removed()) {
            stopMount(unit.mounts[change.slot]);
            unit.mounts[change.slot] = new WeaponMount(emptyMount);
            int partner = partnerSlot(unit, change);
            if(partner >= 0 && partner < unit.mounts.length && unit.mounts[partner] != null) setPartner(unit, partner, -1);
            return;
        }
        Weapon source = content.unit(change.source).weapons.get(change.weapon);
        Weapon replacement;
        if(change.placed) {
            replacement = source.copy();
            if(replacement.flipSprite != change.flipped) replacement.flip();
            replacement.x = change.x;
            replacement.y = change.y;
            replacement.mirror = replacement.alternate = false;
            replacement.otherSide = -1;
            if(change.slot == unit.mounts.length) unit.mounts = Arrays.copyOf(unit.mounts, change.slot + 1);
        } else {
            replacement = atSlot(source, unit.type.weapons.get(change.slot));
        }
        stopMount(unit.mounts[change.slot]);
        unit.mounts[change.slot] = replacement.mountType.get(replacement);

        if(change.placed && partnerChange == null) return;
        int partner = partnerSlot(unit, change);
        if(partner < 0 || partner >= unit.mounts.length || unit.mounts[partner] == null) return;
        WeaponMount other = unit.mounts[partner];
        UnitType donor = content.unit(change.source);
        UnitType otherDonor = partnerChange == null ? unit.type : content.unit(partnerChange.source);
        int otherIndex = partnerChange == null ? partner : partnerChange.weapon;
        boolean matching = donor == otherDonor && otherIndex >= 0 && otherIndex < donor.weapons.size
            && WeaponResearch.canonical(donor, change.weapon) == WeaponResearch.canonical(donor, otherIndex)
            && sameWeapon(other.weapon, donor.weapons.get(otherIndex));
        boolean alternate = matching && !(source instanceof RepairBeamWeapon) && source.alternate && donor.weapons.get(otherIndex).alternate
            && source.reload > 0f && source.reload == other.weapon.reload
            && replacement.flipSprite != other.weapon.flipSprite;
        if(alternate) {
            replacement.alternate = true;
            replacement.otherSide = partner;
        }
        setPartner(unit, partner, alternate ? change.slot : -1);
    }

    private static int partnerSlot(Unit unit, Change change) {
        if(change.placed) return change.slot == change.group ? change.group + 1 : change.group;
        int partner = unit.type.weapons.get(change.slot).otherSide;
        return partner >= 0 && partner < unit.type.weapons.size && partner != change.slot
            && unit.type.weapons.get(partner).otherSide == change.slot ? partner : -1;
    }

    private static Change findPartner(Unit unit, Change change, Seq<Change> loadout) {
        int slot = partnerSlot(unit, change);
        return loadout.find(other -> other.slot == slot && other.placed == change.placed
            && (!change.placed || other.group == change.group));
    }

    private static Change findSnapshotPartner(Unit unit, Change change, Seq<Snapshot> loadout) {
        int slot = partnerSlot(unit, change);
        Snapshot partner = loadout.find(other -> other.hull.equals(unit.type.name)
            && other.change.slot == slot && other.change.placed == change.placed
            && (!change.placed || other.change.group == change.group));
        return partner == null ? null : partner.change;
    }

    private static void setPartner(Unit unit, int slot, int partner) {
        WeaponMount mount = unit.mounts[slot];
        boolean alternate = partner >= 0;
        if(mount.weapon.alternate == alternate && (!alternate || mount.weapon.otherSide == partner)) {
            if(alternate) mount.side = false;
            return;
        }
        Weapon weapon = mount.weapon.copy();
        weapon.alternate = alternate;
        weapon.otherSide = partner;
        WeaponMount next = weapon.mountType.get(weapon);
        next.reload = mount.reload;
        next.rotation = mount.rotation;
        next.recoil = mount.recoil;
        next.recoils = mount.recoils;
        next.targetRotation = mount.targetRotation;
        next.heat = mount.heat;
        next.warmup = mount.warmup;
        next.aimX = mount.aimX;
        next.aimY = mount.aimY;
        next.totalShots = mount.totalShots;
        next.barrelCounter = mount.barrelCounter;
        next.lastLength = mount.lastLength;
        next.target = mount.target;
        next.retarget = mount.retarget;
        next.allowShootEffects = mount.allowShootEffects;
        next.bullet = mount.bullet;
        next.sound = mount.sound;
        unit.mounts[slot] = next;
    }

    private static void remember(Unit unit, Change change) {
        var changes = loadouts.get(unit.id, Seq::new);
        if(change.removed() && change.slot == stripAll) {
            clearPlacements(unit, changes, unit.type.weapons.size);
            return;
        }
        apply(unit, change, findPartner(unit, change, changes));
        changes.removeAll(previous -> previous.slot == change.slot);
        changes.add(change);
        changes.sort((a, b) -> Integer.compare(a.slot, b.slot));
        synchronizedMounts.put(unit.id, unit.mounts);
        if(net.server()) Call.clientPacketReliable(statePacket, completed(unit.id, unit.type.name, change));
    }

    private static void clearPlacements(Unit unit, Seq<Change> changes, int from) {
        changes.removeAll(change -> change.placed && change.slot >= from);
        truncate(unit, from);
        if(net.server()) Call.clientPacketReliable(statePacket, "U\t" + unit.id + "\t" + unit.type.name + "\t" + from);
    }

    private static void lock(Unit unit, Job job) {
        if(Float.isNaN(job.x)) {
            job.x = unit.x;
            job.y = unit.y;
        }
        unit.apply(refitting, Math.max(12f, Time.delta + 2f));
        unit.set(job.x, job.y);
        unit.vel.setZero();
        unit.isShooting = false;
        unit.controlWeapons(false, false);
        for(WeaponMount mount : unit.mounts) {
            if(mount.weapon.continuous && mount.bullet != null && mount.bullet.owner == unit) {
                mount.bullet.remove();
                mount.bullet = null;
            }
        }
    }

    private static void beforeUpdate() {
        restoreMounts();
        for(Job job : jobs.values()) {
            Unit unit = Groups.unit.getByID(job.unit);
            if(unit != null && unit.type.name.equals(job.hull) && (!net.client() || unit.isLocal())) lock(unit, job);
        }
    }

    private static void afterUpdate() {
        restoreMounts();
        if(!net.client()) {
            var iterator = loadouts.iterator();
            while(iterator.hasNext()) {
                var entry = iterator.next();
                if(Groups.unit.getByID(entry.key) == null) {
                    if(net.server()) Call.clientPacketReliable(statePacket, "R\t" + entry.key);
                    iterator.remove();
                    synchronizedMounts.remove(entry.key);
                }
            }
            var refunds = pendingRefunds.iterator();
            while(refunds.hasNext()) {
                var entry = refunds.next();
                CoreBuild core = Team.get(entry.key).core();
                if(core == null) continue;
                core.items.add(entry.value);
                refunds.remove();
            }
        }

        boolean ordersChanged = false;
        var iterator = jobs.iterator();
        while(iterator.hasNext()) {
            var entry = iterator.next();
            Job job = entry.value;
            Unit unit = Groups.unit.getByID(job.unit);
            if(net.client()) {
                job.remaining = Math.max(0f, job.remaining - Time.delta);
                if(unit != null && unit.type.name.equals(job.hull) && unit.isLocal()) lock(unit, job);
                continue;
            }
            if(unit == null || !unit.isValid() || !unit.type.name.equals(job.hull)
                || (job.order != 0 && unit.team.id != job.team)
                || job.changes.contains(change -> !valid(unit, change))) {
                stopJob(job, unit);
            } else {
                lock(unit, job);
                job.remaining -= Time.delta;
                if(job.remaining > 0f) continue;
                for(Change change : job.changes) remember(unit, change);
                unit.unapply(refitting);
                if(net.server()) Call.clientPacketReliable(statePacket, "F\t" + job.unit);
                if(!headless) effects.finished(unit);
            }
            iterator.remove();
            ordersChanged |= job.order != 0;
        }
        if(ordersChanged && net.server()) Groups.player.each(Refit::syncOrder);
    }

    private static void restoreMounts() {
        if(net.client()) {
            for(var entry : snapshots) restoreClientMounts(entry.key, Groups.unit.getByID(entry.key), entry.value);
            return;
        }
        for(var entry : loadouts) {
            Unit unit = Groups.unit.getByID(entry.key);
            if(unit == null || synchronizedMounts.get(entry.key) == unit.mounts) continue;
            WeaponMount[] previous = synchronizedMounts.get(entry.key);
            if(previous != null) {
                unit.mounts = previous;
            } else {
                for(Change change : entry.value) if(valid(unit, change)) apply(unit, change, findPartner(unit, change, entry.value));
            }
            synchronizedMounts.put(entry.key, unit.mounts);
        }
    }

    private static void restoreClientMounts(int id, Unit unit, Seq<Snapshot> changes) {
        if(unit == null) {
            synchronizedUnits.remove(id);
            synchronizedMounts.remove(id);
            return;
        }
        Unit previousUnit = synchronizedUnits.get(id);
        WeaponMount[] previousMounts = synchronizedMounts.get(id);
        if(previousUnit == unit && previousMounts == unit.mounts) return;
        if(previousUnit == unit && previousMounts != null && !changes.isEmpty()
            && unit.type.name.equals(changes.first().hull)) {
            unit.mounts = previousMounts;
        } else {
            for(Snapshot snapshot : changes) {
                if(unit.type.name.equals(snapshot.hull) && valid(unit, snapshot.change)) {
                    apply(unit, snapshot.change, findSnapshotPartner(unit, snapshot.change, changes));
                }
            }
        }
        synchronizedUnits.put(id, unit);
        synchronizedMounts.put(id, unit.mounts);
    }

    private static void draw() {
        if(player == null) return;
        float previousLayer = effects.begin();
        for(Job job : jobs.values()) {
            Unit unit = Groups.unit.getByID(job.unit);
            if(unit == null || !unit.type.name.equals(job.hull) || unit.inFogTo(player.team())) continue;
            effects.drawProgress(unit, progress(unit));
        }
        effects.end(previousLayer);
    }

    private static String started(Job job) {
        return "S\t" + job.unit + "\t" + job.hull + "\t" + Math.max(1, (int)job.remaining)
            + "\t" + job.x + "\t" + job.y + "\t" + job.duration;
    }

    private static String completed(int id, String hull, Change change) {
        return "D\t" + id + "\t" + hull + "\t" + fields(change);
    }

    private static String fields(Change change) {
        return change.slot + "\t" + change.source + "\t" + change.weapon + "\t" + change.placed + "\t"
            + change.x + "\t" + change.y + "\t" + change.flipped + "\t" + change.group;
    }

    private static Change parseChange(String[] values, int start) {
        return new Change(Integer.parseInt(values[start]), values[start + 1], Integer.parseInt(values[start + 2]), "",
            Boolean.parseBoolean(values[start + 3]), Float.parseFloat(values[start + 4]), Float.parseFloat(values[start + 5]),
            Boolean.parseBoolean(values[start + 6]), Integer.parseInt(values[start + 7]));
    }

    private static String[] packetFields(String message) {
        return message.length() <= 2048 ? message.split("\t", -1) : new String[0];
    }

    private static void receive(String message) {
        if(!net.client()) return;
        String[] values = packetFields(message);
        if(values.length < 2) return;
        try {
            int id = Integer.parseInt(values[1]);
            Unit unit = Groups.unit.getByID(id);
            switch(values[0]) {
                case "C" -> {
                    if(values.length == 2) clientOrder = id;
                }
                case "A" -> {
                    if(values.length != 3) return;
                    Boolc result = pendingBatches.remove(id);
                    if(result != null) result.get(Boolean.parseBoolean(values[2]));
                }
                case "S" -> {
                    if(values.length != 7) return;
                    float x = Float.parseFloat(values[4]), y = Float.parseFloat(values[5]);
                    float duration = Float.parseFloat(values[6]);
                    if(!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(duration) || duration <= 0f) return;
                    jobs.put(id, new Job(id, values[2], null, x, y, duration, Integer.parseInt(values[3])));
                }
                case "D" -> {
                    if(values.length != 11) return;
                    Change change = parseChange(values, 3);
                    if(change.slot < 0) return;
                    var changes = snapshots.get(id, Seq::new);
                    restoreClientMounts(id, unit, changes);
                    changes.removeAll(snapshot -> snapshot.change.slot == change.slot);
                    changes.add(new Snapshot(values[2], change));
                    changes.sort((a, b) -> Integer.compare(a.change.slot, b.change.slot));
                    if(unit != null && synchronizedUnits.get(id) == unit && unit.type.name.equals(values[2]) && valid(unit, change)) {
                        apply(unit, change, findSnapshotPartner(unit, change, changes));
                        synchronizedMounts.put(id, unit.mounts);
                    }
                }
                case "U" -> {
                    if(values.length != 4) return;
                    int length = Integer.parseInt(values[3]);
                    var changes = snapshots.get(id);
                    if(changes != null) {
                        restoreClientMounts(id, unit, changes);
                        changes.removeAll(snapshot -> snapshot.hull.equals(values[2]) && snapshot.change.placed && snapshot.change.slot >= length);
                        if(unit != null && unit.type.name.equals(values[2])) truncate(unit, length);
                        if(changes.isEmpty()) {
                            snapshots.remove(id);
                            synchronizedUnits.remove(id);
                            synchronizedMounts.remove(id);
                        }
                    }
                }
                case "F" -> finishClientJob(id, unit, true);
                case "X" -> finishClientJob(id, unit, false);
                case "R" -> {
                    snapshots.remove(id);
                    synchronizedUnits.remove(id);
                    synchronizedMounts.remove(id);
                }
            }
        } catch(NumberFormatException ignored) {
            // Ignore malformed snapshots.
        }
    }

    private static void finishClientJob(int id, Unit unit, boolean installed) {
        Job job = jobs.remove(id);
        if(unit != null && job != null) {
            unit.unapply(refitting);
            if(installed) effects.finished(unit);
        }
    }

    private static void writeLoadoutBackup(DataOutput out) throws IOException {
        out.writeInt(backupVersionWithWeaponKeys);
        for(var entry : loadouts) {
            Unit unit = Groups.unit.getByID(entry.key);
            if(unit == null || !unit.isValid() || entry.value.isEmpty()) continue;
            out.writeInt(unit.id);
            out.writeUTF(unit.type.name);
            out.writeByte(unit.team.id);
            out.writeInt(entry.value.size);
            for(Change change : entry.value) writeChange(out, change);
        }
        out.writeInt(-1);
    }

    private static void readLoadoutBackup(DataInputStream in) throws IOException {
        var restored = new IntMap<Seq<Change>>();
        int unitId = in.readInt();
        boolean hasWeaponKeys = unitId == backupVersionWithWeaponKeys;
        if(hasWeaponKeys) unitId = in.readInt();
        while(unitId != -1) {
            Unit unit = Groups.unit.getByID(unitId);
            String hull = in.readUTF();
            int team = in.readUnsignedByte();
            int slots = in.readInt();
            if(slots < 0 || slots > 65536) throw new IOException("Invalid loadout size");
            boolean matches = unit != null && !unit.dead && unit.type.name.equals(hull) && unit.team.id == team;
            for(int slot = 0; slot < slots; slot++) {
                Change change = readChange(in, true, hasWeaponKeys);
                if(matches) restored.get(unitId, Seq::new).add(change);
            }
            unitId = in.readInt();
        }
        if(in.read() != -1) throw new IOException("Unexpected data after loadouts");

        for(var entry : restored) {
            Unit unit = Groups.unit.getByID(entry.key);
            restoreLoadout(unit, entry.value);
        }
    }

    private static void restoreLoadout(Unit unit, Seq<Change> saved) {
        if(unit == null) return;
        var changes = new Seq<Change>();
        var placementGroups = new IntIntMap();
        int stockMounts = unit.type.weapons.size;
        for(Change entry : saved) {
            Change change = resolveSavedWeapon(entry);
            // The game has already initialized stock mounts, so skipping a missing replacement restores the stock gun.
            if(change == null || change.slot < 0) continue;
            if(change.placed) {
                if(change.slot < stockMounts || change.group < stockMounts || change.group > change.slot
                    || change.slot - change.group > 1 || change.slot >= 120) continue;
                int slot = unit.mounts.length;
                int group = placementGroups.get(change.group, slot);
                change = change.withPlacement(slot, group);
                if(!valid(unit, change)) continue;
                placementGroups.put(entry.group, group);
            } else if(!valid(unit, change)) continue;
            apply(unit, change, findPartner(unit, change, changes));
            changes.add(change);
        }
        if(changes.any()) {
            loadouts.put(unit.id, changes);
            synchronizedMounts.put(unit.id, unit.mounts);
        }
    }

    private static void registerSaveChunk() {
        SaveVersion.addCustomChunk("unit-arsenal-refits-v1", new CustomChunk() {
            @Override
            public boolean writeNet() {
                return false;
            }

            @Override
            public boolean shouldWrite() {
                return !net.client() && (loadouts.size > 0 || jobs.size > 0 || pendingRefunds.size > 0);
            }

            @Override
            public void write(DataOutput out) throws IOException {
                // The vanilla marker section has already been written.
                LoadoutBackup.remove();
                out.writeInt(saveVersionWithWeaponKeys);
                out.writeInt(loadouts.size);
                for(var entry : loadouts) {
                    out.writeInt(entry.key);
                    out.writeInt(entry.value.size);
                    for(Change change : entry.value) writeChange(out, change);
                }
                out.writeInt(jobs.size);
                for(Job job : jobs.values()) {
                    out.writeInt(job.unit);
                    out.writeInt(job.changes.size);
                    for(Change change : job.changes) writeChange(out, change);
                    out.writeFloat(job.remaining);
                    out.writeFloat(job.duration);
                    out.writeInt(job.order);
                    out.writeUTF(job.owner);
                    out.writeInt(job.team);
                    out.writeInt(job.corePosition);
                    writeItems(out, job.paid);
                }
                out.writeInt(pendingRefunds.size);
                for(var entry : pendingRefunds) {
                    out.writeInt(entry.key);
                    writeItems(out, entry.value.toArray());
                }
            }

            @Override
            public void read(DataInput in) throws IOException {
                int marker = in.readInt();
                boolean hasWeaponKeys = marker == saveVersionWithWeaponKeys;
                boolean variableTime = hasWeaponKeys || marker == -5;
                boolean cancelable = variableTime || marker == -4;
                boolean batched = cancelable || marker == -3;
                boolean placements = batched || marker == -2;
                int count = placements ? in.readInt() : marker;
                for(int i = 0; i < count; i++) {
                    Unit unit = Groups.unit.getByID(in.readInt());
                    int slots = in.readInt();
                    Seq<Change> saved = new Seq<>();
                    for(int j = 0; j < slots; j++) {
                        saved.add(readChange(in, placements, hasWeaponKeys));
                    }
                    restoreLoadout(unit, saved);
                }
                int active = in.readInt();
                for(int i = 0; i < active; i++) {
                    Unit unit = Groups.unit.getByID(in.readInt());
                    int slots = batched ? in.readInt() : 1;
                    Seq<Change> changes = new Seq<>();
                    for(int j = 0; j < slots; j++) {
                        Change change = resolveSavedWeapon(readChange(in, placements, hasWeaponKeys));
                        if(unit != null && change != null && !change.placed && valid(unit, change)) changes.add(change);
                    }
                    float remaining = in.readFloat();
                    float duration = variableTime ? in.readFloat() : legacyDuration;
                    var job = new Job(unit == null ? -1 : unit.id, unit == null ? "" : unit.type.name, changes,
                        unit == null ? 0f : unit.x, unit == null ? 0f : unit.y, duration, remaining);
                    if(cancelable) {
                        job.order = in.readInt();
                        job.owner = in.readUTF();
                        job.team = in.readInt();
                        job.corePosition = in.readInt();
                        job.paid = readItems(in);
                        nextOrder = Math.max(nextOrder, job.order);
                    }
                    if(unit != null && changes.any() && changes.size == slots && Float.isFinite(duration)
                        && remaining > 0f && remaining <= duration) {
                        jobs.put(unit.id, job);
                    } else if(job.paid.length > 0) {
                        pendingRefunds.get(job.team, ItemSeq::new).add(job.paid);
                    }
                }
                if(cancelable) {
                    int refunds = in.readInt();
                    for(int i = 0; i < refunds; i++) pendingRefunds.get(in.readInt(), ItemSeq::new).add(readItems(in));
                }
                readRefitChunk = true;
            }
        });
    }

    private static void writeItems(DataOutput out, ItemStack[] items) throws IOException {
        out.writeInt(items.length);
        for(ItemStack stack : items) {
            out.writeUTF(stack.item.name);
            out.writeInt(stack.amount);
        }
    }

    private static ItemStack[] readItems(DataInput in) throws IOException {
        int count = in.readInt();
        Seq<ItemStack> items = new Seq<>();
        for(int i = 0; i < count; i++) {
            var item = content.item(in.readUTF());
            int amount = in.readInt();
            if(item != null && amount > 0) items.add(new ItemStack(item, amount));
        }
        return items.toArray(ItemStack.class);
    }

    private static void writeChange(DataOutput out, Change change) throws IOException {
        out.writeInt(change.slot);
        out.writeUTF(change.source);
        out.writeInt(change.weapon);
        out.writeBoolean(change.placed);
        out.writeFloat(change.x);
        out.writeFloat(change.y);
        out.writeBoolean(change.flipped);
        out.writeInt(change.group);
        out.writeUTF(change.key);
    }

    private static Change readChange(DataInput in, boolean placements, boolean hasWeaponKeys) throws IOException {
        int slot = in.readInt();
        String source = in.readUTF();
        int weapon = in.readInt();
        if(!placements) return new Change(slot, source, weapon);
        boolean placed = in.readBoolean();
        float x = in.readFloat(), y = in.readFloat();
        boolean flipped = in.readBoolean();
        int group = in.readInt();
        return new Change(slot, source, weapon, hasWeaponKeys ? in.readUTF() : "", placed, x, y, flipped, group);
    }
}
