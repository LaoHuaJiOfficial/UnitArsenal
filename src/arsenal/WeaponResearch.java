package arsenal;

import arc.Events;
import arc.math.Mathf;
import arc.struct.IntMap;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.game.EventType.*;
import mindustry.game.Team;
import mindustry.gen.Call;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.io.SaveFileReader.CustomChunk;
import mindustry.io.SaveVersion;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

import static mindustry.Vars.*;

/** Per-world weapon licenses and active purchases, with the server as their authority. */
public final class WeaponResearch {
    private static final String requestPacket = "unit-arsenal-buy-weapon-v1";
    private static final String statePacket = "unit-arsenal-weapon-research-v1";
    private static final IntMap<ObjectMap<UnitType, IntMap<Research>>> licenses = new IntMap<>();
    private static final Seq<Research> active = new Seq<>();
    private static final ObjectMap<Player, Team> synchronizedTeam = new ObjectMap<>();
    private static float syncDelay;

    public enum Status { unitLocked, noRecipe, locked, researching, unlocked }

    private WeaponResearch() {}

    public static void init() {
        netServer.addPacketHandler(requestPacket, (sender, message) -> {
            if(message.length() > 1024) return;
            int split = message.indexOf('\t');
            if(split < 0) return;
            try {
                purchase(sender, content.unit(message.substring(0, split)), Integer.parseInt(message.substring(split + 1)));
            } catch(NumberFormatException ignored) {
                // Ignore malformed purchase requests.
            }
        });
        if(!headless) netClient.addPacketHandler(statePacket, WeaponResearch::receive);
        Events.run(Trigger.afterGameUpdate, WeaponResearch::update);
        Events.on(WorldLoadBeginEvent.class, event -> clear());
        Events.on(ResetEvent.class, event -> clear());
        Events.on(PlayerConnectionConfirmed.class, event -> sendTeam(event.player));
        Events.on(PlayerLeave.class, event -> synchronizedTeam.remove(event.player));
        registerSaveChunk();
    }

    private static void clear() {
        licenses.clear();
        active.clear();
        synchronizedTeam.clear();
        syncDelay = 0f;
    }

    public static Status status(Team team, UnitType type, int weapon) {
        if(Refit.sandbox()) return Status.unlocked;
        if(!RefitEconomy.available(type)) return Status.unitLocked;
        if(RefitEconomy.productionMaterials(type).length == 0) return Status.noRecipe;
        Research research = lookup(team, type, weapon);
        if(research == null) return Status.locked;
        return research.done ? Status.unlocked : Status.researching;
    }

    public static float progress(Team team, UnitType type, int weapon) {
        Research research = lookup(team, type, weapon);
        if(research == null) return 0f;
        return research.done ? 1f : Math.min(0.99f, Mathf.clamp(1f - research.remaining / research.duration));
    }

    public static float remaining(Team team, UnitType type, int weapon) {
        Research research = lookup(team, type, weapon);
        return research == null ? RefitEconomy.researchTime(type, team) : research.remaining;
    }

    public static CoreBuild paymentCore(Player sender) {
        var core = sender.unit() == null ? sender.team().core() : sender.unit().closestCore();
        return core != null && core.team == sender.team() ? core : null;
    }

    public static void request(UnitType type, int weapon) {
        if(net.client()) Call.serverPacketReliable(requestPacket, type.name + "\t" + weapon);
        else purchase(player, type, weapon);
    }

    private static void purchase(Player sender, UnitType type, int weapon) {
        if(sender == null || !state.isGame() || net.client() || Refit.sandbox() || !valid(type, weapon)) return;
        Team team = sender.team();
        Status status = status(team, type, weapon);
        if(status == Status.unitLocked || status == Status.noRecipe) {
            Refit.reject(sender, status == Status.noRecipe ? "arsenal.no-material-recipe" : "arsenal.unit-locked");
            return;
        }
        if(status != Status.locked) return;
        var core = paymentCore(sender);
        if(core == null) {
            Refit.reject(sender, "arsenal.no-core");
            return;
        }
        var cost = RefitEconomy.researchCost(type, weapon);
        if(!core.items.has(cost)) {
            Refit.reject(sender, "arsenal.research-insufficient");
            return;
        }
        float duration = RefitEconomy.researchTime(type, team);
        core.items.remove(cost);
        var research = new Research(team, type, canonical(type, weapon), duration, duration, false);
        store(research);
        broadcast(research);
    }

    private static boolean valid(UnitType type, int index) {
        return type != null && !type.isHidden() && index >= 0 && index < type.weapons.size && Refit.eligible(type.weapons.get(index));
    }

    public static int canonical(UnitType type, int index) {
        if(!valid(type, index)) return index;
        Weapon weapon = type.weapons.get(index);
        int partner = weapon.otherSide;
        return partner >= 0 && partner < index && valid(type, partner)
            && type.weapons.get(partner).otherSide == index ? partner : index;
    }

