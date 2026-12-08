package com.admin82.factions.map;

import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;

import static com.admin82.factions.map.MapTileCache.TILE_SIZE;
import static com.admin82.factions.map.MapTileCache.tileKey;

public class MapRenderer {

    static void draw(GuiGraphics gfx, MapTileCache cache, MapViewport viewport, float x, float y, float width, float height, float partialTick){
        int left = (int) x;
        int top = (int) y;
        int right = (int) Math.ceil(x + width);
        int bottom = (int) Math.ceil(y + height);
        long baseTileX = MapTileCache.tileCoordinate(viewport.centerX);
        long baseTileZ = MapTileCache.tileCoordinate(viewport.centerZ);
        double offsetX = viewport.centerX - baseTileX * TILE_SIZE;
        double offsetZ = viewport.centerZ - baseTileZ * TILE_SIZE;
        gfx.fill(left, top, right, bottom, 0xFF404040);
        gfx.enableScissor(left, top, right, bottom);

        gfx.pose().pushPose();
        gfx.pose().translate(x + width / 2.0 - offsetX * viewport.scale,
                y + height / 2.0 - offsetZ * viewport.scale, 0);
        gfx.pose().scale((float) viewport.scale, (float) viewport.scale, 1);
        for (MapTileCache.TilePosition position : viewport.visibleTiles()) {
            MapTileCache.Tile tile = cache.tiles.get(tileKey(position.x(), position.z()));
            if (tile != null && tile.texture != null) {
                tile.texture.drawFull(gfx, (position.x() - baseTileX) * TILE_SIZE,
                        (position.z() - baseTileZ) * TILE_SIZE, TILE_SIZE, TILE_SIZE);
            }
        }
        gfx.pose().popPose();

        Player player = Minecraft.getInstance().player;
        if (player != null) {
            double markerX = x + width / 2.0 + (player.getX() - viewport.centerX) * viewport.scale;
            double markerY = y + height / 2.0 + (player.getZ() - viewport.centerZ) * viewport.scale;
            if (markerX >= x - 5 && markerX <= x + width + 5 && markerY >= y - 5 && markerY <= y + height + 5) {
                gfx.pose().pushPose();
                gfx.pose().translate(markerX, markerY, 10f);
                gfx.pose().mulPose(Axis.ZP.rotationDegrees(player.getViewYRot(partialTick)));
                gfx.fill(-2, -3, 2, 2, 0xFF000000);
                gfx.fill(-1, -4, 1, 3, 0xFF000000);
                gfx.fill(-1, -2, 1, 2, 0xFFFFFFFF);
                gfx.fill(0, 2, 1, 3, 0xFFFF3333);
                gfx.pose().popPose();
            }
        }
        gfx.disableScissor();

    }
}
