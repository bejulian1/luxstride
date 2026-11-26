package no.julian.luxstride.engine;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import no.julian.luxstride.engine.PropagationSections.Section;
import no.julian.luxstride.mixin.SkyPropagationInvoker;
import no.julian.luxstride.mixin.SkyStorageInvoker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.lighting.LightEngine.QueueEntry;

/** Updates direct sky sources before the paired propagation queues are drained. */
final class SkySourceUpdates {
    private static final int SOURCE_LEVEL = 15;
    private static final long REMOVE_TOP = QueueEntry.decreaseAllDirections(SOURCE_LEVEL);
    private static final long REMOVE = QueueEntry.decreaseSkipOneDirection(SOURCE_LEVEL, Direction.UP);
    private static final long ADD = QueueEntry.increaseSkipOneDirection(SOURCE_LEVEL, false, Direction.UP);
    private static final long PULL_LIGHT_IN = QueueEntry.decreaseAllDirections(1);

    private final SkyPropagationInvoker sky;
    private final SkyStorageInvoker storage;
    private final PropagationSections sections;
    private final PairedLightQueue decreases;
    private final PairedLightQueue increases;

    SkySourceUpdates(SkyPropagationInvoker sky, SkyStorageInvoker storage, PropagationSections sections,
                     PairedLightQueue decreases, PairedLightQueue increases) {
        this.sky = sky;
        this.storage = storage;
        this.sections = sections;
        this.decreases = decreases;
        this.increases = increases;
    }

    void checkNodes(LongOpenHashSet nodes) {
        if (nodes.isEmpty()) {
            return;
        }
        int bottom = storage.luxstride$bottomSectionY();
        sections.syncPublication();
        try {
            for (var iterator = nodes.iterator(); iterator.hasNext();) {
                checkNode(iterator.nextLong(), bottom);
            }
        } finally {
            sections.clear();
        }
        nodes.clear();
    }

    private void checkNode(long pos, int bottom) {
        int x = BlockPos.getX(pos);
        int z = BlockPos.getZ(pos);
        long key = SectionPos.blockToSection(pos);
        long column = SectionPos.getZeroNode(key);
        int lowest = sections.lightOn(column) ? sky.luxstride$lowestSourceY(x, z, Integer.MAX_VALUE) : Integer.MAX_VALUE;
        sections.syncPublication();
        if (lowest != Integer.MAX_VALUE) {
            removeBelow(x, z, lowest, bottom);
            addAbove(x, z, lowest, bottom, column);
        }
        Section section = sections.get(key);
        if (section.layer == null) {
            return;
        }
        if (BlockPos.getY(pos) >= lowest) {
            decreases.add(pos, REMOVE);
            increases.add(pos, ADD);
        } else {
            int index = NibbleAccess.index(pos);
            int level = sections.read(null, section, index, pos);
            if (level > 0) {
                sections.write(null, section, index, pos, 0);
                decreases.add(pos, QueueEntry.decreaseAllDirections(level));
            } else {
                decreases.add(pos, PULL_LIGHT_IN);
            }
        }
    }

    private void removeBelow(int x, int z, int lowest, int bottom) {
        if (lowest <= (bottom << 4)) {
            return;
        }
        int lastSource = lowest - 1;
        for (int sectionY = lastSource >> 4; sectionY >= bottom; sectionY--) {
            Section section = sections.get(SectionPos.asLong(x >> 4, sectionY, z >> 4));
            if (section.layer == null) {
                continue;
            }
            int base = sectionY << 4;
            for (int y = Math.min(base + 15, lastSource); y >= base; y--) {
                long pos = BlockPos.asLong(x, y, z);
                int index = NibbleAccess.index(pos);
                if (sections.read(null, section, index, pos) != SOURCE_LEVEL) {
                    return;
                }
                sections.write(null, section, index, pos, 0);
                decreases.add(pos, y == lastSource ? REMOVE_TOP : REMOVE);
            }
        }
    }

    private void addAbove(int x, int z, int lowest, int bottom, long column) {
        int west = sky.luxstride$lowestSourceY(x - 1, z, Integer.MIN_VALUE);
        int east = sky.luxstride$lowestSourceY(x + 1, z, Integer.MIN_VALUE);
        int north = sky.luxstride$lowestSourceY(x, z - 1, Integer.MIN_VALUE);
        int south = sky.luxstride$lowestSourceY(x, z + 1, Integer.MIN_VALUE);
        int highestNeighbor = Math.max(Math.max(west, east), Math.max(north, south));
        int first = Math.max(lowest, bottom << 4);
        int top = storage.luxstride$topSectionY(column);
        sections.syncPublication();
        if (top == bottom) {
            return;
        }
        for (int sectionY = first >> 4; sectionY < top; sectionY++) {
            Section section = sections.get(SectionPos.asLong(x >> 4, sectionY, z >> 4));
            if (section.layer == null) {
                continue;
            }
            int base = sectionY << 4;
            for (int y = Math.max(base, first); y <= base + 15; y++) {
                long pos = BlockPos.asLong(x, y, z);
                int index = NibbleAccess.index(pos);
                if (sections.read(null, section, index, pos) == SOURCE_LEVEL) {
                    return;
                }
                sections.write(null, section, index, pos, SOURCE_LEVEL);
                if (y < highestNeighbor || y == lowest) {
                    increases.add(pos, ADD);
                }
            }
        }
    }
}
