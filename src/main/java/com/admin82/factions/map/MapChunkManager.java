package com.admin82.factions.map;

import com.admin82.factions.AdminsFactions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.telemetry.events.WorldLoadEvent;
import net.minecraft.client.telemetry.events.WorldUnloadEvent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@EventBusSubscriber(modid = AdminsFactions.MODID)
public class MapChunkManager {

    private static final int WORKER_THREADS = 4;
    private static final int QUEUE_CAPACITY = 8192;

    private static RegionStorage regionStorage;

    private static volatile ResourceLocation activeDimension = null;
    private static volatile Level activeLevel = null;
    private static final Set<Long> loadingRegions = ConcurrentHashMap.newKeySet();

    private static final ThreadPoolExecutor MAP_EXECUTOR = new ThreadPoolExecutor(
            WORKER_THREADS,
            WORKER_THREADS,
            60L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            new ThreadFactory() {
                private final AtomicInteger idx = new AtomicInteger(1);

                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "AdminsFactions-MapWorker-" + idx.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
            }
    );

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(
            namedDaemonFactory("AdminsFactions-MapIO-")
    );

    private static final ConcurrentHashMap<Long, Byte> ageMap = new ConcurrentHashMap<>();
    private static volatile byte iter = 1;

    // State of the last HUD minimap redraw; hudView == null means it was never drawn.
    private static int hudChunkX, hudChunkZ;
    private static long hudVersion;
    private static MapView hudView = null;
    // Data stamp each HUD cell (xi * 32 + zi) was last drawn with; -1 = must redraw.
    private static final long[] hudStamps = new long[32 * 32];

    public void run(Level level){
        if (iter == 0){
            iter = 1;
        }
        final byte currentIter = iter;
        ageMap.forEach((Long k, Byte v) -> {
            if (Byte.compareUnsigned(currentIter, v) >= 0 || v == 0){
                int x = MapChunks.unpackChunkX(k);
                int z = MapChunks.unpackChunkZ(k);
                updateSurface(x, z, level, currentIter);
            }
        });

        iter = (byte) (currentIter + 1);
    }

    @SubscribeEvent
    public static void newChunkEvent(ChunkEvent.Load event){
        if (!event.getLevel().isClientSide())
            return;

        final int chunkX = event.getChunk().getPos().x;
        final int chunkZ = event.getChunk().getPos().z;
        final long packedPos = MapChunks.packChunkPos(chunkX, chunkZ);
        final Level level = event.getChunk().getLevel();
        final byte currentIter = iter;

        try {
            MAP_EXECUTOR.execute(() -> {
                byte chunkAge = ageMap.computeIfAbsent(packedPos, k -> (byte) 0);
                if (chunkAge == 0 || Byte.compareUnsigned(currentIter, chunkAge) >= 0) {
                    updateSurface(chunkX, chunkZ, level, currentIter);
                }
            });
        } catch (RejectedExecutionException e){
            ageMap.put(packedPos, (byte) 0);
        }
    }

    @SubscribeEvent
    public static void chunkTickEvent(ClientTickEvent.Post event){
        Level level = Minecraft.getInstance().level;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;

        int renderDistance = mc.options.getEffectiveRenderDistance();

        final byte currentIter = iter;
        if (player != null) {
            int x = player.getBlockX();
            int z = player.getBlockZ();
            int startX = (x >> 4) - renderDistance;
            int startZ = (z >> 4) - renderDistance;
            for (int xi = startX; xi < startX + (renderDistance * 2); xi++){
                for (int zi = startZ; zi < startZ + (renderDistance * 2); zi++) {
                    byte v = ageMap.computeIfAbsent(MapChunks.packChunkPos(xi, zi), (k) -> (byte) 0);
                    if (level.getChunkSource().hasChunk(xi, zi) && (Math.abs(Byte.compareUnsigned(v, currentIter)) >= 2 || v == 0)) {
                        final int cx = xi;
                        final int cz = zi;
                        try {
                            MAP_EXECUTOR.execute(() -> updateSurface(cx, cz, level, currentIter));
                        } catch (RejectedExecutionException ignored) {

                        }
                    }
                }
            }
        }
        iter = (byte) (currentIter + 1);
    }

