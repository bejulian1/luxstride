package no.julian.luxstride.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import no.julian.luxstride.diag.LuxStrideStats;
import no.julian.luxstride.engine.SkySectionIndex;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ChunkSkyLightSources.class)
abstract class ChunkSkyLightSourcesMixin {
    @Shadow @Final private int minY;

    @WrapOperation(
        method = "fillFrom(Lnet/minecraft/world/level/chunk/ChunkAccess;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/ChunkSkyLightSources;findLowestSourceY(Lnet/minecraft/world/level/chunk/ChunkAccess;III)I"),
        require = 1, allow = 1
    )
    private int luxstride$scanColumn(ChunkSkyLightSources sources, ChunkAccess chunk, int top, int x, int z,
                                     Operation<Integer> original, @Share("skySections") LocalRef<SkySectionIndex> scratch) {
        if (chunk.getClass() != ProtoChunk.class && chunk.getClass() != LevelChunk.class) {
            return original.call(sources, chunk, top, x, z);
        }
        SkySectionIndex index = scratch.get();
        if (index == null) {
            index = new SkySectionIndex();
            scratch.set(index);
        }
        boolean alreadyJumped = index.didJump();
        int lowest = index.findLowestSourceY(chunk, top, x, z, minY);
        if (!alreadyJumped && index.didJump()) {
            LuxStrideStats.recordSkyAirSectionJump();
        }
        return lowest;
    }
}
