package no.julian.luxstride.mixin;

import net.minecraft.world.level.lighting.SkyLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SkyLightEngine.class)
public interface SkyPropagationInvoker {
    @Invoker("countEmptySectionsBelowIfAtBorder")
    int luxstride$countEmptySectionsBelow(long pos);

    @Invoker("getLowestSourceY")
    int luxstride$lowestSourceY(int x, int z, int missingValue);
}
