package no.julian.luxstride.diag;

import java.util.concurrent.atomic.LongAdder;

public final class LuxStrideStats {
    private static volatile Counters counters = new Counters();

    private LuxStrideStats() {
    }

    public static void recordSectionCacheInvalidation() {
        counters.sectionCacheInvalidations.increment();
    }

    public static void recordFastStateLookup() {
        counters.fastStateLookups.increment();
    }

    public static void recordEmptyShapeShortcut() {
        counters.emptyShapeShortcuts.increment();
    }

    public static void recordSkyAirSectionJump() {
        counters.skyAirSectionJumps.increment();
    }

    public static void recordSkyBulkColumnWrite() {
        counters.skyBulkColumnWrites.increment();
    }

    public static void recordSkyBulkSectionFill() {
        counters.skyBulkSectionFills.increment();
    }

    public static void recordFastNibbleRead() {
        counters.fastNibbleReads.increment();
    }

    public static void recordPairedQueueDrain() {
        counters.pairedQueueDrains.increment();
    }

    public static void recordBlockSourceFastScan() {
        counters.blockSourceFastScans.increment();
    }

    public static void reset() {
        counters = new Counters();
    }

    public static Snapshot snapshot() {
        Counters current = counters;
        return new Snapshot(
                current.sectionCacheInvalidations.sum(), current.fastStateLookups.sum(),
                current.emptyShapeShortcuts.sum(), current.skyAirSectionJumps.sum(),
                current.skyBulkColumnWrites.sum(), current.skyBulkSectionFills.sum(),
                current.fastNibbleReads.sum(), current.pairedQueueDrains.sum(), current.blockSourceFastScans.sum());
    }

    public record Snapshot(long sectionCacheInvalidations, long fastStateLookups, long emptyShapeShortcuts,
                           long skyAirSectionJumps, long skyBulkColumnWrites, long skyBulkSectionFills,
                           long fastNibbleReads, long pairedQueueDrains, long blockSourceFastScans) {
    }

    private static final class Counters {
        private final LongAdder sectionCacheInvalidations = new LongAdder();
        private final LongAdder fastStateLookups = new LongAdder();
        private final LongAdder emptyShapeShortcuts = new LongAdder();
        private final LongAdder skyAirSectionJumps = new LongAdder();
        private final LongAdder skyBulkColumnWrites = new LongAdder();
        private final LongAdder skyBulkSectionFills = new LongAdder();
        private final LongAdder fastNibbleReads = new LongAdder();
        private final LongAdder pairedQueueDrains = new LongAdder();
        private final LongAdder blockSourceFastScans = new LongAdder();
    }
}
