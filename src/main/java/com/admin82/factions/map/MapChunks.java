package com.admin82.factions.map;

import com.admin82.factions.AdminsFactions;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

public final class MapChunks {
    private static final ConcurrentHashMap<Long, ChunkColorColumn> chunks = new ConcurrentHashMap<>(2048);
    // Bumped after every change to the stored map data, so renderers can skip redrawing when nothing changed.
    private static final AtomicLong version = new AtomicLong();

    public static long getVersion() {
        return version.get();
    }

    /** Version at which this chunk's data last changed; 0 when the chunk has no data. */
    public static long getStamp(int chunkX, int chunkZ) {
        ChunkColorColumn col = chunks.get(packChunkPos(chunkX, chunkZ));
        return (col != null) ? col.stamp : 0L;
    }

    public static long packChunkPos(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    public static int unpackChunkX(long packed){
        return (int) (packed >> 32);
    }

    public static int unpackChunkZ(long packed){
        return (int) (packed);
    }

    public static int[][] getSlice(int chunkX, int chunkZ, int depthY) {
        ChunkColorColumn col = chunks.get(packChunkPos(chunkX, chunkZ));
        return (col != null) ? col.getSlice(depthY) : null;
    }

    public static short[][] getHeightmap(int chunkX, int chunkZ){
        ChunkColorColumn col = chunks.get(packChunkPos(chunkX, chunkZ));
        return (col != null) ? col.getHeightMap() : null;
    }

    public static boolean hasSlice(int chunkX, int chunkZ, int depthY){
        ChunkColorColumn chunk = chunks.get(packChunkPos(chunkX, chunkZ));
        if (chunk != null)
            return chunk.slices.containsKey(depthY);
        return false;
    }

    public static boolean hasCollum(int chunkX, int chunkZ){
        return chunks.containsKey(packChunkPos(chunkX, chunkZ));
    }

    public static void putSlice(int chunkX, int chunkZ, int depthY, int[][] colors16x16) {
        long key = packChunkPos(chunkX, chunkZ);
        ChunkColorColumn col = chunks.computeIfAbsent(key, k -> new ChunkColorColumn());
        col.putSlice(depthY, colors16x16);
    }

    public static void putHeightMap(int chunkX, int chunkZ, short[][] map){
        long key = packChunkPos(chunkX, chunkZ);
        ChunkColorColumn col = chunks.computeIfAbsent(key, k -> new ChunkColorColumn());
        col.putHeightMap(map);
    }

    public static void putAllFromRecords(Map<Long, RegionStorage.ChunkRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        for (Map.Entry<Long, RegionStorage.ChunkRecord> entry : records.entrySet()) {
            long packedChunk = entry.getKey();
            RegionStorage.ChunkRecord record = entry.getValue();
            if (record == null) {
                continue;
            }
            ChunkColorColumn col = chunks.computeIfAbsent(packedChunk, k -> new ChunkColorColumn());
            if (record.heightMap() != null) {
                col.putHeightMap(record.heightMap());
            }
            if (record.slices() != null && !record.slices().isEmpty()) {
                for (Int2ObjectMap.Entry<int[][]> sliceEntry : record.slices().int2ObjectEntrySet()) {
                    col.putSlice(sliceEntry.getIntKey(), sliceEntry.getValue());
                }
            }
        }
    }

    public static void clear() {
        chunks.clear();
        version.incrementAndGet();
    }

    public static Map<Long, ChunkColorColumn> snapshotAllColumns() {
        return Map.copyOf(chunks);
    }

    public static final class ChunkColorColumn {
        private static final AtomicReferenceFieldUpdater<ChunkColorColumn, Int2ObjectOpenHashMap> UPDATER =
                AtomicReferenceFieldUpdater.newUpdater(ChunkColorColumn.class, Int2ObjectOpenHashMap.class, "slices");

        private volatile Int2ObjectOpenHashMap<int[][]> slices = new Int2ObjectOpenHashMap<>(8, 0.5f);

        private volatile short[][] heightMap;

        // Global version at which this column last changed. Always > 0 once data was stored.
        private volatile long stamp;

        /** Call after the new data is visible to readers. */
        private void touch() {
            stamp = version.incrementAndGet();
            // Second bump: a reader that saw the first one before the stamp was written will look again.
            version.incrementAndGet();
        }

        public int[][] getSlice(int depthY) {
            return slices.get(depthY);
        }

        @SuppressWarnings("unchecked")
        public void putSlice(int depthY, int[][] colors16x16) {
            while (true) {
                Int2ObjectOpenHashMap<int[][]> current = this.slices;
                Int2ObjectOpenHashMap<int[][]> next = current.clone();
                next.put(depthY, colors16x16);
                if (UPDATER.compareAndSet(this, current, next)) {
                    touch();
                    return;
                }
            }
        }

        public void putHeightMap(short[][] map){
            heightMap = map;
            touch();
        }

        public short[][] getHeightMap(){
            return heightMap;
        }

        @SuppressWarnings("unchecked")
        public void removeSlice(int depthY) {
            while (true) {
                Int2ObjectOpenHashMap<int[][]> current = this.slices;
                if (!current.containsKey(depthY)) return;
                Int2ObjectOpenHashMap<int[][]> next = current.clone();
                next.remove(depthY);
                if (UPDATER.compareAndSet(this, current, next)) {
                    touch();
                    return;
                }
            }
        }

        @SuppressWarnings("unchecked")
        public Int2ObjectOpenHashMap<int[][]> snapshotSlices() {
            Int2ObjectOpenHashMap<int[][]> current = this.slices;
            return current.clone();
        }

    }


}
