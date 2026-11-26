package no.julian.luxstride.mixin;

import no.julian.luxstride.engine.PublicationEpoch;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LayerLightSectionStorage.class)
abstract class LayerLightSectionStorageMixin implements PublicationEpoch {
    @Unique private long luxstride$publicationEpoch;

    @Inject(method = "swapSectionMap", at = @At("HEAD"))
    private void luxstride$advancePublicationEpoch(CallbackInfo ci) {
        ++luxstride$publicationEpoch;
    }

    @Override
    public long luxstride$publicationEpoch() {
        return luxstride$publicationEpoch;
    }
}
