package no.julian.luxstride.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import no.julian.luxstride.diag.LuxStrideStats;
import no.julian.luxstride.engine.SkySourceSeeder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SkyLightEngine.class)
abstract class SkyLightEngineMixin<M extends DataLayerStorageMap<M>, S extends LayerLightSectionStorage<M>>
    extends LightEngine<M, S> {

    protected SkyLightEngineMixin(LightChunkGetter chunkSource, S storage) {
        super(chunkSource, storage);
    }

    @Inject(
        method = "propagateLightSources(Lnet/minecraft/world/level/ChunkPos;)V",
        at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/world/level/lighting/SkyLightSectionStorage;getDataLayerToWrite(J)Lnet/minecraft/world/level/chunk/DataLayer;"),
        cancellable = true, require = 1, allow = 1
    )
    private void luxstride$seedOwnedLayer(
        ChunkPos chunk, CallbackInfo ci,
        @Local(index = 4) ChunkSkyLightSources center, @Local(index = 5) ChunkSkyLightSources north,
        @Local(index = 6) ChunkSkyLightSources south, @Local(index = 7) ChunkSkyLightSources west,
        @Local(index = 8) ChunkSkyLightSources east, @Local(index = 13) int sectionY,
        @Local(index = 16) LocalRef<DataLayer> layerRef
    ) {
        DataLayer layer = layerRef.get();
        if (layer == null || layer.getClass() != DataLayer.class
            || center.getClass() != ChunkSkyLightSources.class || north.getClass() != ChunkSkyLightSources.class
            || south.getClass() != ChunkSkyLightSources.class || west.getClass() != ChunkSkyLightSources.class
            || east.getClass() != ChunkSkyLightSources.class) {
            return;
        }

        SkySourceSeeder.Result result = SkySourceSeeder.seedSection(
            layer, chunk, sectionY, center, north, south, west, east, this::enqueueIncrease
        );
        switch (result) {
            case FULL_CONTINUE, FULL_STOP -> LuxStrideStats.recordSkyBulkSectionFill();
            case PARTIAL_CONTINUE, PARTIAL_STOP -> LuxStrideStats.recordSkyBulkColumnWrite();
            case UNWRITTEN -> { }
        }

        // The original null-layer branch advances to the next section.
        layerRef.set(null);
        if (!result.continuesBelow()) {
            ci.cancel();
        }
    }
}
