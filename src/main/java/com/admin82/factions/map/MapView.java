package com.admin82.factions.map;

public enum MapView {
    FLAT, HILLSHADE, TOPOGRAPHIC, HEIGHT, COLORTOPO;

    public static volatile MapView current = HILLSHADE;

    public static void drawChunk(TerrainMapTexture tex, int px, int pz, int chunkX, int chunkZ, int[][] colors, int layer) {
        short[][] h  = MapChunks.getHeightmap(chunkX, chunkZ);
        short[][] hN = MapChunks.getHeightmap(chunkX, chunkZ - 1);
        short[][] hW = MapChunks.getHeightmap(chunkX - 1, chunkZ);
        MapView mode = layer == MapChunkManager.MapLayer.SURFACE ? current : FLAT;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int rgb = colors[x][z];
                if (h != null && mode != FLAT) {
                    int y  = h[x][z];
                    int yN = z > 0 ? h[x][z - 1] : hN != null ? hN[x][15] : y;
                    int yW = x > 0 ? h[x - 1][z] : hW != null ? hW[15][z] : y;
                    rgb = switch (mode) {
                        case HILLSHADE   -> hillshade(rgb, y, yN, yW);
                        case TOPOGRAPHIC -> topo(rgb, y, yN, yW);
                        case HEIGHT      -> grey(y);
                        case COLORTOPO   -> topoCol(rgb, y, yN, yW);
                        default          -> rgb;
                    };
                }
                tex.setPixel(px + x, pz + z, rgb);
            }
        }
    }

    static int hillshade(int rgb, int y, int yN, int yW) {
        float hill = 1.0f + (y - yN) * 0.35f + (y - yW) * 0.12f;
        hill = Math.max(0.40f, Math.min(1.60f, hill));
        float alt = Math.max(0.0f, Math.min(1.25f, 1.0f + (y - 64) * 0.003f));
        return scale(rgb, hill * alt);
    }

    static int topo(int rgb, int y, int yN, int yW) {
        int out = ramp(y);
        int band = Math.floorDiv(y, 8);
        if (band != Math.floorDiv(yN, 8) || band != Math.floorDiv(yW, 8)) out = scale(out, 0.55f);
        return out;
    }

    static int topoCol(int rgb, int y, int yN, int yW) {
        int out = lerp(rgb, ramp(y), 0f);
        int band = Math.floorDiv(y, 8);
        if (band != Math.floorDiv(yN, 8) || band != Math.floorDiv(yW, 8)) out = scale(out, 0.55f);
        return out;
    }

    static int grey(int y) {
        int v = Math.min(255, Math.max(0, (y + 64) * 255 / 384));
        return (v << 16) | (v << 8) | v;
    }

    static int scale(int rgb, float f) {
        int r = Math.min(255, Math.max(0, (int) (((rgb >> 16) & 0xFF) * f)));
        int g = Math.min(255, Math.max(0, (int) (((rgb >> 8) & 0xFF) * f)));
        int b = Math.min(255, Math.max(0, (int) ((rgb & 0xFF) * f)));
        return (rgb & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    private static final int[] RAMP_Y   = {    -64,       62,       70,      100,      140,      200,      320 };
    private static final int[] RAMP_RGB = { 0x2E4A2E, 0x4F8A3C, 0x7FB04F, 0xC8B56A, 0x9A7248, 0x8C8C8C, 0xFFFFFF };

    static int ramp(int y) {
        if (y <= RAMP_Y[0]) return RAMP_RGB[0];
        for (int i = 1; i < RAMP_Y.length; i++) {
            if (y <= RAMP_Y[i]) {
                float t = (y - RAMP_Y[i - 1]) / (float) (RAMP_Y[i] - RAMP_Y[i - 1]);
                return lerp(RAMP_RGB[i - 1], RAMP_RGB[i], t);
            }
        }
        return RAMP_RGB[RAMP_RGB.length - 1];
    }

    static int lerp(int a, int b, float t) {
        int r  = (int) (((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
        int g  = (int) (((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
        int bl = (int) ((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        return (r << 16) | (g << 8) | bl;
    }

}
