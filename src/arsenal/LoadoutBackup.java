package arsenal;

import arc.Core;
import arc.util.Log;
import arc.util.serialization.Base64Coder;
import mindustry.game.MapObjectives.TextMarker;
import mindustry.io.SaveFileReader.IORunner;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static mindustry.Vars.state;

/** Keeps completed loadouts in a vanilla save section that survives saving without the mod. */
final class LoadoutBackup {
    private static final String prefix = "unit-arsenal:loadouts:1:";
    private static final int firstId = -1621040000, lastId = firstId + 31;

    private LoadoutBackup() {}

    static void write(IORunner<DataOutputStream> writeLoadouts) {
        var markers = state.markers;
        remove();
        int id = firstId;
        while(id <= lastId && markers.has(id)) id++;
        if(id > lastId) {
            Log.warn("Unit Arsenal could not reserve a marker for the loadout backup.");
            return;
        }
        try {
            var buffer = new ByteArrayOutputStream();
            try(var out = new DataOutputStream(new GZIPOutputStream(buffer))) {
                writeLoadouts.accept(out);
            }
            var marker = new TextMarker();
            marker.world = marker.minimap = marker.light = -1;
            marker.fontSize = 0f;
            marker.text = prefix + new String(Base64Coder.encode(buffer.toByteArray()));
            markers.add(id, marker);
            int markerId = id;
            // Clean up even if the save aborts before writing the mod's custom section.
            Core.app.post(() -> {
                if(markers.get(markerId) == marker) markers.remove(markerId);
            });
        } catch(IOException error) {
            Log.warn("Unit Arsenal could not write the loadout backup: @", error.getMessage());
        }
    }

    static void read(IORunner<DataInputStream> readLoadouts) {
        for(int id = firstId; id <= lastId; id++) {
            TextMarker marker = get(id);
            if(marker == null) continue;
            state.markers.remove(id);
            try {
                byte[] compressed = Base64Coder.decode(marker.text.substring(prefix.length()));
                try(var in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(compressed)))) {
                    readLoadouts.accept(in);
                }
            } catch(IOException | IllegalArgumentException error) {
                Log.warn("Unit Arsenal could not read the loadout backup: @", error.getMessage());
            }
        }
    }

    static void remove() {
        for(int id = firstId; id <= lastId; id++) {
            if(get(id) != null) state.markers.remove(id);
        }
    }

    private static TextMarker get(int id) {
        if(state.markers.get(id) instanceof TextMarker marker && marker.text != null && marker.text.startsWith(prefix)) {
            return marker;
        }
        return null;
    }
}
