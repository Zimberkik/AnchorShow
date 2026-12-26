package com.zim.anchorshow;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * Версионные мелочи для Minecraft 1.21.4.
 * В 1.21.4 категория кейбинда — обычная строка, а слот хотбара — публичное поле.
 */
public final class VersionCompat {

    private VersionCompat() {
    }

    public static KeyBinding registerToggleKey() {
        return KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.anchorshow.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                "category.anchorshow"
        ));
    }

    public static void setSelectedSlot(ClientPlayerEntity player, int slot) {
        if (player.getInventory().selectedSlot == slot) return;
        player.getInventory().selectedSlot = slot;
        player.networkHandler.sendPacket(new UpdateSelectedSlotC2SPacket(slot));
    }

    // HUD-надпись сверху по центру (1.21.4: HudRenderCallback)
    public static void registerHud() {
        HudRenderCallback.EVENT.register((context, tickCounter) -> drawRefill(context));
    }

    private static void drawRefill(DrawContext context) {
        MinecraftClient mc = MinecraftClient.getInstance();
        List<Text> lines = ItemRefill.hudLines(mc);
        if (lines.isEmpty()) return;
        TextRenderer tr = mc.textRenderer;
        int y = 4;
        for (Text line : lines) {
            int x = (context.getScaledWindowWidth() - tr.getWidth(line)) / 2;
            context.drawText(tr, line, x, y, 0xFFFFFFFF, true);
            y += 10;
        }
    }

    // Кликабельный текст: в 1.21.4 ClickEvent/HoverEvent — обычные классы с Action + value
    public static MutableText clickable(MutableText text, String command, String hint) {
        return text.styled(style -> style
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Text.literal(hint))));
    }

    // Мгновенный разворот: клиент + пакет поворота, чтобы сервер видел сторону сразу
    public static void sendLook(ClientPlayerEntity player, float yaw, float pitch) {
        player.setYaw(yaw);
        player.setPitch(pitch);
        player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                yaw, pitch, player.isOnGround(), false));
    }
}
