package no.julian.luxstride.engine;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import no.julian.luxstride.config.LuxStrideConfig;
import no.julian.luxstride.diag.LuxStrideStats;
import no.julian.luxstride.engine.PropagationSections.Section;
import no.julian.luxstride.mixin.PropagationStorageAccessor;
import no.julian.luxstride.mixin.SkyPropagationInvoker;
import no.julian.luxstride.mixin.SkyStorageInvoker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.LightEngine.QueueEntry;
import net.minecraft.world.phys.shapes.Shapes;

/** The block and sky engines share the increase rules. Sky additionally crosses gaps at chunk edges. */
public final class FastLightPropagation {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final long[] POSITION_STEPS = new long[DIRECTIONS.length];
    private static final long[] POSITION_FIELDS = new long[DIRECTIONS.length];
    private static final int[] INDEX_STEPS = new int[DIRECTIONS.length];
    private static final int[] LOCAL_DIRECTIONS = new int[4096];
    private static final long[] SKIP_BACK = new long[DIRECTIONS.length];
    private static final long[] ONLY_BACK = new long[DIRECTIONS.length];
    private static final long EMPTY_SHAPE_FLAG = QueueEntry.increaseSkipOneDirection(0, true, Direction.DOWN)
        ^ QueueEntry.increaseSkipOneDirection(0, false, Direction.DOWN);
    private static final long BLOCK_X_MASK = ((1L << 26) - 1) << 38;
    private static final long BLOCK_Z_MASK = ((1L << 26) - 1) << 12;
    private static final long BLOCK_Y_MASK = (1L << 12) - 1;
    private static final long LOCAL_POSITION_MASK = (15L << 38) | (15L << 12) | 15L;
    private static final long SECTION_X_IN_BLOCK = BLOCK_X_MASK & ~LOCAL_POSITION_MASK;
    private static final long SECTION_Z_IN_BLOCK = BLOCK_Z_MASK & ~LOCAL_POSITION_MASK;
    private static final long SECTION_Y_MASK = (1L << 20) - 1;
    private static final int DIRECTION_SHIFT = 4;
    private static final int DIRECTION_MASK = (1 << DIRECTIONS.length) - 1;
    static final int USED_NIBBLE = 1;
    static final int USED_STATE = 2;
    private static final int USED_SHAPE = 4;

    static {
        for (Direction direction : DIRECTIONS) {
            int ordinal = direction.ordinal();
            Direction back = direction.getOpposite();
            // At level zero these words contain only the direction flags.
            SKIP_BACK[ordinal] = QueueEntry.decreaseSkipOneDirection(0, back);
            ONLY_BACK[ordinal] = QueueEntry.increaseOnlyOneDirection(0, false, back);
            int dx = direction.getStepX();
            int dy = direction.getStepY();
            int dz = direction.getStepZ();
            POSITION_STEPS[ordinal] = ((long) dx << 38) + ((long) dz << 12) + dy;
            POSITION_FIELDS[ordinal] = switch (direction.getAxis()) {
                case X -> BLOCK_X_MASK;
                case Y -> BLOCK_Y_MASK;
                case Z -> BLOCK_Z_MASK;
            };
            INDEX_STEPS[ordinal] = (dy << 8) + (dz << 4) + dx;
            for (int index = 0; index < LOCAL_DIRECTIONS.length; index++) {
                int x = (index & 15) + dx;
                int y = (index >>> 8) + dy;
                int z = ((index >>> 4) & 15) + dz;
                if (((x | y | z) & ~15) == 0) {
                    LOCAL_DIRECTIONS[index] |= 1 << ordinal;
                }
            }
        }
    }

    private final PairedLightQueue decreases = new PairedLightQueue();
    private final PairedLightQueue increases = new PairedLightQueue();
    private final PropagationSections sections;
    private final PropagationChunks chunks;
    private final SkyPropagationInvoker sky;
    private final SkySourceUpdates skySources;
    private final boolean fastState;

    public FastLightPropagation(
        PropagationStorageAccessor storage, SkyPropagationInvoker sky, ChunkLookup lookup, LuxStrideConfig config
    ) {
        this.sky = sky;
        fastState = config.isModuleEnabled("state_opacity");
        chunks = new PropagationChunks(lookup, fastState && !config.isLithiumLoaded());
        sections = new PropagationSections(storage, chunks, config.isModuleEnabled("section_lookup"),
            config.isModuleEnabled("nibble_access"));
        skySources = sky != null && config.isModuleEnabled("sky_columns")
            ? new SkySourceUpdates(sky, (SkyStorageInvoker) storage, sections, decreases, increases) : null;
    }

    public PairedLightQueue decreases() {
        return decreases;
    }

    public PairedLightQueue increases() {
        return increases;
    }

    public void checkSkyNodes(LongOpenHashSet nodes) {
        if (skySources != null) {
            skySources.checkNodes(nodes);
        }
    }

