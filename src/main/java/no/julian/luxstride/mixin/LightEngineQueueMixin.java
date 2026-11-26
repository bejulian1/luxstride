package no.julian.luxstride.mixin;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import no.julian.luxstride.config.LuxStrideConfig;
import no.julian.luxstride.engine.FastLightPropagation;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.BlockLightSectionStorage;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LightEngine.class)
abstract class LightEngineQueueMixin {
    @Shadow @Final protected LayerLightSectionStorage<?> storage;
    @Shadow @Final private LongOpenHashSet blockNodesToCheck;

    @Shadow
    protected abstract LightChunk getChunk(int x, int z);

    @Unique private FastLightPropagation luxstride$propagation;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void luxstride$createQueues(CallbackInfo ci) {
        LightEngine<?, ?> engine = (LightEngine<?, ?>) (Object) this;
        if ((engine instanceof BlockLightEngine && storage.getClass() == BlockLightSectionStorage.class)
            || (engine instanceof SkyLightEngine && storage.getClass() == SkyLightSectionStorage.class)) {
            luxstride$propagation = new FastLightPropagation(
                (PropagationStorageAccessor) storage,
                engine instanceof SkyLightEngine ? (SkyPropagationInvoker) engine : null,
                this::getChunk, LuxStrideConfig.get()
            );
        }
    }

    @Inject(method = "enqueueDecrease", at = @At("HEAD"), cancellable = true)
    private void luxstride$enqueueDecrease(long pos, long entry, CallbackInfo ci) {
        if (luxstride$propagation != null) {
            luxstride$propagation.decreases().add(pos, entry);
            ci.cancel();
        }
    }

    @Inject(method = "enqueueIncrease", at = @At("HEAD"), cancellable = true)
    private void luxstride$enqueueIncrease(long pos, long entry, CallbackInfo ci) {
        if (luxstride$propagation != null) {
            luxstride$propagation.increases().add(pos, entry);
            ci.cancel();
        }
    }

    @Inject(method = "hasLightWork", at = @At("HEAD"), cancellable = true)
    private void luxstride$checkQueues(CallbackInfoReturnable<Boolean> cir) {
        FastLightPropagation propagation = luxstride$propagation;
        if (propagation != null && !(propagation.decreases().isEmpty() && propagation.increases().isEmpty())) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "runLightUpdates", at = @At("HEAD"))
    private void luxstride$checkSkyNodes(CallbackInfoReturnable<Integer> cir) {
        if (luxstride$propagation != null) {
            luxstride$propagation.checkSkyNodes(blockNodesToCheck);
        }
    }

    @Inject(method = "propagateDecreases", at = @At("HEAD"), cancellable = true)
    private void luxstride$drainDecreases(CallbackInfoReturnable<Integer> cir) {
        if (luxstride$propagation != null) {
            cir.setReturnValue(luxstride$propagation.drainDecreases());
        }
    }

    @Inject(method = "propagateIncreases", at = @At("HEAD"), cancellable = true)
    private void luxstride$drainIncreases(CallbackInfoReturnable<Integer> cir) {
        if (luxstride$propagation != null) {
            cir.setReturnValue(luxstride$propagation.drainIncreases());
        }
    }
}
