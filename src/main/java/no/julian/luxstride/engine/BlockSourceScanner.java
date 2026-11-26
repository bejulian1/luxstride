package no.julian.luxstride.engine;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class BlockSourceScanner {
    private static final Predicate<BlockState> EMITS_LIGHT = state -> state.getLightEmission() != 0;

    private BlockSourceScanner() {
    }

    public static void scan(ChunkAccess chunk, EmitterConsumer consumer) {
        ChunkPos pos = chunk.getPos();
        int baseX = SectionPos.sectionToBlockCoord(pos.x());
        int baseZ = SectionPos.sectionToBlockCoord(pos.z());
        BlockPos.MutableBlockPos emitter = null;
        BlockState lastEmitter = null;
        boolean emptyShape = false;
        for (int index = 0; index < chunk.getSectionsCount(); index++) {
            LevelChunkSection section = chunk.getSection(index);
            if (!section.maybeHas(EMITS_LIGHT)) {
                continue;
            }
            int baseY = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index));
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        int emission = state.getLightEmission();
                        if (emission == 0) {
                            continue;
                        }
                        if (state != lastEmitter) {
                            lastEmitter = state;
                            emptyShape = LightStateLookup.isEmptyShape(state);
                        }
                        if (emitter == null) {
                            emitter = new BlockPos.MutableBlockPos();
                        }
                        consumer.accept(emitter.set(baseX + x, baseY + y, baseZ + z), emission, emptyShape);
                    }
                }
            }
        }
    }

    @FunctionalInterface
    public interface EmitterConsumer {
        void accept(BlockPos.MutableBlockPos pos, int emission, boolean emptyShape);
    }
}
