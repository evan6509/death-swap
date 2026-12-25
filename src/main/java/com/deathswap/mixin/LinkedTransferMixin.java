package com.deathswap.mixin;

import com.deathswap.LinkedHardcore;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Optional target. A recovered transfer can arrive without a local death event.
@Pseudo
@Mixin(targets = "dev.linkedhardcore.fabric.death.TransferCountdown", remap = false)
public abstract class LinkedTransferMixin {
    @Inject(method = {"waitForServer", "start"}, at = @At("HEAD"), remap = false)
    private void deathswap$closeSource(MinecraftServer server, CallbackInfo ci) {
        LinkedHardcore.transfer(server);
    }

    @Inject(method = "respawnOnJoin", at = @At("HEAD"), cancellable = true, remap = false)
    private void deathswap$protectSource(ServerPlayer player, CallbackInfo ci) {
        if (LinkedHardcore.protect(player)) ci.cancel();
    }
}
