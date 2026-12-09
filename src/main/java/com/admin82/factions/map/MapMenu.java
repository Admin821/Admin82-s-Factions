package com.admin82.factions.map;

import com.admin82.factions.menu.UiKit;
import com.admin82.factions.screen.MapScreen;
import com.lowdragmc.lowdraglib2.gui.holder.IModularUIHolderMenu;
import com.lowdragmc.lowdraglib2.gui.texture.ColorRectTexture;
import com.lowdragmc.lowdraglib2.gui.ui.ModularUI;
import com.lowdragmc.lowdraglib2.gui.ui.UI;
import com.lowdragmc.lowdraglib2.gui.ui.UIElement;
import com.lowdragmc.lowdraglib2.gui.ui.elements.Button;
import com.lowdragmc.lowdraglib2.gui.ui.elements.ItemSlot;
import com.lowdragmc.lowdraglib2.gui.ui.elements.Label;
import com.lowdragmc.lowdraglib2.gui.ui.event.UIEvents;
import com.mojang.math.Axis;
import dev.vfyjxf.taffy.style.AlignContent;
import dev.vfyjxf.taffy.style.AlignItems;
import dev.vfyjxf.taffy.style.FlexDirection;
import dev.vfyjxf.taffy.style.TaffyPosition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.*;

import static com.admin82.factions.map.MapChunkManager.requestRegionLoad;

@OnlyIn(Dist.CLIENT)
public class MapMenu extends AbstractContainerMenu implements IModularUIHolderMenu {

    private static final int TILE_SIZE = 512;
    private static final int TILE_CHUNKS = TILE_SIZE / 16;
    private static final int MAX_TILES = 64;
    private static final long TILE_CACHE_TTL = 200;

    private final Map<Long, Tile> tiles = new HashMap<>();

    private final MapTileCache cache = new MapTileCache();
    private final MapViewport viewport = new MapViewport();
    @Nullable private ModularUI modularUI;
    private double centerX;
    private double centerZ;
    private double scale = 1.0;
    private int canvasWidth = 1;
    private int canvasHeight = 1;
    private boolean dragging;
    private float lastDragX;
    private float lastDragY;
    private long tickCount;

    private final UIElement waypointLayer = new UIElement();
    private final Map<String, UIElement> waypointElements = new HashMap<>();
    private String popupWaypointId;
    private UIElement waypointPopup;
    UIElement root;

    private UIElement createPopup;

    public MapMenu(int containerId, Player player) {
        super(null, containerId);
        centerX = player.getX();
        centerZ = player.getZ();
        viewport.centerX = player.getX();
        viewport.centerZ = player.getZ();
        setModularUI(createModularUI(player));
    }

