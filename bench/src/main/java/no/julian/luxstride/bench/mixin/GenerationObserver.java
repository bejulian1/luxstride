package no.julian.luxstride.bench.mixin;

import net.minecraft.server.level.*;
import no.julian.luxstride.bench.GenerationWatch;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkGenerationTask.class)
abstract class GenerationObserver {
    @Shadow @Final private GeneratingChunkMap chunkMap;
    @Inject(method="<init>",at=@At("RETURN"))
    private void bench$open(CallbackInfo ci) { GenerationWatch.change(chunkMap,1); }
    @Inject(method="releaseClaim",at=@At("RETURN"))
    private void bench$close(CallbackInfo ci) { GenerationWatch.change(chunkMap,-1); }
}
