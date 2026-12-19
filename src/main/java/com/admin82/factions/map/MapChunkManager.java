package com.admin82.factions.map;

import com.admin82.factions.AdminsFactions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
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

    private static final ConcurrentHashMap<Long, Integer> caveAge = new ConcurrentHashMap<>();
    private static int caveAgeLayer = MapLayer.SURFACE;
    private static int caveTick = 0;

    private static final int CAVE_RADIUS = 6, CAVE_NEAR_INTERVAL = 10, CAVE_FAR_INTERVAL = 100, CAVE_BUDGET = 8;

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

    private static int undergroundTicks = 0;
    private static boolean underground = false;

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
        if (player != null && level != null) {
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
            boolean cave = switch (MapLayer.mode) {
                case SURFACE -> false;
                case CAVE -> true;
                case AUTO -> detectUnderground(level, player);
            };
            if (!cave) {
                MapLayer.current = MapLayer.SURFACE;
            } else {
                final int layer = pickLayer(MapLayer.current, player.getBlockY());
                MapLayer.current = layer;
                if (layer != caveAgeLayer) { caveAge.clear(); caveAgeLayer = layer; }
                caveTick++;

                int r = Math.min(CAVE_RADIUS, renderDistance), budget = CAVE_BUDGET;
                for (int d = 0; d <= r && budget > 0; d++) {
                    for (int xi = startX; xi < startX + (renderDistance * 2); xi++)
                        for (int zi = startZ; zi < startZ + (renderDistance * 2); zi++) {
                            if (!level.getChunkSource().hasChunk(xi, zi)) continue;
                            long key = MapChunks.packChunkPos(xi, zi);
                            Integer last = caveAge.get(key);
                            int interval = d <= 1 ? CAVE_NEAR_INTERVAL : CAVE_FAR_INTERVAL;
                            if (last != null && caveTick - last < interval) continue;
                            final int cx = xi, cz = zi;
                            try {
                                MAP_EXECUTOR.execute(() -> updateCave(cx, cz, layer, level));
                                caveAge.put(key, caveTick);
                                budget--;
                            }
                            catch (RejectedExecutionException ignored) {}
                        }
                }
            }
        }
        iter = (byte) (currentIter + 1);

    }

    private static boolean detectUnderground(Level level, LocalPlayer player) {
        var dim = level.dimensionType();
        if (dim.hasCeiling()) return true;                 // Nether: always cave
        if (!dim.hasSkyLight()) return false;              // End: always surface
        BlockPos eye = BlockPos.containing(player.getEyePosition());
        boolean roofed = eye.getY() < level.getHeight(Heightmap.Types.MOTION_BLOCKING, eye.getX(), eye.getZ());
        boolean dark   = level.getBrightness(LightLayer.SKY, eye) == 0;
        boolean now = roofed && dark;

        undergroundTicks = now == underground ? 0 : undergroundTicks + 1;
        if (undergroundTicks >= (now ? 20 : 40)) { underground = now; undergroundTicks = 0; }
        return underground;
    }

    private static final int MARGIN = 3;

    private static int pickLayer(int current, int y) {
        if (current == MapLayer.SURFACE) return MapLayer.of(y);
        int lo = current * 16, hi = lo + 15;
        return (y < lo - MARGIN || y > hi + MARGIN) ? MapLayer.of(y) : current;
    }

    public static int[][] getSlice(int x, int z, int depth){
        if(!MapChunks.hasCollum(x, z)){
            requestRegionLoad(x >> 5, z >> 5);
        }
        return MapChunks.getSlice(x, z, depth);
    }

    public static short[][] getHeightmap(int x, int z){
        if(!MapChunks.hasCollum(x, z)){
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
            caveAge.clear();
            caveAgeLayer = MapLayer.SURFACE;
            MapLayer.current = MapLayer.SURFACE;
            underground = false;
            undergroundTicks = 0;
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
        caveAge.clear();
        caveAgeLayer = MapLayer.SURFACE;
        MapLayer.current = MapLayer.SURFACE;
        underground = false;
        undergroundTicks = 0;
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

    private static final int NO_CAVE = 0x101010;

    private static void updateCave(int chunkX, int chunkZ, int layer, Level level) {
        if (level != activeLevel || layer != MapLayer.current) return;
        LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, false);
        if (chunk == null) {
            caveAge.remove(MapChunks.packChunkPos(chunkX, chunkZ));
            return;
        }
        ChunkTintGetter tint = new ChunkTintGetter(level, chunk);

        int top    = Math.min(layer * 16 + 15 + MARGIN, level.getMaxBuildHeight() - 1);
        int bottom = Math.max(layer * 16 - 16, level.getMinBuildHeight());
        int[][] newSlice = new int[16][16];
        var p = new BlockPos.MutableBlockPos();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int wx = (chunkX << 4) + x, wz = (chunkZ << 4) + z;
                int y = top;
                while (y >= bottom && !isOpen(chunk, p.set(wx, y, wz))) y--;
                boolean foundAir = y >= bottom;
                while (y >= bottom && isOpen(chunk, p.set(wx, y, wz))) y--;
                if (!foundAir || y < bottom) { newSlice[x][z] = NO_CAVE; continue; }
                try {
                    p.set(wx, y, wz);
                    int color = TerrainColors.computeCaveColorWithExep(level, tint, chunk.getBlockState(p), p);
                    newSlice[x][z] = MapLayer.packFloor(color, layer, y);
                } catch (Exception e) {
                    caveAge.remove(MapChunks.packChunkPos(chunkX, chunkZ));
                    return;
                }
            }
        }
        if (level == activeLevel && !Arrays.deepEquals(MapChunks.getSlice(chunkX, chunkZ, layer), newSlice)) {
            MapChunks.putSlice(chunkX, chunkZ, layer, newSlice);
        }
    }

    private static boolean isOpen(LevelChunk chunk, BlockPos p) {
        BlockState s = chunk.getBlockState(p);
        return s.isAir() || (s.getFluidState().isEmpty() && s.getCollisionShape(chunk, p).isEmpty());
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

        LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, false);
        if (chunk == null) { ageMap.put(packedPos, (byte) 0); return; }
        ChunkTintGetter tint = new ChunkTintGetter(level, chunk);

        for(int x = 0; x < 16; x++){
            for(int z = 0; z < 16; z++){
                blockX = startX + x;
                blockZ = startZ + z;
                try {
                    color = TerrainColors.computeBlockColorWithExep(level, tint, blockX, blockZ);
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
        if (!Arrays.deepEquals(MapChunks.getSlice(chunkX, chunkZ, MapLayer.SURFACE), newSlice) && level == activeLevel) {
            MapChunks.putSlice(chunkX, chunkZ, MapLayer.SURFACE, newSlice);
        }
        if (!Arrays.deepEquals(MapChunks.getHeightmap(chunkX, chunkZ), newHeight) && level == activeLevel) {
            MapChunks.putHeightMap(chunkX, chunkZ, newHeight);
        }
    }

    public static final class MapLayer {
        public static final int SURFACE = Integer.MAX_VALUE;
        public enum Mode { AUTO, SURFACE, CAVE }
        public static volatile Mode mode = Mode.AUTO;
        public static volatile int current = SURFACE;
        public static final int NO_FLOOR = Integer.MIN_VALUE;
        static int base(int layer) { return layer * 16 - 16; }

        static int packFloor(int color, int layer, int y) {
            return (color & 0x01FFFFFF) | ((y - base(layer) + 1) << 25);
        }
        static int floorY(int packed, int layer) {
            int v = (packed >>> 25) & 0x3F;
            return v == 0 ? NO_FLOOR : base(layer) + v - 1;
        }

        public static int of(int blockY) { return Math.floorDiv(blockY, 16); }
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