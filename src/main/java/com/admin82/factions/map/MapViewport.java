package com.admin82.factions.map;

import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static com.admin82.factions.map.MapTileCache.TILE_SIZE;
import static com.admin82.factions.map.MapTileCache.tileCoordinate;

public class MapViewport {
    double centerX, centerZ, scale = 1.0;
    int canvasWidth = 1, canvasHeight = 1;
    void setCanvasSize(float w, float h){
        canvasWidth = (int) Math.clamp(w, 1, Integer.MAX_VALUE);
        canvasHeight = (int) Math.clamp(h, 1, Integer.MAX_VALUE);
    }      // clamps to >= 1
    double worldToScreenX(double worldX){
        return canvasWidth/2.0 + (worldX - centerX) * scale;
    }
    double worldToScreenY(double worldZ){
        return canvasHeight/2.0 + (worldZ - centerZ) * scale;
    }
    double screenToWorldX(double screenX){
        return (centerX + (screenX - canvasWidth / 2.0) / scale);
    }
    double screenToWorldZ(double screenY){
        return (centerZ + (screenY - canvasHeight / 2.0) / scale);
    }

    void clampScale() {
        scale = Math.max(minimumScale(), Math.min(16.0, scale));
    }

    double minimumScale() {
        double guiScale = Minecraft.getInstance().getWindow().getGuiScale();
        return 0.5 / Math.max(1.0, guiScale);
    }

    List<MapTileCache.TilePosition> visibleTiles() {
        double halfWidth = Math.max(1, canvasWidth) / (2.0 * scale);
        double halfHeight = Math.max(1, canvasHeight) / (2.0 * scale);
        long minX = tileCoordinate(centerX - halfWidth);
        long maxX = tileCoordinate(centerX + halfWidth);
        long minZ = tileCoordinate(centerZ - halfHeight);
        long maxZ = tileCoordinate(centerZ + halfHeight);
        List<MapTileCache.TilePosition> positions = new ArrayList<>();
        for (long tileZ = minZ; tileZ <= maxZ; tileZ++) {
            for (long tileX = minX; tileX <= maxX; tileX++) {
                positions.add(new MapTileCache.TilePosition((int) tileX, (int) tileZ));
            }
        }
        double centerTileX = Math.floor(centerX / TILE_SIZE);
        double centerTileZ = Math.floor(centerZ / TILE_SIZE);
        positions.sort(Comparator.comparingDouble(position -> Math.hypot(
                position.x() - centerTileX, position.z() - centerTileZ)));
        return positions;
    }         // nearest to center first
}
