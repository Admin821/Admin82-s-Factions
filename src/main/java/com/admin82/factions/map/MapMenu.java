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

@OnlyIn(Dist.CLIENT)
public class MapMenu extends AbstractContainerMenu implements IModularUIHolderMenu {

    private final MapTileCache cache = new MapTileCache();
    private final MapViewport viewport = new MapViewport();
    @Nullable private ModularUI modularUI;
    private boolean dragging;
    private float lastDragX;
    private float lastDragY;

    private final UIElement waypointLayer = new UIElement();
    private final Map<String, UIElement> waypointElements = new HashMap<>();
    private String popupWaypointId;
    private UIElement waypointPopup;
    UIElement root;

    private UIElement createPopup;

    public MapMenu(int containerId, Player player) {
        super(null, containerId);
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
            double screenX = viewport.canvasWidth / 2.0 + (wp.x() - viewport.centerX) * viewport.scale;
            double screenY = viewport.canvasHeight / 2.0 + (wp.z() - viewport.centerZ) * viewport.scale;

            // Hide off-screen waypoints so they don't stick to edges or intercept clicks
            boolean onScreen = screenX >= -16 && screenX <= viewport.canvasWidth + 16
                    && screenY >= -16 && screenY <= viewport.canvasHeight + 16;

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
            float left = (float) (viewport.canvasWidth / 2.0 + (wp.x() - viewport.centerX) * viewport.scale + 10);
            float top  = (float) (viewport.canvasHeight / 2.0 + (wp.z() - viewport.centerZ) * viewport.scale - 6);
            // clamp so it doesn't fall off the right/bottom edge
            float l = Math.max(0, Math.min(left, viewport.canvasWidth - 124));
            float t = Math.max(0, Math.min(top, viewport.canvasHeight - 110));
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
        viewport.scale = direction > 0 ? Math.min(16.0, viewport.scale * 1.25) : Math.max(minScale, viewport.scale / 1.25);
        if (viewport.scale == oldScale) return;
        viewport.centerX += (mouseX - viewport.canvasWidth / 2.0) * (1.0 / oldScale - 1.0 / viewport.scale);
        viewport.centerZ += (mouseY - viewport.canvasHeight / 2.0) * (1.0 / oldScale - 1.0 / viewport.scale);
        updateWaypoints();
    }

    private void tickMap() {
        cache.refresh(viewport);
        Minecraft mc = Minecraft.getInstance();
        if (dragging && GLFW.glfwGetMouseButton(mc.getWindow().getWindow(), GLFW.GLFW_MOUSE_BUTTON_LEFT) != GLFW.GLFW_PRESS) {
            dragging = false;
        }
        updateWaypoints();
    }

    @Override public void removed(Player player) {
        super.removed(player);
        dragging = false;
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

    private static final class MapPainter extends ColorRectTexture {
        private final MapMenu menu;

        private MapPainter(MapMenu menu) {
            super(0xFF404040);
            this.menu = menu;
        }

        @Override
        protected void drawInternal(GuiGraphics gfx, float mouseX, float mouseY, float x, float y,
                                    float width, float height, float partialTick) {
            menu.viewport.canvasWidth = Math.max(1, (int) width);
            menu.viewport.canvasHeight = Math.max(1, (int) height);
            menu.viewport.clampScale();
            MapRenderer.draw(gfx, menu.cache, menu.viewport, x, y, width, height, partialTick);
            int left = (int) x;
            int top = (int) y;

            if (mouseX >= x && mouseY >= y && mouseX < x + width && mouseY < y + height) {
                long blockX = (long) Math.floor(menu.viewport.centerX + (mouseX - x - width / 2.0) / menu.viewport.scale);
                long blockZ = (long) Math.floor(menu.viewport.centerZ + (mouseY - y - height / 2.0) / menu.viewport.scale);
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