    private static Research lookup(Team team, UnitType type, int weapon) {
        var byUnit = licenses.get(team.id);
        var byWeapon = byUnit == null ? null : byUnit.get(type);
        return byWeapon == null ? null : byWeapon.get(canonical(type, weapon));
    }

    private static void store(Research research) {
        var records = licenses.get(research.team.id, ObjectMap::new).get(research.type, IntMap::new);
        Research previous = records.put(research.weapon, research);
        if(previous != null) active.remove(previous, true);
        if(!research.done) active.add(research);
    }

    private static void update() {
        boolean authoritative = !net.client();
        for(int i = active.size - 1; i >= 0; i--) {
            Research research = active.get(i);
            research.remaining = Math.max(0f, research.remaining - Time.delta);
            if(research.remaining > 0f) continue;
            active.remove(i);
            if(authoritative) {
                research.done = true;
                broadcast(research);
            }
        }
        if(net.server() && (syncDelay -= Time.delta) <= 0f) {
            syncDelay = RefitEconomy.ticksPerSecond;
            Groups.player.each(member -> {
                if(member.con != null && synchronizedTeam.get(member) != member.team()) sendTeam(member);
            });
        }
    }

    private static void sendTeam(Player member) {
        if(!net.server() || member.con == null) return;
        Team team = member.team();
        synchronizedTeam.put(member, team);
        var records = licenses.get(team.id);
        if(records == null) return;
        for(var unit : records.values()) {
            for(Research research : unit.values()) Call.clientPacketReliable(member.con, statePacket, message(research));
        }
    }

    private static void broadcast(Research research) {
        if(!net.server()) return;
        String packet = message(research);
        Groups.player.each(member -> {
            if(member.con != null && member.team() == research.team) Call.clientPacketReliable(member.con, statePacket, packet);
        });
    }

    private static String message(Research research) {
        return research.team.id + "\t" + research.type.name + "\t" + research.weapon + "\t"
            + research.duration + "\t" + research.remaining + "\t" + research.done;
    }

    private static void receive(String message) {
        if(!net.client() || message.length() > 1024) return;
        String[] parts = message.split("\t", -1);
        if(parts.length != 6) return;
        try {
            restore(Integer.parseInt(parts[0]), content.unit(parts[1]), Integer.parseInt(parts[2]),
                Float.parseFloat(parts[3]), Float.parseFloat(parts[4]), Boolean.parseBoolean(parts[5]));
        } catch(NumberFormatException ignored) {
            // Ignore malformed snapshots.
        }
    }

    private static void restore(int team, UnitType type, int weapon, float duration, float remaining, boolean done) {
        if(team < 0 || team >= Team.all.length || !valid(type, weapon) || !Float.isFinite(duration)
            || duration <= 0f || !Float.isFinite(remaining) || remaining < 0f || remaining > duration) return;
        store(new Research(Team.get(team), type, canonical(type, weapon), duration, remaining, done));
    }

    private static void registerSaveChunk() {
        SaveVersion.addCustomChunk("unit-arsenal-weapon-research-v1", new CustomChunk() {
            @Override
            public boolean writeNet() {
                return false;
            }

            @Override
            public boolean shouldWrite() {
                return !net.client() && !licenses.isEmpty();
            }

            @Override
            public void write(DataOutput out) throws IOException {
                out.writeInt(licenses.size);
                for(var team : licenses) {
                    out.writeInt(team.key);
                    out.writeInt(team.value.size);
                    for(var unit : team.value) {
                        out.writeUTF(unit.key.name);
                        out.writeInt(unit.value.size);
                        for(Research research : unit.value.values()) {
                            out.writeInt(research.weapon);
                            out.writeFloat(research.duration);
                            out.writeFloat(research.remaining);
                            out.writeBoolean(research.done);
                        }
                    }
                }
            }

            @Override
            public void read(DataInput in) throws IOException {
                int teams = in.readInt();
                for(int i = 0; i < teams; i++) {
                    int team = in.readInt(), types = in.readInt();
                    for(int j = 0; j < types; j++) {
                        UnitType type = content.unit(in.readUTF());
                        int weapons = in.readInt();
                        for(int k = 0; k < weapons; k++) {
                            restore(team, type, in.readInt(), in.readFloat(), in.readFloat(), in.readBoolean());
                        }
                    }
                }
            }
        });
    }

    private static final class Research {
        final Team team;
        final UnitType type;
        final int weapon;
        final float duration;
        float remaining;
        boolean done;

        Research(Team team, UnitType type, int weapon, float duration, float remaining, boolean done) {
            this.team = team;
            this.type = type;
            this.weapon = weapon;
            this.duration = duration;
            this.remaining = remaining;
            this.done = done;
        }
    }
}