    @SubscribeEvent
    public static void playerTickEvent(PlayerTickEvent.Post event){
        Player player = event.getEntity();
        if(!player.level().isClientSide()){
            return;
        }
        //if (player != Minecraft.getInstance().player) return;
        //Vec3 position = player.position();
        //double px = position.x;
        //double pz = position.z;
        //if(MapHud.SQUARE_TEXTURE != null){
        //    int x = Mth.floor(px) >> 4;
        //    int z = Mth.floor(pz) >> 4;
        //    float subX = (float) (px - (x << 4)) + 8;
        //    float subZ = (float) (pz - (z << 4)) + 8;
        //    MapHud.SQUARE_TEXTURE.setSubPixelOffset(subX, subZ);
        //
        //    // Read the version before drawing so data stored mid-draw triggers a redraw next tick.
        //    long version = MapChunks.getVersion();
        //    MapView view = MapView.current;
        //    boolean sameLayout = x == hudChunkX && z == hudChunkZ && view == hudView;
        //    if (sameLayout && version == hudVersion) {
        //        return;
        //    }
        //    if (!sameLayout) {
        //        // Every cell now shows a different chunk or shading mode.
        //        Arrays.fill(hudStamps, -1L);
        //    }
        //    hudChunkX = x;
        //    hudChunkZ = z;
        //    hudVersion = version;
        //    hudView = view;
        //
        //    for(int xi = 0; xi < 32; xi++){
        //        for(int zi = 0; zi < 32; zi++){
        //            int cx = xi + x - 16;
        //            int cz = zi + z - 16;
        //            // drawChunk also reads the north and west heightmaps, so they count as inputs.
        //            // Stamps are read before the data, so a concurrent write is picked up next tick.
        //            long stamp = MapChunks.getStamp(cx, cz);
        //            if (stamp != 0L) {
        //                stamp = Math.max(stamp, Math.max(
        //                        MapChunks.getStamp(cx, cz - 1), MapChunks.getStamp(cx - 1, cz)));
        //            }
        //            int cell = (xi << 5) | zi;
        //            if (stamp == hudStamps[cell]) {
        //                if (stamp == 0L) requestRegionLoad(cx >> 5, cz >> 5);
        //                continue;
        //            }
        //            hudStamps[cell] = stamp;
        //            int[][] colors = getSlice(cx, cz, Integer.MAX_VALUE);
        //            if(colors != null) {
        //                MapView.drawChunk(MapHud.SQUARE_TEXTURE, xi << 4, zi << 4, cx, cz, colors);
        //            } else {
        //                MapHud.SQUARE_TEXTURE.clearRect(xi << 4, zi << 4, 16, 16);
        //            }
        //        }
        //    }
        //    MapHud.SQUARE_TEXTURE.upload();
        //}
    }

    public static int[][] getSlice(int x, int z, int depth){
        if(!MapChunks.hasSlice(x, z, depth)){
            requestRegionLoad(x >> 5, z >> 5);
        }
        return MapChunks.getSlice(x, z, depth);
    }

