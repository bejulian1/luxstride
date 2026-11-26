package no.julian.luxstride.engine;

import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Arrays;
import no.julian.luxstride.diag.LuxStrideStats;
import no.julian.luxstride.mixin.DataLayerAccessor;
import no.julian.luxstride.mixin.PropagationStorageAccessor;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.DataLayerStorageMap;

final class PropagationSections {
    private static final int[] NOTIFICATION_MASKS = new int[4096];

    static {
        for (int index = 0; index < NOTIFICATION_MASKS.length; index++) {
            int x = axisBoundary(index & 15);
            int y = axisBoundary(index >>> 8);
            int z = axisBoundary((index >>> 4) & 15);
            NOTIFICATION_MASKS[index] = 1 << (x * 9 + y * 3 + z);
        }
    }

    private final PropagationStorageAccessor storage;
    private final PublicationEpoch publication;
    private final PropagationChunks chunks;
    private final DataLayerStorageMap<?> layers;
    private final LongSet changed;
    private final LongSet affected;
    private final LongSet columnsWithSources;
    private final boolean rawNibbles;
    private final Section[] cache;
    private long cachedEpoch;
    private boolean cachePopulated;

    PropagationSections(PropagationStorageAccessor storage, PropagationChunks chunks,
                        boolean sectionLookup, boolean rawNibbles) {
        this.storage = storage;
        this.publication = (PublicationEpoch) storage;
        this.chunks = chunks;
        this.layers = storage.luxstride$updatingData();
        this.changed = storage.luxstride$changedSections();
        this.affected = storage.luxstride$affectedSections();
        this.columnsWithSources = storage.luxstride$columnsWithSources();
        this.rawNibbles = rawNibbles;
        this.cache = new Section[sectionLookup ? 256 : 1];
    }

    Section get(long key) {
        if (publication.luxstride$publicationEpoch() != cachedEpoch) {
            syncPublication();
        }
        int slot = (int) HashCommon.mix(key) & (cache.length - 1);
        Section section = cache[slot];
        if (section == null || section.key != key) {
            section = new Section(key, cachedEpoch);
            section.load(storage.luxstride$getLayer(key, true), rawNibbles);
            cache[slot] = section;
            cachePopulated = true;
        }
        return section;
    }

    long syncPublication() {
        long epoch = publication.luxstride$publicationEpoch();
        if (epoch != cachedEpoch) {
            cachedEpoch = epoch;
            if (cachePopulated) {
                clear();
            }
            chunks.clear();
        }
        return epoch;
    }

    void afterCallback(Section origin, Section target) {
        long epoch = syncPublication();
        // A nested drain or a cache collision may already have removed these entries from the cache.
        if (origin != null && origin.epoch != epoch) {
            refresh(origin, epoch);
        }
        if (target != origin && target.epoch != epoch) {
            refresh(target, epoch);
        }
    }

    private void refresh(Section section, long epoch) {
        section.epoch = epoch;
        section.writable = false;
        section.boundaries = 0;
        section.blockSectionSelected = false;
        section.stateLookupFlag = 0;
        section.blockSection = null;
        section.outsideBlockState = null;
        section.load(storage.luxstride$getLayer(section.key, true), rawNibbles);
    }

    int read(Section origin, Section section, int index, long pos) {
        if (publication.luxstride$publicationEpoch() != section.epoch) {
            afterCallback(origin, section);
        }
        byte[] data = section.data;
        if (data != null) {
            return NibbleAccess.get(data, index);
        }
        if (section.nibbleReadFlag != 0) {
            return section.defaultValue;
        }
        return readScalar(origin, section, index, pos);
    }

    private int readScalar(Section origin, Section section, int index, long pos) {
        DataLayer layer = section.layer;
        int level = layer == null ? storage.luxstride$getStoredLevel(pos)
            : layer.get(index & 15, index >>> 8, (index >>> 4) & 15);
        if (layer == null || layer.getClass() != DataLayer.class) {
            afterCallback(origin, section);
        }
        return level;
    }

    void write(Section origin, Section section, int index, long pos, int level) {
        if (publication.luxstride$publicationEpoch() != section.epoch) {
            afterCallback(origin, section);
        }
        if (section.layer == null) {
            return;
        }
        if (!section.writable) {
            if (section.layer.getClass() != DataLayer.class) {
                writeVirtual(origin, section, pos, level);
                return;
            }
            if (changed.add(section.key)) {
                section.load(layers.copyDataLayer(section.key), rawNibbles);
            }
            section.writable = true;
        }
        byte[] data = section.data;
        if (data != null) {
            NibbleAccess.set(data, index, level);
        } else if (section.nibbleReadFlag != 0) {
            // A vanilla write materializes even a homogeneous value that already matches.
            section.data = data = section.layer.getData();
            NibbleAccess.set(data, index, level);
        } else {
            section.layer.set(index & 15, index >>> 8, (index >>> 4) & 15, level);
        }
        markAffected(section, index, pos);
    }

    private void writeVirtual(Section origin, Section section, long pos, int level) {
        storage.luxstride$setStoredLevel(pos, level);
        afterCallback(origin, section);
        // Custom copy() can return a different layer even within the same publication.
        section.load(storage.luxstride$getLayer(section.key, true), rawNibbles);
    }

    private void markAffected(Section section, int index, long pos) {
        int mask = NOTIFICATION_MASKS[index];
        int marked = section.boundaries;
        if ((marked & mask) == 0) {
            if (mask == 1) {
                affected.add(section.key);
            } else {
                // Insert in vanilla order, including at the first write on a corner or edge.
                SectionPos.aroundAndAtBlockPos(pos, affected::add);
            }
            section.boundaries = marked | mask | 1;
        }
    }

    private static int axisBoundary(int coord) {
        return coord == 0 ? 1 : coord == 15 ? 2 : 0;
    }

    int emission(Section section, int emission) {
        return emission > 0 && lightOn(SectionPos.getZeroNode(section.key)) ? emission : 0;
    }

    boolean lightOn(long column) {
        return columnsWithSources.contains(column);
    }

    void clear() {
        Arrays.fill(cache, null);
        cachePopulated = false;
        if (cache.length > 1) {
            LuxStrideStats.recordSectionCacheInvalidation();
        }
    }

    static final class Section {
        final long key;
        long epoch;
        DataLayer layer;
        byte[] data;
        int defaultValue;
        int nibbleReadFlag;
        boolean writable;
        int boundaries;
        boolean blockSectionSelected;
        int stateLookupFlag;
        LevelChunkSection blockSection;
        BlockState outsideBlockState;

        Section(long key, long epoch) {
            this.key = key;
            this.epoch = epoch;
        }

        private void load(DataLayer layer, boolean rawNibbles) {
            this.layer = layer;
            if (rawNibbles && layer != null && layer.getClass() == DataLayer.class) {
                nibbleReadFlag = FastLightPropagation.USED_NIBBLE;
                DataLayerAccessor access = (DataLayerAccessor) layer;
                data = access.luxstride$packedData();
                defaultValue = access.luxstride$defaultValue();
            } else {
                nibbleReadFlag = 0;
                data = null;
            }
        }
    }
}
