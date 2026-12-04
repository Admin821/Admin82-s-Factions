package com.admin82.factions.map;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

public final class WaypointManager {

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
    }

    /**
     * Atomically replaces an existing waypoint using a copy-on-write transform.
     */
    public static Waypoint update(String id, UnaryOperator<Waypoint> updater) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(updater, "updater");
        return waypoints.computeIfPresent(id, (k, current) -> {
            Waypoint updated = Objects.requireNonNull(updater.apply(current), "updater returned null");
            if (!updated.id().equals(k)) {
                throw new IllegalArgumentException("Cannot change waypoint id during update");
            }
            return updated;
        });
    }

    public static Waypoint remove(String id) {
        return waypoints.remove(id);
    }

    public static Waypoint get(String id) {
        return waypoints.get(id);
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
}