package no.julian.luxstride.mixin;

import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SkyLightSectionStorage.class)
public interface SkyStorageInvoker {
    @Invoker("getBottomSectionY")
    int luxstride$bottomSectionY();

    @Invoker("getTopSectionY")
    int luxstride$topSectionY(long column);
}
