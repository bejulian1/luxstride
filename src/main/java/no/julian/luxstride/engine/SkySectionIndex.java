package no.julian.luxstride.engine;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** Scans columns and tracks whether the fill skipped an air section. */
public final class SkySectionIndex {
    private boolean jumped;

    public int findLowestSourceY(ChunkAccess chunk, int topSectionIndex, int x, int z, int floor) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState upper = air;
        for (int index = topSectionIndex; index >= 0; index--) {
            LevelChunkSection section = chunk.getSection(index);
            if (section == null || section.hasOnlyAir()) {
                jumped = true;
                upper = air;
                continue;
            }

            int bottom = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index));
            for (int y = 15; y >= 0; y--) {
                BlockState lower = section.getBlockState(x, y, z);
                if (LightStateLookup.isSkyEdgeOccluded(upper, lower)) {
                    return bottom + y + 1;
                }
                upper = lower;
            }
        }
        return floor;
    }

    public boolean didJump() {
        return jumped;
    }
}