    public int drainDecreases() {
        if (decreases.isEmpty()) {
            return 0;
        }
        sections.syncPublication();
        int updates = 0;
        int used = 0;
        Section origin = null;
        long originPos = -1;
        try {
            do {
                long pos = decreases.firstPosition();
                long entry = decreases.removeFirstEntry();
                // The aligned block position identifies the section without repacking on a hit.
                long aligned = pos & ~LOCAL_POSITION_MASK;
                if (originPos != aligned) {
                    origin = sections.get(sectionKey(aligned));
                    originPos = aligned;
                }
                used = decrease(pos, entry, origin, used);
                updates++;
            } while (!decreases.isEmpty());
        } finally {
            boolean usedNibble = (used & USED_NIBBLE) != 0;
            boolean usedState = (used & USED_STATE) != 0;
            finishDrain(usedNibble, usedState, false);
        }
        return updates;
    }

    public int drainIncreases() {
        if (increases.isEmpty()) {
            return 0;
        }
        sections.syncPublication();
        int updates = 0;
        int used = 0;
        Section origin = null;
        long originPos = -1;
        try {
            do {
                long pos = increases.firstPosition();
                long entry = increases.removeFirstEntry();
                // The aligned block position identifies the section without repacking on a hit.
                long aligned = pos & ~LOCAL_POSITION_MASK;
                if (originPos != aligned) {
                    origin = sections.get(sectionKey(aligned));
                    originPos = aligned;
                }
                int index = NibbleAccess.index(pos);
                used |= origin.nibbleReadFlag;
                int stored = sections.read(origin, origin, index, pos);
                int level = QueueEntry.getFromLevel(entry);
                if (stored < level && QueueEntry.isIncreaseFromEmission(entry)) {
                    sections.write(origin, origin, index, pos, level);
                    stored = level;
                }
                if (stored == level) {
                    used = increase(pos, entry, level, index, origin, used);
                }
                updates++;
            } while (!increases.isEmpty());
        } finally {
            boolean usedNibble = (used & USED_NIBBLE) != 0;
            boolean usedState = (used & USED_STATE) != 0;
            boolean usedShape = (used & USED_SHAPE) != 0;
            finishDrain(usedNibble, usedState, usedShape);
        }
        return updates;
    }

    private int increase(long pos, long entry, int level, int index, Section origin, int used) {
        int localDirections = LOCAL_DIRECTIONS[index];
        int emptyBelow = countEmptyBelow(pos, index, origin);
        int brightestNeighbor = level - 1;
        BlockState from = null;
        boolean fromEmpty = QueueEntry.isFromEmptyShape(entry);
        // QueueEntry uses Direction ordinals in its six bits above the four level bits.
        for (int mask = ((int) entry >>> DIRECTION_SHIFT) & DIRECTION_MASK; mask != 0; mask &= mask - 1) {
            int ordinal = Integer.numberOfTrailingZeros(mask);
            boolean local = (localDirections & Integer.lowestOneBit(mask)) != 0;
            long neighbor;
            int neighborIndex;
            Section target;
            if (local) {
                neighbor = pos + POSITION_STEPS[ordinal];
                neighborIndex = index + INDEX_STEPS[ordinal];
                target = origin;
            } else {
                neighbor = stepAcrossSection(pos, ordinal);
                neighborIndex = NibbleAccess.index(neighbor);
                target = sections.get(sectionKey(neighbor));
            }
            if (target.layer == null) {
                continue;
            }
            used |= target.nibbleReadFlag;
            int stored = sections.read(origin, target, neighborIndex, neighbor);
            if (brightestNeighbor <= stored) {
                continue;
            }
            BlockState to = chunks.get(sections, origin, target, neighbor, neighborIndex);
            used |= target.stateLookupFlag;
            int propagated = level - Math.max(1, to.getLightDampening());
            if (propagated <= stored) {
                continue;
            }
            if (from == null) {
                if (fromEmpty) {
                    from = Blocks.AIR.defaultBlockState();
                } else {
                    from = chunks.get(sections, target, origin, pos, index);
                    used |= origin.stateLookupFlag;
                }
                fromEmpty = !from.canOcclude() || !from.useShapeForLightOcclusion();
            }
            boolean toEmpty = !to.canOcclude() || !to.useShapeForLightOcclusion();
            if (fastState && fromEmpty && toEmpty) {
                used |= USED_SHAPE;
            } else {
                Direction direction = DIRECTIONS[ordinal];
                if (Shapes.faceShapeOccludes(LightEngine.getOcclusionShape(from, direction),
                    LightEngine.getOcclusionShape(to, direction.getOpposite()))) {
                    continue;
                }
            }
            sections.write(origin, target, neighborIndex, neighbor, propagated);
            if (propagated > 1) {
                increases.add(neighbor, SKIP_BACK[ordinal] | propagated | (toEmpty ? EMPTY_SHAPE_FLAG : 0));
            }
            if (emptyBelow != 0 && !local && DIRECTIONS[ordinal].getAxis().isHorizontal()) {
                propagateGap(origin, neighbor, DIRECTIONS[ordinal].getOpposite(), propagated, true, emptyBelow);
            }
        }
        return used;
    }

