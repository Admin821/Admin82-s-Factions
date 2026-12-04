package com.admin82.factions.map;

import com.lowdragmc.lowdraglib2.gui.texture.ColorRectTexture;
import com.lowdragmc.lowdraglib2.gui.texture.IGuiTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import java.util.concurrent.atomic.AtomicInteger;

// Terrain map texture backing NativeImage

/**
 * Thin wrapper around a Minecraft {@link net.minecraft.client.renderer.texture.DynamicTexture}
 * that implements LDLib2's {@link IGuiTexture} interface by extending {@link
 * com.lowdragmc.lowdraglib2.gui.texture.ColorRectTexture}.
 * Callers write pixels with {@link #setPixel} then call {@link #upload} once per frame.
 */
@OnlyIn(Dist.CLIENT)
public final class TerrainMapTexture
        extends ColorRectTexture {

    private static final AtomicInteger TEXTURE_IDS = new AtomicInteger();

    private final com.mojang.blaze3d.platform.NativeImage image;
    private final DynamicTexture dynTex;
    private final ResourceLocation rl;
    private final int size;
    private float zoom = 1f;
    // Bounding box of pixels changed since the last upload (empty when max < min).
    private int dirtyMinX = Integer.MAX_VALUE, dirtyMinY = Integer.MAX_VALUE;
    private int dirtyMaxX = -1, dirtyMaxY = -1;

    public TerrainMapTexture(int size) {
        super(0x00000000); // transparent fill, parent's drawInternal is overridden below
        this.size  = size;
        this.image = new com.mojang.blaze3d.platform.NativeImage(
                com.mojang.blaze3d.platform.NativeImage.Format.RGBA, size, size, false);
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++)
                image.setPixelRGBA(x, y, abgr(0x404040)); // default: unloaded grey
        this.dynTex = new DynamicTexture(image);
        this.rl = Minecraft.getInstance()
                .getTextureManager().register("adminsfactions_terrainmap_" + TEXTURE_IDS.incrementAndGet(), dynTex);
    }

    /** Write one pixel; {@code rgb} is 24-bit 0x00RRGGBB. */
    public void setPixel(int x, int y, int rgb) {
        write(x, y, abgr(rgb));
    }

    /** Write a packed ABGR pixel, growing the dirty rectangle only if the value actually changes. */
    private void write(int x, int y, int packed) {
        if (image.getPixelRGBA(x, y) == packed) return;
        image.setPixelRGBA(x, y, packed);
        if (x < dirtyMinX) dirtyMinX = x;
        if (x > dirtyMaxX) dirtyMaxX = x;
        if (y < dirtyMinY) dirtyMinY = y;
        if (y > dirtyMaxY) dirtyMaxY = y;
    }

    /** Fill a rectangle (clamped to the texture) with a solid colour (0x00RRGGBB). */
    public void fillRect(int x, int y, int width, int height, int rgb) {
        int packed = abgr(rgb);
        int x2 = Math.min(size, x + width);
        int y2 = Math.min(size, y + height);
        for (int py = Math.max(0, y); py < y2; py++)
            for (int px = Math.max(0, x); px < x2; px++)
                write(px, py, packed);
    }

    /** Reset a rectangle to the unloaded-chunk grey. */
    public void clearRect(int x, int y, int width, int height) {
        fillRect(x, y, width, height, 0x404040);
    }

    /** Reset every pixel to the unloaded-chunk grey. */
    public void clear() {
        int grey = abgr(0x404040);
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++)
                write(x, y, grey);
    }

    /** Darken a pixel by ~50% to render a grid line without losing terrain colour. */
    private void darkenPixel(int x, int y) {
        int abgr = image.getPixelRGBA(x, y);
        int r  =  abgr        & 0xFF;
        int g  = (abgr >>  8) & 0xFF;
        int b  = (abgr >> 16) & 0xFF;
        write(x, y,
                (0xFF << 24) | ((b / 2) << 16) | ((g / 2) << 8) | (r / 2));
    }

    /** Draw a horizontal grid line at row {@code y}, columns [{@code x1}, {@code x2}]. */
    public void drawHLine(int y, int x1, int x2) {
        if (y < 0 || y >= size) return;
        for (int x = Math.max(0, x1); x <= Math.min(size - 1, x2); x++)
            darkenPixel(x, y);
    }

    /** Draw a vertical grid line at column {@code x}, rows [{@code y1}, {@code y2}]. */
    public void drawVLine(int x, int y1, int y2) {
        if (x < 0 || x >= size) return;
        for (int y = Math.max(0, y1); y <= Math.min(size - 1, y2); y++)
            darkenPixel(x, y);
    }

    /** Draw a horizontal line of solid colour (0x00RRGGBB). */
    private void fillHLine(int y, int x1, int x2, int rgb) {
        if (y < 0 || y >= size) return;
        int packed = abgr(rgb);
        for (int x = Math.max(0, x1); x <= Math.min(size - 1, x2); x++)
            write(x, y, packed);
    }

    /** Draw a vertical line of solid colour (0x00RRGGBB). */
    private void fillVLine(int x, int y1, int y2, int rgb) {
        if (x < 0 || x >= size) return;
        int packed = abgr(rgb);
        for (int y = Math.max(0, y1); y <= Math.min(size - 1, y2); y++)
            write(x, y, packed);
    }

    /** Paint a solid-colour inset border around the chunk tile at pixel (ix, iy),
     *  spanning fcs pixels square, with border thickness bpx pixels. */
    public void drawChunkBorder(int ix, int iy, int fcs, int rgb, int bpx) {
        for (int b = 0; b < bpx; b++) {
            fillHLine(iy + b,           ix, ix + fcs - 1, rgb); // top
            fillHLine(iy + fcs - 1 - b, ix, ix + fcs - 1, rgb); // bottom
            fillVLine(ix + b,           iy, iy + fcs - 1, rgb); // left
            fillVLine(ix + fcs - 1 - b, iy, iy + fcs - 1, rgb); // right
        }
    }

    /**
     * Push buffered pixels to the GPU.  Call once after all {@link #setPixel} calls.
     * Only the rectangle that actually changed since the last upload is sent; nothing is
     * uploaded when no pixel changed.
     */
    public void upload() {
        if (dirtyMaxX < dirtyMinX || dirtyMaxY < dirtyMinY) return;
        int x = dirtyMinX, y = dirtyMinY;
        int width = dirtyMaxX - dirtyMinX + 1, height = dirtyMaxY - dirtyMinY + 1;
        dirtyMinX = dirtyMinY = Integer.MAX_VALUE;
        dirtyMaxX = dirtyMaxY = -1;
        dynTex.bind();
        image.upload(0, x, y, x, y, width, height, false, false);
    }

    /** Draw the complete map image without the minimap crop or zoom. */
    public void drawFull(GuiGraphics gfx, float x, float y, float width, float height) {
        gfx.blit(rl, (int) x, (int) y, (int) width, (int) height,
                0f, 0f, size, size, size, size);
    }

    /** Release the registered GPU texture and its native image. */
    public void close() {
        Minecraft.getInstance().getTextureManager().release(rl);
    }

    /** Converts 0x00RRGGBB → the ABGR int expected by {@link com.mojang.blaze3d.platform.NativeImage#setPixelRGBA}. */
    private static int abgr(int rgb) {
        return (0xFF                << 24)  // alpha = opaque
             | ((rgb        & 0xFF) << 16)  // B → bits 16-23
             | (((rgb >> 8) & 0xFF) <<  8)  // G → bits  8-15
             | ( (rgb >> 16) & 0xFF       ); // R → bits  0-7
    }

    private float uOffset = 0;
    private float vOffset = 0;

    public void setSubPixelOffset(float subX, float subZ){
        this.uOffset = subX;
        this.vOffset = subZ;
    }

    public void setZoom(float zoom) {
        float maxZoom = (size - 16f) /16;
        this.zoom = Math.max(1.0f, Math.min(maxZoom, zoom));
    }

    @Override
    protected void drawInternal(GuiGraphics gfx,
            float mouseX, float mouseY, float screenX, float screenY,
            float elemW, float elemH, float partialTick) {
        float visibleTexels = size- 32f;
        float sampleSIze = (visibleTexels / zoom);
        // LDLib2 passes: (gfx, localMouseX, localMouseY, screenX, screenY, elemW, elemH, partialTick)
        // blit(rl, destX, destY, uOffset, vOffset, blitW, blitH, texW, texH)
        //gfx.blit(rl, (int) screenX, (int) screenY, 0f, 0f, (int) elemW, (int) elemH, size, size);

        float centerU = (visibleTexels / 2f) + uOffset;
        float centerV = (visibleTexels / 2f) + vOffset;

        float u0 = centerU - (sampleSIze / 2f);
        float v0 = centerV - (sampleSIze / 2f);

        gfx.blit(rl,
                (int) screenX, (int) screenY,
                (int) elemW, (int) elemH,
                u0, v0,
                (int) sampleSIze, (int) sampleSIze,
                size, size);
    }
}
