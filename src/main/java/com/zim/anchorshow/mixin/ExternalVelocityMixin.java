package com.zim.anchorshow.mixin;

import com.zim.anchorshow.AnchorShowClient;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Анти-кнокбек 2.0: в 1.21.x отброс от взрыва приходит НЕ пакетом velocity,
 * а внутри ExplosionS2CPacket:
 *
 *   packet.playerKnockback().ifPresent(this.client.player::addVelocityInternal);
 *
 * Поэтому гасим сам addVelocityInternal у игрока, пока шоу включено.
 * Тут же ловятся любые внешние добавки скорости: толчки сущностей, удочка,
 * поршни, отдача — всё, что идёт через addVelocityInternal.
 *
 * Собственная физика игрока (ходьба, прыжок, гравитация) идёт через
 * setVelocity в travel() и не затрагивается.
 *
 * Выключил шоу — миксин сразу мёртвый (проверка только на running),
 * никакой физики не меняется, в мультиплеере ничего не ловится.
 */
@Mixin(Entity.class)
public class ExternalVelocityMixin {

    @Inject(method = "addVelocityInternal", at = @At("HEAD"), cancellable = true)
    private void anchorshow$blockExternalVelocity(Vec3d velocity, CallbackInfo ci) {
        if (AnchorShowClient.shouldBlockExternalVelocity((Entity) (Object) this)) {
            ci.cancel();
        }
    }
}
