package com.zim.anchorshow.mixin;

import com.zim.anchorshow.AnchorShowClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Анти-кнокбек на уровне пакета: пока шоу включено, выбрасываем
 * EntityVelocityUpdateS2CPacket про нашего игрока (удар мечом, отдача,
 * отбрасывание от мобов). Пакет про других сущностей проходит как обычно.
 *
 * Сигнатура пакета одинаковая в 1.21.4 и 1.21.11, поэтому миксин общий.
 */
@Mixin(ClientPlayNetworkHandler.class)
public class VelocityPacketMixin {

    @Inject(method = "onEntityVelocityUpdate", at = @At("HEAD"), cancellable = true)
    private void anchorshow$cancelKnockbackPacket(EntityVelocityUpdateS2CPacket packet, CallbackInfo ci) {
        if (AnchorShowClient.shouldBlockVelocityPacket(packet.getEntityId())) {
            ci.cancel();
        }
    }
}
