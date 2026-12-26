package com.zim.anchorshow.mixin;

import com.zim.anchorshow.AnchorShowClient;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Лок камеры: пока шоу якорей запущено, поворот обзора полностью у кода.
 * Мышь/движения мыши не крутят камеру — changeLookDirection для игрока гасится,
 * а нужный угол каждый тик выставляет AnchorShowClient.
 */
@Mixin(Entity.class)
public class LookLockMixin {

    @Inject(method = "changeLookDirection(DD)V", at = @At("HEAD"), cancellable = true)
    private void anchorshow$lockLook(double cursorDeltaX, double cursorDeltaY, CallbackInfo ci) {
        if (AnchorShowClient.shouldLockLook((Entity) (Object) this)) {
            ci.cancel();
        }
    }
}