    private int decrease(long pos, long entry, Section origin, int used) {
        int index = NibbleAccess.index(pos);
        int localDirections = LOCAL_DIRECTIONS[index];
        int emptyBelow = countEmptyBelow(pos, index, origin);
        int brightestNeighbor = QueueEntry.getFromLevel(entry) - 1;
        // QueueEntry uses Direction ordinals in its six bits above the four level bits.
        for (int mask = ((int) entry >>> DIRECTION_SHIFT) & DIRECTION_MASK; mask != 0; mask &= mask - 1) {
            int ordinal = Integer.numberOfTrailingZeros(mask);
            boolean local = (localDirections & Integer.lowestOneBit(mask)) != 0;
            long neighbor;
            int neighborIndex;
            Section target;
            if (local) {
                neighbor = pos + POSITION_STEPS[ordinal];
                neighborIndex = index + INDEX_STEPS[ordinal];
                target = origin;
            } else {
                neighbor = stepAcrossSection(pos, ordinal);
                neighborIndex = NibbleAccess.index(neighbor);
                target = sections.get(sectionKey(neighbor));
            }
            if (target.layer == null) {
                continue;
            }
            used |= target.nibbleReadFlag;
            int stored = sections.read(origin, target, neighborIndex, neighbor);
            if (stored == 0) {
                continue;
            }
            if (stored > brightestNeighbor) {
                increases.add(neighbor, ONLY_BACK[ordinal] | (stored & 15));
                continue;
            }

            if (sky == null) {
                BlockState state = chunks.get(sections, origin, target, neighbor, neighborIndex);
                used |= target.stateLookupFlag;
                int emission = sections.emission(target, state.getLightEmission());
                sections.write(origin, target, neighborIndex, neighbor, 0);
                if (emission < stored) {
                    decreases.add(neighbor, SKIP_BACK[ordinal] | (stored & 15));
                }
                if (emission > 0) {
                    boolean empty = !state.canOcclude() || !state.useShapeForLightOcclusion();
                    increases.add(neighbor, QueueEntry.increaseLightFromEmission(emission, empty));
                }
            } else {
                sections.write(origin, target, neighborIndex, neighbor, 0);
                decreases.add(neighbor, SKIP_BACK[ordinal] | (stored & 15));
                if (emptyBelow != 0 && !local && DIRECTIONS[ordinal].getAxis().isHorizontal()) {
                    propagateGap(origin, neighbor, DIRECTIONS[ordinal].getOpposite(), stored, false, emptyBelow);
                }
            }
        }
        return used;
    }

    private static long stepAcrossSection(long pos, int ordinal) {
        // Keep a carry or borrow inside the field for the sole axis that moved.
        long field = POSITION_FIELDS[ordinal];
        return (pos & ~field) | ((pos + POSITION_STEPS[ordinal]) & field);
    }

    private static long sectionKey(long pos) {
        // Clearing the local bits leaves the signed X and Z section fields in the packed position.
        // SectionPos puts X at bit 42, Z at bit 20 and sign-extends Y to 20 bits.
        return (pos & SECTION_X_IN_BLOCK) | ((pos & SECTION_Z_IN_BLOCK) << 4)
            | ((BlockPos.getY(pos) >> 4) & SECTION_Y_MASK);
    }

    private int countEmptyBelow(long pos, int index, Section origin) {
        int x = index & 15;
        int z = (index >>> 4) & 15;
        if (sky != null && index < 256 && (x == 0 || x == 15 || z == 0 || z == 15)) {
            int emptyBelow = sky.luxstride$countEmptySectionsBelow(pos);
            sections.afterCallback(origin, origin);
            return emptyBelow;
        }
        return 0;
    }

    private void propagateGap(Section origin, long neighbor, Direction back, int level, boolean increase, int emptyBelow) {
        int x = BlockPos.getX(neighbor);
        int y = BlockPos.getY(neighbor) >> 4;
        int z = BlockPos.getZ(neighbor);
        PairedLightQueue queue = increase ? increases : decreases;
        long entry = increase ? QueueEntry.increaseSkipOneDirection(level, true, back)
            : QueueEntry.decreaseSkipOneDirection(level, back);
        for (int sectionY = y - 1; sectionY >= y - emptyBelow; sectionY--) {
            Section target = sections.get(SectionPos.asLong(x >> 4, sectionY, z >> 4));
            if (target.layer == null) {
                continue;
            }
            for (int localY = 15; localY >= 0; localY--) {
                long pos = BlockPos.asLong(x, (sectionY << 4) + localY, z);
                sections.write(origin, target, NibbleAccess.index(pos), pos, increase ? level : 0);
                if (!increase || level > 1) {
                    queue.add(pos, entry);
                }
            }
        }
    }

    private void finishDrain(boolean usedNibble, boolean usedState, boolean usedShape) {
        chunks.clear();
        sections.clear();
        LuxStrideStats.recordPairedQueueDrain();
        if (usedNibble) {
            LuxStrideStats.recordFastNibbleRead();
        }
        if (usedState) {
            LuxStrideStats.recordFastStateLookup();
        }
        if (usedShape) {
            LuxStrideStats.recordEmptyShapeShortcut();
        }
    }

    @FunctionalInterface
    public interface ChunkLookup {
        LightChunk get(int x, int z);
    }
}
