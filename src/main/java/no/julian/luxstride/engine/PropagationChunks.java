package no.julian.luxstride.engine;

import no.julian.luxstride.engine.PropagationSections.Section;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;

final class PropagationChunks {
    private final FastLightPropagation.ChunkLookup lookup;
    private final boolean direct;
    private final BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
    private final BlockState air = Blocks.AIR.defaultBlockState();
    private final BlockState voidAir = Blocks.VOID_AIR.defaultBlockState();
    private final BlockState bedrock = Blocks.BEDROCK.defaultBlockState();

    // A column key has zero Y bits.
    private static final long NO_CHUNK = -1L;

    private long chunkKey = NO_CHUNK;
    private LevelChunkSection[] sections;
    private int minSection;
    private BlockState outside;

    PropagationChunks(FastLightPropagation.ChunkLookup lookup, boolean direct) {
        this.lookup = lookup;
        this.direct = direct;
    }

    BlockState get(PropagationSections cache, Section other, Section target, long pos, int index) {
        LevelChunkSection section = target.blockSection;
        if (section != null) {
            return readSection(section, index);
        }
        return getUncached(cache, other, target, pos, index);
    }

    private BlockState readSection(LevelChunkSection section, int index) {
        // A chunk can receive block edits while lighting runs. Recheck its air count.
        return section.hasOnlyAir() ? air : section.getBlockState(index & 15, index >>> 8, (index >>> 4) & 15);
    }

    private BlockState getUncached(PropagationSections cache, Section other, Section target, long pos, int index) {
        if (direct && !target.blockSectionSelected) {
            selectSection(cache, other, target);
            LevelChunkSection section = target.blockSection;
            if (section != null) {
                return readSection(section, index);
            }
        }
        if (target.outsideBlockState != null) {
            return target.outsideBlockState;
        }
        LightChunk chunk = lookup.get(SectionPos.x(target.key), SectionPos.z(target.key));
        BlockState state = chunk == null ? bedrock : chunk.getBlockState(mutablePos.set(pos));
        cache.afterCallback(other, target);
        return state;
    }

    private void selectSection(PropagationSections cache, Section other, Section target) {
        long key = target.key;
        long column = SectionPos.getZeroNode(key);
        if (chunkKey != column) {
            LightChunk chunk = lookup.get(SectionPos.x(key), SectionPos.z(key));
            LevelChunkSection[] foundSections = null;
            int foundMinSection = 0;
            BlockState foundOutside = null;
            if (chunk != null && (chunk.getClass() == ProtoChunk.class
                || chunk.getClass() == LevelChunk.class && !((LevelChunk) chunk).getLevel().isDebug())) {
                ChunkAccess access = (ChunkAccess) chunk;
                foundSections = access.getSections();
                foundMinSection = access.getMinSectionY();
                foundOutside = chunk.getClass() == ProtoChunk.class ? voidAir : air;
            }
            cache.afterCallback(other, target);
            chunkKey = column;
            sections = foundSections;
            minSection = foundMinSection;
            outside = foundOutside;
        }
        target.blockSectionSelected = true;
        if (sections != null) {
            int index = SectionPos.y(key) - minSection;
            if (index >= 0 && index < sections.length) {
                LevelChunkSection section = sections[index];
                if (section != null && section.getClass() == LevelChunkSection.class
                    && section.getStates().getClass() == PalettedContainer.class) {
                    target.blockSection = section;
                    target.stateLookupFlag = FastLightPropagation.USED_STATE;
                }
            } else {
                target.outsideBlockState = outside;
                target.stateLookupFlag = FastLightPropagation.USED_STATE;
            }
        }
    }

    void clear() {
        chunkKey = NO_CHUNK;
        sections = null;
        outside = null;
    }
}