    public static short[][] getHeightmap(int x, int z){
        if(!MapChunks.hasSlice(x, z, Integer.MAX_VALUE)){
            requestRegionLoad(x >> 5, z >> 5);
        }
        return MapChunks.getHeightmap(x, z);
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
        RegionStorage currentStorage = regionStorage;
        Future<?> flushFuture = flushToStorage(currentStorage, true);
        if (flushFuture != null) {
            try {
                flushFuture.get(3, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
        }
        onLevelChange(null);
    }

    public static void shutdown() {
        MAP_EXECUTOR.shutdown();
        IO_EXECUTOR.shutdown();
    }

    public static void onLevelChange(Level level) {
        MAP_EXECUTOR.getQueue().clear();
        RegionStorage previousStorage = regionStorage;

        if (level == null) {
            flushToStorage(previousStorage, true);
            activeDimension = null;
            activeLevel = null;
            regionStorage = null;
            loadingRegions.clear();
            ageMap.clear();
            MapChunks.clear();
            MapTileCache.clear();
            return;
        }

        if (!level.isClientSide()) {
            return;
        }

        ResourceLocation dimLoc = level.dimension().location();
        if (dimLoc.equals(activeDimension) && regionStorage != null) {
            activeLevel = level;
            return;
        }

        // Flush previous dimension before clearing in-memory state or swapping storage.
        flushToStorage(previousStorage, true);

        activeDimension = dimLoc;
        activeLevel = level;
        loadingRegions.clear();
        ageMap.clear();
        MapChunks.clear();
        MapTileCache.clear();
        regionStorage = new RegionStorage(resolveDimensionDir(dimLoc));
    }

    public static void requestRegionLoad(int regionX, int regionZ) {
        RegionStorage storage = regionStorage;
        ResourceLocation expectedDim = activeDimension;
        if (storage == null || expectedDim == null) {
            return;
        }

        long packedRegion = RegionStorage.packRegionPos(regionX, regionZ);
        if (!loadingRegions.add(packedRegion)) {
            return;
        }

        // The region stays in loadingRegions afterwards so each region file is only read once per dimension session.
        IO_EXECUTOR.execute(() -> {
            try {
                // Guard against dimension changes while queued.
                if (regionStorage != storage || !expectedDim.equals(activeDimension)) {
                    return;
                }
                java.util.Map<Long, RegionStorage.ChunkRecord> loaded = storage.loadRegion(regionX, regionZ);
                if (loaded.isEmpty()) {
                    return;
                }
                if (regionStorage != storage || !expectedDim.equals(activeDimension)) {
                    return;
                }
                MapChunks.putAllFromRecords(loaded);
                for (Long packedChunk : loaded.keySet()) {
                    ageMap.putIfAbsent(packedChunk, (byte) 0);
                }
            } catch (IOException e) {
                AdminsFactions.LOGGER.warn("Failed to load map region {}, {}", regionX, regionZ, e);
            }
        });
    }

    private static String resolveSessionKey() {
        Minecraft mc = Minecraft.getInstance();
        var spServer = mc.getSingleplayerServer();
        if (spServer != null) {
            String levelId = spServer.getWorldData().getLevelName();
            return "sp_" + sanitizePathSegment(levelId);
        }

        var serverData = mc.getCurrentServer();
        if (serverData != null && serverData.ip != null && !serverData.ip.isBlank()) {
            return "mp_" + sanitizePathSegment(serverData.ip);
        }

        return "session_default";
    }

    static Path resolveDimensionDir(ResourceLocation dimLoc){
        Path gameDir = Minecraft.getInstance().gameDirectory.toPath();
        String sessionKey = resolveSessionKey();
        String safeNamespace = sanitizePathSegment(dimLoc.getNamespace());
        String safePath = sanitizePathSegment(dimLoc.getPath());
        return gameDir
                .resolve("factions_map")
                .resolve(sessionKey)
                .resolve(safeNamespace)
                .resolve(safePath);
    }

    private static String sanitizePathSegment(String raw) {
        return raw.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static Future<?> flushToStorage(RegionStorage targetStorage, boolean mergeExisting) {
        if (targetStorage == null) {
            return null;
        }
        java.util.Map<Long, MapChunks.ChunkColorColumn> snapshot = MapChunks.snapshotAllColumns();
        if (snapshot.isEmpty()) {
            return null;
        }
        return IO_EXECUTOR.submit(() -> {
            try {
                targetStorage.saveChunks(snapshot, mergeExisting);
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
    }

    private void update(int chunkX, int chunkZ, int depthY, Level level){
        int[][] newSlice = new int[16][16];
        MapChunks.putSlice(chunkX, chunkZ, depthY, newSlice);
    }

    private static void updateSurface(int chunkX, int chunkZ, Level level, byte currentIter){
        if (level != activeLevel) return;
        int[][] newSlice = new int[16][16];
        short[][] newHeight = new short[16][16];
        int startX = chunkX << 4;
        int startZ = chunkZ << 4;
        int blockX;
        int blockZ;
        int color;
        long packedPos = MapChunks.packChunkPos(chunkX, chunkZ);

        for(int x = 0; x < 16; x++){
            for(int z = 0; z < 16; z++){
                blockX = startX + x;
                blockZ = startZ + z;
                try {
                    color = TerrainColors.computeBlockColorWithExep(level, blockX, blockZ);
                } catch (Exception e){
                    ageMap.put(packedPos, (byte) 0);
                    return;
                }
                newSlice[x][z] = color;
                newHeight[x][z] = (short)level.getHeight(Heightmap.Types.MOTION_BLOCKING, blockX, blockZ);
            }
        }
        ageMap.put(packedPos,currentIter);
        // Only store real changes, so unchanged rescans do not invalidate the renderers.
        if (!Arrays.deepEquals(MapChunks.getSlice(chunkX, chunkZ, Integer.MAX_VALUE), newSlice) && level == activeLevel) {
            MapChunks.putSlice(chunkX, chunkZ, Integer.MAX_VALUE, newSlice);
        }
        if (!Arrays.deepEquals(MapChunks.getHeightmap(chunkX, chunkZ), newHeight) && level == activeLevel) {
            MapChunks.putHeightMap(chunkX, chunkZ, newHeight);
        }
    }

    static ThreadFactory namedDaemonFactory(String prefix) {
        return new ThreadFactory() {
            private final AtomicInteger idx = new AtomicInteger(1);

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, prefix + idx.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
    }

}