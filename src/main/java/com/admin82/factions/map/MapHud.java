package com.admin82.factions.map;

import com.lowdragmc.lowdraglib2.gui.texture.IGuiTexture;
import com.lowdragmc.lowdraglib2.gui.ui.ModularUI;
import com.lowdragmc.lowdraglib2.gui.ui.UI;
import com.lowdragmc.lowdraglib2.gui.ui.UIElement;
import dev.vfyjxf.taffy.style.TaffyPosition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;

public class MapHud {

    public static IGuiTexture SQUARE_TEXTURE = new IGuiTexture() {
        @Override public void draw(GuiGraphics gfx, float mouseX, float mouseY, float x, float y, float width, float height, float partialTicks) {
            MapRenderer.draw(gfx, viewport, x, y, width, height, partialTicks);
        }
    };
    private static ModularUI hudUi;
    private static MapViewport viewport = new MapViewport();
    static {
        viewport.scale = 128/480.0;
        viewport.canvasWidth = 128;
        viewport.canvasHeight = 128;
    }

    public static ModularUI getOrCreate() {
        if (hudUi == null) {
            var root = new UIElement()
                    .layout(layout -> {
                        layout.widthPercent(100);
                        layout.heightPercent(100);
                    });

            var square = new UIElement()
                    .layout(layout -> {
                        layout.positionType(TaffyPosition.ABSOLUTE);
                        layout.top(0);
                        layout.right(0);
                        layout.width(128);
                        layout.height(128);
                    })
                    .style(style -> style.backgroundTexture(SQUARE_TEXTURE));

            root.addChild(square);
            hudUi = ModularUI.of(UI.of(root));
            hudUi.init(1, 1); // Initialized before first resize
        }
        return hudUi;
    }

    static void tick(){
        Player player = Minecraft.getInstance().player;
        if (player == null)
            return;
        viewport.centerX = player.getX();
        viewport.centerZ = player.getZ();
        MapTileCache.refresh(viewport);
    }

}
