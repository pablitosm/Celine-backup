package es.hinata.celine.backup.mixin;

import es.hinata.celine.backup.CelineBackup;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The first step of the game, with the world open, and the moment before it closes. */
@Mixin(MinecraftServer.class)
abstract class ServerMixin {
    @Unique private boolean celineBackup$began;

    @Inject(method = "tickServer", at = @At("HEAD"))
    private void celineBackup$tick(BooleanSupplier hasTime, CallbackInfo info) {
        if (celineBackup$began) return;
        celineBackup$began = true;
        CelineBackup.running((MinecraftServer) (Object) this);
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void celineBackup$stop(CallbackInfo info) { CelineBackup.stopping(); }
}
