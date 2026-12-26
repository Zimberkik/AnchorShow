package com.zim.anchorshow;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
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
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * Версионные мелочи для Minecraft 1.21.11.
 * Тут категория кейбинда — объект KeyBinding.Category, а слот хотбара — поле с геттером/сеттером.
 */
public final class VersionCompat {

    // Лейбл берётся из перевода "key.category.anchorshow.main"
    private static final KeyBinding.Category CATEGORY =
            KeyBinding.Category.create(Identifier.of("anchorshow", "main"));

    private VersionCompat() {
    }

    public static KeyBinding registerToggleKey() {
        return KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.anchorshow.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                CATEGORY
        ));
    }

    public static void setSelectedSlot(ClientPlayerEntity player, int slot) {
        if (player.getInventory().getSelectedSlot() == slot) return;
        player.getInventory().setSelectedSlot(slot);
        player.networkHandler.sendPacket(new UpdateSelectedSlotC2SPacket(slot));
    }

    // HUD-надпись сверху по центру (1.21.11: HudElementRegistry)
    public static void registerHud() {
        HudElementRegistry.addLast(Identifier.of("anchorshow", "refill"), (context, tickCounter) -> drawRefill(context));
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

    // Кликабельный текст: в 1.21.11 ClickEvent/HoverEvent — интерфейсы с record'ами
    public static MutableText clickable(MutableText text, String command, String hint) {
        return text.styled(style -> style
                .withClickEvent(new ClickEvent.RunCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(Text.literal(hint))));
    }

    // Мгновенный разворот: клиент + пакет поворота, чтобы сервер видел сторону сразу
    public static void sendLook(ClientPlayerEntity player, float yaw, float pitch) {
        player.setYaw(yaw);
        player.setPitch(pitch);
        player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                yaw, pitch, player.isOnGround(), false));
    }
}
