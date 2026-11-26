package no.julian.luxstride.mixin;

import net.minecraft.world.level.chunk.DataLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(DataLayer.class)
public interface DataLayerAccessor {
    @Accessor("data")
    byte[] luxstride$packedData();

    @Accessor("defaultValue")
    int luxstride$defaultValue();
}
