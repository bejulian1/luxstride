package no.julian.luxstride.mixin;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LayerLightSectionStorage.class)
public interface PropagationStorageAccessor {
    @Accessor("updatingSectionData")
    DataLayerStorageMap<?> luxstride$updatingData();

    @Accessor("changedSections")
    LongSet luxstride$changedSections();

    @Accessor("sectionsAffectedByLightUpdates")
    LongSet luxstride$affectedSections();

    @Accessor("columnsWithSources")
    LongSet luxstride$columnsWithSources();

    @Invoker("getDataLayer")
    DataLayer luxstride$getLayer(long section, boolean updating);

    @Invoker("getStoredLevel")
    int luxstride$getStoredLevel(long pos);

    @Invoker("setStoredLevel")
    void luxstride$setStoredLevel(long pos, int level);
}
