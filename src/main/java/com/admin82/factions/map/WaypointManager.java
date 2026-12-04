package com.admin82.factions.map;

import com.admin82.factions.AdminsFactions;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.UnaryOperator;

import static com.admin82.factions.map.MapChunkManager.namedDaemonFactory;
import static com.admin82.factions.map.MapChunkManager.resolveDimensionDir;

@EventBusSubscriber(modid = AdminsFactions.MODID, value = Dist.CLIENT)
public final class WaypointManager {

    private static WaypointStorage waypointStorage;

    private static volatile ResourceLocation activeDimension = null;
    private static volatile Level activeLevel = null;
    private static final Set<String> loadingRegions = ConcurrentHashMap.newKeySet();

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(
            namedDaemonFactory("AdminsFactions-WaypointIO-")
    );

    public record Waypoint(
            String id,
            String name,
            char displayLetter,
            int argbColor,
            int x,
            int y,
            int z,
            int maxVisibilityRange
    ) {
        public Waypoint {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            if (maxVisibilityRange < 0) {
                throw new IllegalArgumentException("maxVisibilityRange must be non-negative");
            }
            displayLetter = (displayLetter != '\0')
                    ? displayLetter
                    : (!name.isEmpty() ? Character.toUpperCase(name.charAt(0)) : '?');
        }

        public static Waypoint create(
                String name,
                char displayLetter,
                int argbColor,
                int x,
                int y,
                int z,
                int maxVisibilityRange
        ) {
            return new Waypoint(
                    UUID.randomUUID().toString(),
                    name,
                    displayLetter,
                    argbColor,
                    x,
                    y,
                    z,
                    maxVisibilityRange
            );
        }

        public Waypoint withMoved(int newX, int newY, int newZ) {
            return new Waypoint(
                    id, name, displayLetter, argbColor,
                    newX, newY, newZ, maxVisibilityRange
            );
        }

        public Waypoint withAppearance(
                String newName,
                char newDisplayLetter,
                int newArgbColor,
                int newMaxVisibilityRange
        ) {
            return new Waypoint(
                    id, newName, newDisplayLetter, newArgbColor,
                    x, y, z, newMaxVisibilityRange
            );
        }

        public boolean isWithinSquareXzRange(int playerX, int playerZ) {
            long dx = Math.abs((long) this.x - playerX);
            long dz = Math.abs((long) this.z - playerZ);
            return dx <= maxVisibilityRange && dz <= maxVisibilityRange;
        }
    }

    private static final ConcurrentHashMap<String, Waypoint> waypoints = new ConcurrentHashMap<>();

    public static void put(Waypoint waypoint) {
        Objects.requireNonNull(waypoint, "waypoint");
        waypoints.put(waypoint.id(), waypoint);
        flushToStorage(waypointStorage, false);
    }

    /**
     * Atomically replaces an existing waypoint using a copy-on-write transform.
     */
    public static Waypoint update(String id, UnaryOperator<Waypoint> updater) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(updater, "updater");
        Waypoint result = waypoints.computeIfPresent(id, (k, current) -> {
            Waypoint updated = Objects.requireNonNull(updater.apply(current), "updater returned null");
            if (!updated.id().equals(k)) {
                throw new IllegalArgumentException("Cannot change waypoint id during update");
            }
            return updated;
        });
        flushToStorage(waypointStorage, false);
        return result;
    }

    public static Waypoint remove(String id) {
        Waypoint removed = waypoints.remove(id);
        flushToStorage(waypointStorage, false);
        return removed;
    }

    public static Waypoint get(String id) {
        return waypoints.get(id);
    }

    public static void clear(){
        waypoints.clear();
    }
    /**
     * Fullscreen map query: returns all waypoints in the store, ignoring
     * maxVisibilityRange and globallyVisible flags.
     */
    public static List<Waypoint> queryFullscreen() {
        return Collections.unmodifiableList(new ArrayList<>(waypoints.values()));
    }

    /**
     * Minimap / in-world projection query: returns waypoints that are globally
     * visible or within each waypoint's square XZ maxVisibilityRange around (playerX, playerZ).
     */
    public static List<Waypoint> queryMinimapAndWorld(int playerX, int playerZ) {
        List<Waypoint> results = new ArrayList<>(waypoints.size());
        for (Waypoint wp : waypoints.values()) {
            if (wp.maxVisibilityRange == 0 || wp.isWithinSquareXzRange(playerX, playerZ)) {
                results.add(wp);
            }
        }
        return Collections.unmodifiableList(results);
    }

    @SubscribeEvent
    public static void onClientLevelLoad(LevelEvent.Load event) {
        if (!event.getLevel().isClientSide()) {
            return;
        }
        if (event.getLevel() instanceof Level level) {
            onLevelChange(level);
        }

    }

    @SubscribeEvent
    public static void onClientLevelUnload(LevelEvent.Unload event) {
        if (!event.getLevel().isClientSide()) {
            return;
        }
        if (event.getLevel() == activeLevel) {
            onLevelChange(null);
        }
    }

    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        WaypointStorage currentStorage = waypointStorage;
        Future<?> flushFuture = flushToStorage(currentStorage, false);
        if (flushFuture != null) {
            try {
                flushFuture.get(3, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
        }
        onLevelChange(null);
    }

    public static void onLevelChange(Level level) {
        WaypointStorage previousStorage = waypointStorage;

        if (level == null) {
            flushToStorage(previousStorage, false);
            activeDimension = null;
            activeLevel = null;
            waypointStorage = null;
            loadingRegions.clear();
            clear();
            return;
        }

        if (!level.isClientSide()) {
            return;
        }

        ResourceLocation dimLoc = level.dimension().location();
        if (dimLoc.equals(activeDimension) && waypointStorage != null) {
            activeLevel = level;
            return;
        }

        // Flush previous dimension before clearing in-memory state or swapping storage.
        flushToStorage(previousStorage, false);

        activeDimension = dimLoc;
        activeLevel = level;
        loadingRegions.clear();
        clear();
        waypointStorage = new WaypointStorage(resolveDimensionDir(dimLoc));

        try {
            for(WaypointStorage.WaypointRecord rec : waypointStorage.loadWaypoints().values()){
                waypoints.put(rec.id(), rec.toWaypoint());
            }
        } catch (Exception e){
            AdminsFactions.LOGGER.debug("Waypoint load failed :(");
        }

    }

    private static Future<?> flushToStorage(WaypointStorage targetStorage, boolean mergeExisting) {
        if (targetStorage == null) {
            return null;
        }
        java.util.Map<String, Waypoint> snapshot = snapshotWaypoints();
        //if (snapshot.isEmpty()) {
            //return null;  allow empty waypoint list if all are removed
        //}
        return IO_EXECUTOR.submit(() -> {
            try {
                targetStorage.saveWaypoints(snapshot, mergeExisting);
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
    }

    private static Map<String, Waypoint> snapshotWaypoints(){
        return Map.copyOf(waypoints);
    }

}