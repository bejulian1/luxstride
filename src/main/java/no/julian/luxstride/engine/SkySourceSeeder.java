package no.julian.luxstride.engine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.LightEngine.QueueEntry;

/** Seeds one owned, writable skylight layer in vanilla column order. */
public final class SkySourceSeeder {
    private SkySourceSeeder() {
    }

    public static Result seedSection(
        DataLayer layer, ChunkPos chunk, int sectionY,
        ChunkSkyLightSources center, ChunkSkyLightSources north, ChunkSkyLightSources south,
        ChunkSkyLightSources west, ChunkSkyLightSources east, IncreaseConsumer enqueue
    ) {
        int bottom = SectionPos.sectionToBlockCoord(sectionY);
        int top = bottom + 15;
        int baseX = SectionPos.sectionToBlockCoord(chunk.x());
        int baseZ = SectionPos.sectionToBlockCoord(chunk.z());
        boolean continuesBelow = false;
        boolean coversSection = true;
        byte[] data = null;

        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int lowest = center.getLowestSourceY(x, z);
                coversSection &= lowest <= bottom;
                if (lowest > top) {
                    continue;
                }

                // Enqueueing can interleave with updates to the live source maps.
                int northY = z == 0 ? north.getLowestSourceY(x, 15) : center.getLowestSourceY(x, z - 1);
                int southY = z == 15 ? south.getLowestSourceY(x, 0) : center.getLowestSourceY(x, z + 1);
                int westY = x == 0 ? west.getLowestSourceY(15, z) : center.getLowestSourceY(x - 1, z);
                int eastY = x == 15 ? east.getLowestSourceY(0, z) : center.getLowestSourceY(x + 1, z);
                int highestNeighbor = Math.max(Math.max(northY, southY), Math.max(westY, eastY));
                int lowestWrite = Math.max(bottom, lowest);
                // The source boundary itself also enqueues a downward entry.
                int openBottom = Math.max(lowestWrite, Math.max(lowest + 1, highestNeighbor));
                if (data == null) {
                    // The first vanilla set materializes every lazy layer, including lazy 15.
                    data = layer.getData();
                }

                int byteColumn = (z << 3) | (x >>> 1);
                int mask = (x & 1) == 0 ? 0x0F : 0xF0;
                int y = top;
                for (; y >= openBottom; y--) {
                    int index = ((y - bottom) << 7) | byteColumn;
                    data[index] = (byte) (data[index] | mask);
                }
                for (; y >= lowestWrite; y--) {
                    int index = ((y - bottom) << 7) | byteColumn;
                    data[index] = (byte) (data[index] | mask);
                    enqueue.accept(
                        BlockPos.asLong(baseX + x, y, baseZ + z),
                        QueueEntry.increaseSkySourceInDirections(
                            y == lowest, y < northY, y < southY, y < westY, y < eastY
                        )
                    );
                }
                continuesBelow |= lowest < bottom;
            }
        }

        if (data == null) {
            return Result.UNWRITTEN;
        }
        if (coversSection) {
            return continuesBelow ? Result.FULL_CONTINUE : Result.FULL_STOP;
        }
        return continuesBelow ? Result.PARTIAL_CONTINUE : Result.PARTIAL_STOP;
    }

    public enum Result {
        UNWRITTEN(false),
        FULL_CONTINUE(true), FULL_STOP(false),
        PARTIAL_CONTINUE(true), PARTIAL_STOP(false);

        private final boolean continuesBelow;

        Result(boolean continuesBelow) {
            this.continuesBelow = continuesBelow;
        }

        public boolean continuesBelow() {
            return continuesBelow;
        }
    }

    @FunctionalInterface
    public interface IncreaseConsumer {
        void accept(long pos, long entry);
    }
}