    public static void open() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) return;
        Player player = mc.player;
        MapMenu menu = new MapMenu(UiKit.CLIENT_MENU_ID, player);
        player.containerMenu = menu;
        mc.setScreen(new MapScreen(menu, player.getInventory(), Component.translatable("gui.adminsfactions.world_map")));
    }

    @Override public @Nullable ModularUI getModularUI() { return modularUI; }
    @Override public void setModularUI(ModularUI modularUI) { this.modularUI = modularUI; }
    @Override public @Nullable ModularUI ldlib2$getModularUI() { return modularUI; }
    @Override public void ldlib2$setModularUI(ModularUI modularUI) { this.modularUI = modularUI; }
    @Override public @Nullable ItemSlot ldlib2$getItemSlot(Slot slot) { return null; }
    @Override public void ldlib2$addSlot(ItemSlot itemSlot) { }

    private ModularUI createModularUI(Player player) {
        root = new UIElement();
        root.layout(layout -> layout.widthPercent(100).heightPercent(100));
        root.style(style -> style.backgroundTexture(new MapPainter(this)));
        root.addEventListener(UIEvents.MOUSE_DOWN, event -> {
            closeWaypointPopup();
            closeCreatePopup();

            if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                dragging = true;
                lastDragX = event.x;
                lastDragY = event.y;
            }

            if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                int blockX = Math.toIntExact(Math.round(viewport.screenToWorldX(event.x)));
                int blockZ = Math.toIntExact(Math.round(viewport.screenToWorldZ(event.y)));
                openCreatePopup(blockX, blockZ);
            }
        });
        root.addEventListener(UIEvents.MOUSE_UP, event -> dragging = false);
        root.addEventListener(UIEvents.MOUSE_MOVE, event -> {
            if (!dragging) return;
            centerX -= (event.x - lastDragX) / scale;
            centerZ -= (event.y - lastDragY) / scale;
            viewport.centerX -= (event.x - lastDragX) / viewport.scale;
            viewport.centerZ -= (event.y - lastDragY) / viewport.scale;
            lastDragX = event.x;
            lastDragY = event.y;
            updateWaypoints();
        });
        root.addEventListener(UIEvents.MOUSE_WHEEL, event -> zoomAt(event.deltaY, event.x, event.y));
        root.addEventListener(UIEvents.TICK, event -> tickMap());


        waypointLayer.layout(layout -> layout
                .widthPercent(100)
                .heightPercent(100)
                .left(0)
                .top(0)
                .positionType(TaffyPosition.ABSOLUTE)
        );

        waypointLayer.setFocusable(false);

        root.addChild(waypointLayer);

        return ModularUI.of(UI.of(root), player);
    }

    private UIElement createWaypointElement(WaypointManager.Waypoint wp) {
        UIElement pin = new UIElement();
        pin.layout(layout -> layout
                .positionType(TaffyPosition.ABSOLUTE)
                .width(12)
                .height(12));

        pin.style(style -> style
                .backgroundTexture(new ColorRectTexture(wp.argbColor()))
                .tooltips(
                        Component.literal(wp.name()),
                        Component.literal("X: " + wp.x() + ", Z: " + wp.z())
                ));

        pin.addEventListener(UIEvents.MOUSE_DOWN, event -> {
            if (event.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
            event.stopPropagation(); // Prevent map drag from starting
            onWaypointClicked(wp);
        });

        return pin;
    }

    private void updateWaypoints() {
        Set<String> activeIds = new HashSet<>();

        for (WaypointManager.Waypoint wp : WaypointManager.queryFullscreen()) {
            double screenX = canvasWidth / 2.0 + (wp.x() - centerX) * scale;
            double screenY = canvasHeight / 2.0 + (wp.z() - centerZ) * scale;

            // Hide off-screen waypoints so they don't stick to edges or intercept clicks
            boolean onScreen = screenX >= -16 && screenX <= canvasWidth + 16
                    && screenY >= -16 && screenY <= canvasHeight + 16;

            UIElement el = waypointElements.computeIfAbsent(wp.id(), id -> {
                UIElement created = createWaypointElement(wp);
                waypointLayer.addChild(created);
                return created;
            });

            activeIds.add(wp.id());
            el.setDisplay(onScreen);
            if (onScreen) {
                // Center the 12x12 pin on the exact block coordinate
                float left = (float) (screenX - 6.0);
                float top = (float) (screenY - 6.0);
                el.layout(layout -> layout.left(left).top(top));
            }
        }

        // Remove deleted waypoints
        waypointElements.entrySet().removeIf(entry -> {
            if (!activeIds.contains(entry.getKey())) {
                waypointLayer.removeChild(entry.getValue());
                return true;
            }
            return false;
        });


        if (waypointPopup != null) {
            WaypointManager.Waypoint wp = WaypointManager.get(popupWaypointId);
            if (wp == null) { closeWaypointPopup(); return; }
            float left = (float) (canvasWidth / 2.0 + (wp.x() - centerX) * scale + 10);
            float top  = (float) (canvasHeight / 2.0 + (wp.z() - centerZ) * scale - 6);
            // clamp so it doesn't fall off the right/bottom edge
            float l = Math.max(0, Math.min(left, canvasWidth - 124));
            float t = Math.max(0, Math.min(top, canvasHeight - 110));
            waypointPopup.layout(layout -> layout.left(l).top(t));
        }
    }

    private static final int[] WAYPOINT_COLORS = {
            0xFF33B5E5, 0xFFE53935, 0xFF43A047, 0xFFFDD835, 0xFFFB8C00, 0xFF8E24AA, 0xFFFFFFFF
    };

    private void openCreatePopup(int blockX, int blockZ) {
        closeWaypointPopup();
        closeCreatePopup();
        dragging = false;

        // draft values, only turned into a waypoint when "Create" is pressed
        String[] name = {""};
        int[] color = {WAYPOINT_COLORS[0]};

        // fullscreen backdrop: covers the whole map and eats all input
        UIElement overlay = new UIElement();
        overlay.layout(l -> l.positionType(TaffyPosition.ABSOLUTE)
                .left(0).top(0).widthPercent(100).heightPercent(100)
                .flexDirection(FlexDirection.COLUMN)
                .justifyContent(AlignContent.CENTER)   // vertical centring
                .alignItems(AlignItems.CENTER));       // horizontal centring
        UiKit.background(overlay, 0xA0000000);
        overlay.addEventListener(UIEvents.MOUSE_DOWN, e -> {
            e.stopPropagation();
            closeCreatePopup();                        // click outside the panel = cancel
        });
        overlay.addEventListener(UIEvents.MOUSE_WHEEL, e -> e.stopPropagation());
        overlay.addEventListener(UIEvents.MOUSE_MOVE, e -> e.stopPropagation());

        // the actual form, no longer absolute: the overlay centres it
        UIElement panel = new UIElement();
        panel.layout(l -> l.width(200).flexDirection(FlexDirection.COLUMN).gapAll(4).paddingAll(8));
        UiKit.background(panel, 0xF0101010);
        panel.addEventListener(UIEvents.MOUSE_DOWN, e -> e.stopPropagation());
        panel.addEventListener(UIEvents.MOUSE_WHEEL, e -> e.stopPropagation());

        var nameField = UiKit.textField("Name");
        nameField.bindObserver(v -> name[0] = v);
        nameField.layout(l -> l.height(16));

        // colour swatches
        UIElement swatches = new UIElement();
        swatches.layout(l -> l.flexDirection(FlexDirection.ROW).gapAll(2));
        Label preview = new Label();
        preview.setText("New waypoint");
        for (int c : WAYPOINT_COLORS) {
            UIElement swatch = new UIElement();
            swatch.layout(l -> l.width(12).height(12));
            swatch.style(s -> s.backgroundTexture(new ColorRectTexture(c)));
            swatch.addEventListener(UIEvents.MOUSE_DOWN, e -> {
                color[0] = c;
                preview.style(s -> s.backgroundTexture(new ColorRectTexture(c)));
            });
            swatches.addChild(swatch);
        }

        Button create = new Button().setText("Create").setOnClick(e -> {
            String finalName = name[0] == null || name[0].isBlank()
                    ? "Waypoint (" + blockX + ", " + blockZ + ")"
                    : name[0].trim();
            createWaypointAt(finalName, color[0], blockX, blockZ);
            closeCreatePopup();
        });
        Button cancel = new Button().setText("Cancel").setOnClick(e -> closeCreatePopup());

        panel.addChildren(preview,
                new Label().setText("§7X: " + blockX + "  Z: " + blockZ),
                nameField, swatches, create, cancel);

        overlay.addChild(panel);
        createPopup = overlay;
        root.addChild(overlay);
    }

    private void closeCreatePopup() {
        if (createPopup != null) root.removeChild(createPopup);
        createPopup = null;
    }

    private void onWaypointClicked(WaypointManager.Waypoint wp) {
        closeWaypointPopup();
        popupWaypointId = wp.id();

        UIElement panel = new UIElement();
        panel.layout(l -> l.positionType(TaffyPosition.ABSOLUTE)
                .width(120).flexDirection(FlexDirection.COLUMN).gapAll(2).paddingAll(4));
        UiKit.background(panel, 0xE0101010);

        // Swallow clicks/scroll so the map underneath doesn't drag, zoom or create a waypoint
        panel.addEventListener(UIEvents.MOUSE_DOWN, e -> e.stopPropagation());
        panel.addEventListener(UIEvents.MOUSE_WHEEL, e -> e.stopPropagation());

        var nameField = UiKit.textField("Name");
        nameField.setValue(wp.name());
        nameField.bindObserver(v -> WaypointManager.update(wp.id(),
                cur -> cur.withAppearance(v, cur.displayLetter(), cur.argbColor(), cur.maxVisibilityRange())));
        nameField.layout(l -> l.height(16));

        Button center = new Button().setText("Center map").setOnClick(e -> {
            centerX = wp.x();
            centerZ = wp.z();
            viewport.centerX = wp.x();
            viewport.centerZ = wp.z();
        });
        Button delete = new Button().setText("§cDelete").setOnClick(e -> {
            WaypointManager.remove(wp.id());
            closeWaypointPopup();
        });
        Button close = new Button().setText("Close").setOnClick(e -> closeWaypointPopup());

        panel.addChildren(new Label().setText("§l" + wp.name()),
                new Label().setText("§7X: " + wp.x() + "  Z: " + wp.z()),
                nameField, center, delete, close);

        waypointPopup = panel;
        root.addChild(panel);          // or popupLayer.addChild(panel)
        updateWaypoints();             // positions it immediately
    }

    private void closeWaypointPopup() {
        if (waypointPopup != null) root.removeChild(waypointPopup);
        waypointPopup = null;
        popupWaypointId = null;
    }

    private double screenToWorldX(double screenX) {
        return (centerX + (screenX - canvasWidth / 2.0) / scale);
    }

    private double screenToWorldZ(double screenY) {
        return (centerZ + (screenY - canvasHeight / 2.0) / scale);
    }

    private void createWaypointAt(String name, int color, int blockX, int blockZ) {
        WaypointManager.Waypoint created = WaypointManager.Waypoint.create(name, '\0', color, blockX, 100, blockZ, 0);
        WaypointManager.put(created);
        updateWaypoints();
    }

    private void zoomAt(double direction, double mouseX, double mouseY) {
        if (direction == 0) return;
        viewport.clampScale();
        double oldScale = viewport.scale;
        double minScale = viewport.minimumScale();
        //scale = direction > 0 ? Math.min(16.0, scale * 1.25) : Math.max(minScale, scale / 1.25);
        viewport.scale = direction > 0 ? Math.min(16.0, viewport.scale * 1.25) : Math.max(minScale, viewport.scale / 1.25);
        if (viewport.scale == oldScale) return;
        //centerX += (mouseX - canvasWidth / 2.0) * (1.0 / oldScale - 1.0 / scale);
        //centerZ += (mouseY - canvasHeight / 2.0) * (1.0 / oldScale - 1.0 / scale);
        viewport.centerX += (mouseX - viewport.canvasWidth / 2.0) * (1.0 / oldScale - 1.0 / viewport.scale);
        viewport.centerZ += (mouseY - viewport.canvasHeight / 2.0) * (1.0 / oldScale - 1.0 / viewport.scale);
        updateWaypoints();
    }

    private double minimumScale() {
        double guiScale = Minecraft.getInstance().getWindow().getGuiScale();
        return 0.5 / Math.max(1.0, guiScale);
    }

    private void clampScale() {
        scale = Math.max(minimumScale(), Math.min(16.0, scale));
    }

    private void tickMap() {
        cache.refresh(viewport);
        //tickCount++;
        Minecraft mc = Minecraft.getInstance();
        if (dragging && GLFW.glfwGetMouseButton(mc.getWindow().getWindow(), GLFW.GLFW_MOUSE_BUTTON_LEFT) != GLFW.GLFW_PRESS) {
            dragging = false;
        }
        //clampScale();
        //
        //List<TilePosition> visible = visibleTiles();
        //Set<Long> visibleKeys = new HashSet<>();
        //for (TilePosition position : visible) {
        //    long key = tileKey(position.x(), position.z());
        //    visibleKeys.add(key);
        //    Tile tile = tiles.get(key);
        //    refreshTile(position);
        //    if (tile != null) tile.lastSeenTick = tickCount;
        //}
        ////if (!visible.isEmpty()) {
        ////    TilePosition position = visible.get(Math.floorMod(refreshCursor, visible.size()));
        ////    refreshCursor = (refreshCursor + 1) % visible.size();
        ////    refreshTile(position);
        ////}
        //evictTiles(visibleKeys);
        updateWaypoints();
    }

    private List<TilePosition> visibleTiles() {
        double halfWidth = Math.max(1, canvasWidth) / (2.0 * scale);
        double halfHeight = Math.max(1, canvasHeight) / (2.0 * scale);
        long minX = tileCoordinate(centerX - halfWidth);
        long maxX = tileCoordinate(centerX + halfWidth);
        long minZ = tileCoordinate(centerZ - halfHeight);
        long maxZ = tileCoordinate(centerZ + halfHeight);
        List<TilePosition> positions = new ArrayList<>();
        for (long tileZ = minZ; tileZ <= maxZ; tileZ++) {
            for (long tileX = minX; tileX <= maxX; tileX++) {
                positions.add(new TilePosition((int) tileX, (int) tileZ));
            }
        }
        double centerTileX = Math.floor(centerX / TILE_SIZE);
        double centerTileZ = Math.floor(centerZ / TILE_SIZE);
        positions.sort(Comparator.comparingDouble(position -> Math.hypot(
                position.x() - centerTileX, position.z() - centerTileZ)));
        return positions;
    }

    private static long tileCoordinate(double blockCoordinate) {
        return Math.floorDiv((long) Math.floor(blockCoordinate), TILE_SIZE);
    }

    private static long tileKey(int tileX, int tileZ) {
        return ((long) tileX << 32) | (tileZ & 0xFFFFFFFFL);
    }

    private void refreshTile(TilePosition position) {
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

    @Override public void removed(Player player) {
        super.removed(player);
        dragging = false;
        releaseTextures();
    }

    @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }
    @Override public boolean stillValid(Player player) { return true; }

    private static final class Tile {
        private final long key;
        @Nullable
        private TerrainMapTexture texture;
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

    private record TilePosition(int x, int z) { }

    private static final class MapPainter extends ColorRectTexture {
        private final MapMenu menu;

        private MapPainter(MapMenu menu) {
            super(0xFF404040);
            this.menu = menu;
        }

        @Override
        protected void drawInternal(GuiGraphics gfx, float mouseX, float mouseY, float x, float y,
                                    float width, float height, float partialTick) {
            //menu.canvasWidth = Math.max(1, (int) width);
            //menu.canvasHeight = Math.max(1, (int) height);
            menu.viewport.canvasWidth = Math.max(1, (int) width);
            menu.viewport.canvasHeight = Math.max(1, (int) height);
            //menu.clampScale();
            menu.viewport.clampScale();
            MapRenderer.draw(gfx, menu.cache, menu.viewport, x, y, width, height, partialTick);
            int left = (int) x;
            int top = (int) y;
            //int right = (int) Math.ceil(x + width);
            //int bottom = (int) Math.ceil(y + height);
            //long baseTileX = menu.tileCoordinate(menu.centerX);
            //long baseTileZ = menu.tileCoordinate(menu.centerZ);
            //double offsetX = menu.centerX - baseTileX * TILE_SIZE;
            //double offsetZ = menu.centerZ - baseTileZ * TILE_SIZE;
            //
            //gfx.fill(left, top, right, bottom, 0xFF404040);
            //gfx.enableScissor(left, top, right, bottom);
            //
            //gfx.pose().pushPose();
            //gfx.pose().translate(x + width / 2.0 - offsetX * menu.scale,
            //        y + height / 2.0 - offsetZ * menu.scale, 0);
            //gfx.pose().scale((float) menu.scale, (float) menu.scale, 1);
            //for (TilePosition position : menu.visibleTiles()) {
            //    Tile tile = menu.tiles.get(tileKey(position.x(), position.z()));
            //    if (tile != null && tile.texture != null) {
            //        tile.texture.drawFull(gfx, (position.x() - baseTileX) * TILE_SIZE,
            //                (position.z() - baseTileZ) * TILE_SIZE, TILE_SIZE, TILE_SIZE);
            //    }
            //}
            //gfx.pose().popPose();
            //
            //Player player = Minecraft.getInstance().player;
            //if (player != null) {
            //    double markerX = x + width / 2.0 + (player.getX() - menu.centerX) * menu.scale;
            //    double markerY = y + height / 2.0 + (player.getZ() - menu.centerZ) * menu.scale;
            //    if (markerX >= x - 5 && markerX <= x + width + 5 && markerY >= y - 5 && markerY <= y + height + 5) {
            //        gfx.pose().pushPose();
            //        gfx.pose().translate(markerX, markerY, 10f);
            //        gfx.pose().mulPose(Axis.ZP.rotationDegrees(player.getViewYRot(partialTick)));
            //        gfx.fill(-2, -3, 2, 2, 0xFF000000);
            //        gfx.fill(-1, -4, 1, 3, 0xFF000000);
            //        gfx.fill(-1, -2, 1, 2, 0xFFFFFFFF);
            //        gfx.fill(0, 2, 1, 3, 0xFFFF3333);
            //        gfx.pose().popPose();
            //    }
            //}
            //gfx.disableScissor();

            if (mouseX >= x && mouseY >= y && mouseX < x + width && mouseY < y + height) {
                long blockX = (long) Math.floor(menu.centerX + (mouseX - x - width / 2.0) / menu.scale);
                long blockZ = (long) Math.floor(menu.centerZ + (mouseY - y - height / 2.0) / menu.scale);
                String coordinates = "X: " + blockX + "  Z: " + blockZ;
                var font = Minecraft.getInstance().font;
                int boxLeft = left + 8;
                int boxTop = top + 8;
                gfx.fill(boxLeft - 4, boxTop - 3, boxLeft + font.width(coordinates) + 4, boxTop + 11, 0xA0000000);
                gfx.drawString(font, coordinates, boxLeft, boxTop, 0xFFFFFFFF, false);
            }
        }
    }
}
