package no.julian.luxstride.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.function.BiConsumer;
import no.julian.luxstride.diag.LuxStrideStats;
import no.julian.luxstride.engine.BlockSourceScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BlockLightEngine.class)
abstract class BlockLightEngineMixin<M extends DataLayerStorageMap<M>, S extends LayerLightSectionStorage<M>>
    extends LightEngine<M, S> {

    protected BlockLightEngineMixin(LightChunkGetter chunkSource, S storage) {
        super(chunkSource, storage);
    }

    @WrapOperation(
        method = "propagateLightSources(Lnet/minecraft/world/level/ChunkPos;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/LightChunk;findBlockLightSources(Ljava/util/function/BiConsumer;)V"),
        require = 1, allow = 1
    )
    private void luxstride$scanBlockSources(
        LightChunk chunk, BiConsumer<BlockPos, BlockState> callback, Operation<Void> original
    ) {
        if (chunk.getClass() != LevelChunk.class && chunk.getClass() != ProtoChunk.class) {
            original.call(chunk, callback);
            return;
        }
        BlockSourceScanner.scan((ChunkAccess) chunk, (pos, emission, emptyShape) ->
            enqueueIncrease(pos.asLong(), QueueEntry.increaseLightFromEmission(emission, emptyShape))
        );
        LuxStrideStats.recordBlockSourceFastScan();
    }
}
