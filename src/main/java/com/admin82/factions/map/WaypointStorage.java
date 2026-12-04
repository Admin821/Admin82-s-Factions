package com.admin82.factions.map;

import java.io.*;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

public class WaypointStorage {
    private static final int MAGIC = 0x46575054; // "FWPT"
    private static final byte VERSION = 1;
    private static final int DEFLATE_LEVEL = Deflater.BEST_SPEED;

    private final Path dimensionDir;

    public WaypointStorage(Path dimensionDir) {
        this.dimensionDir = dimensionDir;
    }

    public Path waypointFile() {
        return dimensionDir.resolve("waypoints.fwpt");
    }

    /**
     * Convenience overload that overwrites waypoints with only the provided waypoints.
     */
    public void saveWaypoints(Map<String, WaypointManager.Waypoint> entries) throws IOException {
        saveWaypoints(entries, false);
    }

    /**
     * Builds the provided Waypoints into WaypointRecords and atomically writes them to a file.
     *
     * @param entries       map of id -> Waypoint snapshot
     * @param mergeExisting if true, loads existing entries from the waypoint file first
     *                      and overlays the incoming waypoints so subsets are preserved
     */
    public void saveWaypoints(Map<String, WaypointManager.Waypoint> entries, boolean mergeExisting) throws IOException {
        //if (entries.isEmpty()) {
        //    return;  allow empty waypoint list if all are removed
        //}

        Files.createDirectories(dimensionDir);


        Map<String, WaypointRecord> incoming = new HashMap<>();

        for(Map.Entry<String, WaypointManager.Waypoint> waypoint : entries.entrySet()){
            incoming.put(waypoint.getKey(), WaypointRecord.fromWaypoint(waypoint.getValue()));
        }

        java.util.Map<String, WaypointRecord> merged;
        if (mergeExisting) {
            merged = loadWaypoints();
            merged.putAll(incoming);
        } else {
            merged = incoming;
        }

        writeWaypointsAtomic(new ArrayList<>(merged.values()));

    }

    /**
     * Loads all Waypoints stored in a single Dimension file.
     * Returns an empty map if the region file does not exist yet.
     */
    public Map<String, WaypointRecord> loadWaypoints() throws IOException {
        Path target = waypointFile();
        ConcurrentHashMap<String, WaypointRecord> loaded = new ConcurrentHashMap<>();
        if (!Files.exists(target)) {
            return loaded;
        }

        try (InputStream rawIn = new BufferedInputStream(Files.newInputStream(target));
             InflaterInputStream infIn = new InflaterInputStream(rawIn);
             DataInputStream in = new DataInputStream(infIn)) {

            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("Invalid FWPT magic in " + target + ": 0x" + Integer.toHexString(magic));
            }

            byte version = in.readByte();
            if (version != VERSION) {
                throw new IOException("Unsupported FWPT version " + version + " in " + target);
            }

            int waypointCount = in.readUnsignedShort();
            for (int i = 0; i < waypointCount; i++) {

                String id = in.readUTF();
                String name = in.readUTF();
                char displayLetter = in.readChar();
                int argbColor = in.readInt();
                int x = in.readInt();
                int y = in.readInt();
                int z = in.readInt();
                int maxVisibilityRange = in.readInt();


                loaded.put(id, new WaypointRecord(id, name, displayLetter, argbColor, x, y, z, maxVisibilityRange));
            }
        } catch (EOFException eof) {
            throw new IOException("Truncated FWPT region file: " + target, eof);
        }

        return loaded;
    }

    private void writeWaypointsAtomic(List<WaypointRecord> records) throws IOException {
        Path target = waypointFile();
        Path temp = dimensionDir.resolve("waypoints.fwpt.tmp");

        Deflater deflater = new Deflater(DEFLATE_LEVEL);
        try {
            try (OutputStream rawOut = new BufferedOutputStream(Files.newOutputStream(temp));
                 DeflaterOutputStream defOut = new DeflaterOutputStream(rawOut, deflater);
                 DataOutputStream out = new DataOutputStream(defOut)) {

                out.writeInt(MAGIC);
                out.writeByte(VERSION);
                out.writeShort(records.size());

                for (WaypointRecord rec : records) {

                    out.writeUTF(rec.id);
                    out.writeUTF(rec.name);
                    out.writeChar(rec.displayLetter);
                    out.writeInt(rec.argbColor);
                    out.writeInt(rec.x);
                    out.writeInt(rec.y);
                    out.writeInt(rec.z);
                    out.writeInt(rec.maxVisibilityRange);

                }

                out.flush();
                defOut.finish();
            }

            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            deflater.end();
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    public record WaypointRecord(
            String id,
            String name,
            char displayLetter,
            int argbColor,
            int x,
            int y,
            int z,
            int maxVisibilityRange
    ) {
        public static WaypointStorage.WaypointRecord fromWaypoint(WaypointManager.Waypoint waypoint) {
            return new WaypointRecord(waypoint.id(), waypoint.name(), waypoint.displayLetter(), waypoint.argbColor(), waypoint.x(), waypoint.y(), waypoint.z(), waypoint.maxVisibilityRange());
        }

        public WaypointManager.Waypoint toWaypoint(){
            return new WaypointManager.Waypoint(id, name, displayLetter, argbColor, x, y, z, maxVisibilityRange);
        }
    }
}
