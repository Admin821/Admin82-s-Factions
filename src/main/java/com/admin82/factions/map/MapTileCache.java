package com.admin82.factions.map;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.*;

import static com.admin82.factions.map.MapChunkManager.requestRegionLoad;

public class MapTileCache {
    static final int TILE_SIZE = 512, TILE_CHUNKS = 32, MAX_TILES = 64;
    static final long TILE_CACHE_TTL = 200;
    static long tickCount;
    static final Map<Long, Tile> tiles = new HashMap<>();
    // Stage 1 logic
    static void refresh(MapViewport viewport) {
        List<TilePosition> visible = viewport.visibleTiles();
        Set<Long> visibleKeys = new HashSet<>();
        for (TilePosition position : visible) {
            long key = tileKey(position.x(), position.z());
            visibleKeys.add(key);
            Tile tile = tiles.get(key);
            refreshTile(position);
            if (tile != null) tile.lastSeenTick = tickCount;
        }
    }
    @Nullable TerrainMapTexture texture(int tileX, int tileZ){

        return new TerrainMapTexture(TILE_SIZE);
    }
    // closes all textures
    void clear(){

    }

    private void evictTiles(Set<Long> visibleKeys) {
        Iterator<Map.Entry<Long, Tile>> iterator = tiles.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, Tile> entry = iterator.next();
            if (!visibleKeys.contains(entry.getKey()) && tickCount - entry.getValue().lastSeenTick > TILE_CACHE_TTL) {
                if (entry.getValue().texture != null)
                    entry.getValue().texture.close();
                iterator.remove();
            }
        }
        while (tiles.size() > MAX_TILES) {
            Tile oldest = tiles.values().stream().min(Comparator.comparingLong(tile -> tile.lastSeenTick)).orElse(null);
            if (oldest.texture == null) break;
            tiles.remove(oldest.key);
            oldest.texture.close();
        }
    }

    private void releaseTextures() {
        for (Tile tile : tiles.values()) if (tile.texture != null) tile.texture.close();
        tiles.clear();
    }

    record TilePosition(int x, int z) {}

    static long tileCoordinate(double block){
        return Math.floorDiv((long) Math.floor(block), TILE_SIZE);
    }

    static long tileKey(int tileX, int tileZ) {
        return ((long) tileX << 32) | (tileZ & 0xFFFFFFFFL);
    }

    static final class Tile {
        private final long key;
        @Nullable TerrainMapTexture texture;
        long[] stamps = new long[1024];
        long drawnVersion = -1;
        MapView drawnView;
        ResourceKey<Level> dim;
        private long lastSeenTick;

        private Tile(long key, TerrainMapTexture texture, long lastSeenTick, ResourceKey<Level> dim) {
            this.key = key;
            this.texture = texture;
            this.lastSeenTick = lastSeenTick;
            this.dim = dim;
        }
    }

    private static void refreshTile(TilePosition position) {
        long key = tileKey(position.x(), position.z());
        ResourceKey<Level> dim = Minecraft.getInstance().level.dimension();
        Tile tile = tiles.computeIfAbsent(key, k -> new Tile(k, null, tickCount, dim));
        long version = MapChunks.getVersion();
        MapView view = MapView.current;
        if (version == tile.drawnVersion && view == tile.drawnView && tile.dim == dim) return;
        if (view != tile.drawnView || tile.dim != dim) Arrays.fill(tile.stamps, -1L);
        tile.dim = dim;
        TerrainMapTexture texture = tile.texture;

        long startChunkX = (long) position.x() * TILE_CHUNKS;
        long startChunkZ = (long) position.z() * TILE_CHUNKS;
        for (int localChunkX = 0; localChunkX < TILE_CHUNKS; localChunkX++) {
            long chunkX = startChunkX + localChunkX;
            if (chunkX < Integer.MIN_VALUE || chunkX > Integer.MAX_VALUE) continue;
            for (int localChunkZ = 0; localChunkZ < TILE_CHUNKS; localChunkZ++) {
                long chunkZ = startChunkZ + localChunkZ;
                if (chunkZ < Integer.MIN_VALUE || chunkZ > Integer.MAX_VALUE) continue;
                long stamp = MapChunks.getStamp((int) chunkX, (int) chunkZ);
                if (stamp != 0L) {
                    stamp = Math.max(stamp, Math.max(
                            MapChunks.getStamp((int) chunkX, (int) chunkZ - 1), MapChunks.getStamp((int) chunkX - 1, (int) chunkZ)));
                }
                int cell = (localChunkX << 5) | localChunkZ;
                if (stamp == tile.stamps[cell]) {
                    if (stamp == 0L) requestRegionLoad((int) chunkX >> 5, (int) chunkZ >> 5);
                    continue;
                }
                tile.stamps[cell] = stamp;
                int[][] colors = MapChunkManager.getSlice((int) chunkX, (int) chunkZ, Integer.MAX_VALUE);
                if (colors == null) {
                    if (texture != null) texture.clearRect(localChunkX * 16, localChunkZ * 16, 16, 16);
                    continue;
                }

                if (texture == null) {
                    texture = new TerrainMapTexture(TILE_SIZE);
                    tile.texture = texture;
                }

                MapView.drawChunk(texture, localChunkX * 16, localChunkZ * 16, (int) chunkX, (int) chunkZ, colors);

            }
        }

        if (tile.texture != null) tile.texture.upload();
        tile.drawnVersion = version;   // the value read at the top, not a fresh getVersion()
        tile.drawnView = view;
        tile.lastSeenTick = tickCount;

    }

}
