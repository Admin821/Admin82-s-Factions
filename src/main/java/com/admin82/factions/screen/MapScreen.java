package com.admin82.factions.screen;

import com.admin82.factions.map.ClientHudEvents;
import com.admin82.factions.map.MapMenu;
import com.lowdragmc.lowdraglib2.gui.ui.ModularUI;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/** Full-screen wrapper for the client-only world map. */
public class MapScreen extends AbstractContainerScreen<MapMenu> {

    public MapScreen(MapMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
    }

    @Override
    public void init() {
        imageWidth = width;
        imageHeight = height;
        super.init();
        ModularUI ui = menu.getModularUI();
        if (ui != null) ui.init(width, height);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (ClientHudEvents.OPEN_MAP_KEY.matches(keyCode, scanCode)) {
            while (ClientHudEvents.OPEN_MAP_KEY.consumeClick()) { }
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {}
    @Override protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {}
}