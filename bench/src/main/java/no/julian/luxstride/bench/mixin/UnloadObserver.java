package no.julian.luxstride.bench.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import no.julian.luxstride.bench.ReloadProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
abstract class UnloadObserver {
    @Inject(method="unload(Lnet/minecraft/world/level/chunk/LevelChunk;)V",at=@At("RETURN"))
    private void bench$unload(LevelChunk chunk,CallbackInfo ci) {
        ReloadProbe.unloaded((ServerLevel)(Object)this,chunk);
    }
}
