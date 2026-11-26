package no.julian.luxstride;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import no.julian.luxstride.diag.LuxStrideStats;
import no.julian.luxstride.engine.BlockSourceScanner;
import no.julian.luxstride.engine.LightStateLookup;
import no.julian.luxstride.engine.NibbleAccess;
import no.julian.luxstride.engine.PairedLightQueue;
import no.julian.luxstride.engine.SkySectionIndex;
import no.julian.luxstride.engine.SkySourceSeeder;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.LightEngine.QueueEntry;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.phys.shapes.Shapes;

public final class LightingEngineTests {
    private static final LevelHeightAccessor OVERWORLD_HEIGHT = LevelHeightAccessor.create(-64, 384);
    private static final ChunkPos NEGATIVE_CHUNK = new ChunkPos(-2, -1);
    private static final int UNBOUNDED = ChunkSkyLightSources.NEGATIVE_INFINITY;
    private static final Direction[] DIRECTIONS = Direction.values();

    private LightingEngineTests() {
    }

    public static void main(String[] args) throws ReflectiveOperationException, NoSuchAlgorithmException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        if (args.length == 2 && args[0].equals("--benchmark")) {
            benchmark(args[1]);
            return;
        }

        testSectionMap();
        testQueue();
        testQueueDrainsAndStorage();
        testPackedNibbles();
        testOcclusion();
        testColumnSources();
        testColumnSourceChangesDuringFill();
        testSkySeeding();
        testSkySeedingInterleaving(false);
        testSkySeedingInterleaving(true);
        testBlockSources();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        testLightEngines(digest);
        testComplexPropagation(digest);
        testCustomStorage(digest);
        testNestedPublicationAtFace();
        testNestedPublicationDuringDampening();
        testNestedPublicationDuringChunkLookup();
        testStaleIncreaseDrainStats();
        String propagationDigest = HexFormat.of().formatHex(digest.digest());
        if (Boolean.getBoolean("luxstride.test.queues")) {
            require(LuxStrideStats.snapshot().pairedQueueDrains() > 0, "real engine used paired batch drains");
        } else {
            require(LuxStrideStats.snapshot().pairedQueueDrains() == 0, "vanilla engine used vanilla drains");
        }
        if (Arrays.asList(args).contains("--print-snapshot")) {
            Bootstrap.realStdoutPrintln("Lighting propagation snapshot " + propagationDigest);
        }

        Bootstrap.realStdoutPrintln("LightingEngineTests passed");
    }

    private static void testSectionMap() {
        long key = SectionPos.asLong(-2, -4, -1);
        DataLayer old = new DataLayer(2);
        DataLayer replacement = new DataLayer(9);
        LayerMap updating = new LayerMap(new CountingLayers());
        updating.setLayer(key, old);
        require(updating.getLayer(key) == old, "updating map read");
        LayerMap visible = updating.copy();
        visible.disableCache();
        DataLayer copy = updating.copyDataLayer(key);
        copy.set(2, 5, 3, 12);
        require(updating.getLayer(key) == copy && visible.getLayer(key) == old, "COW layer identities");
        require(old.isDefinitelyHomogenous() && old.get(2, 5, 3) == 2, "COW storage tag and bytes");
        require(visible.getLayer(key) == old && visible.backing.reads == 2, "visible bypasses cache");

        updating.setLayer(key, replacement);
        require(updating.getLayer(key) == copy, "raw set leaves the front cache intact");
        updating.clearCache();
        require(updating.getLayer(key) == replacement, "clear exposes replacement");
        require(updating.removeLayer(key) == replacement, "map remove return identity");
        require(updating.getLayer(key) == replacement, "raw remove leaves the front cache intact");
        updating.clearCache();
        require(updating.getLayer(key) == null && visible.getLayer(key) == old, "remove and snapshot isolation");

        long[] keys = {2, 4, 7, 11, 16};
        for (long section : keys) {
            updating.setLayer(section, old);
            require(updating.getLayer(section) == old, "populate section cache");
        }
        int probes = updating.backing.reads;
        require(updating.getLayer(keys[0]) == old && updating.backing.reads > probes, "front-cache eviction");
        updating.clearCache();
        require(updating.getLayer(keys[0]) == old && updating.backing.reads > probes, "clear forces backing read");
        updating.disableCache();
        probes = updating.backing.reads;
        require(updating.getLayer(keys[0]) == old && updating.getLayer(keys[0]) == old
            && updating.backing.reads == probes + 2, "disable bypasses both caches");
    }

    private static void testQueue() {
        PairedLightQueue queue = new PairedLightQueue();
        ArrayDeque<QueuePair> expected = new ArrayDeque<>();
        require(queue.isEmpty(), "initial queue empty");
        try {
            queue.firstPosition();
            throw new AssertionError("peek accepted an empty queue");
        } catch (NoSuchElementException expectedException) {
            require(queue.isEmpty(), "empty peek preserves state");
        }
        try {
            queue.removeFirstEntry();
            throw new AssertionError("remove accepted an empty queue");
        } catch (NoSuchElementException expectedException) {
            require(queue.isEmpty(), "empty remove preserves state");
        }

        Random random = new Random(263);
        for (int cycle = 0; cycle < 12; cycle++) {
            for (int i = 0; i < 80; i++) {
                QueuePair pair = new QueuePair(random.nextLong(), random.nextLong());
                expected.addLast(pair);
                queue.add(pair.pos(), pair.entry());
            }
            for (int i = 0; i < 37; i++) {
                compareQueueHead(queue, expected.removeFirst());
            }
        }
        while (!expected.isEmpty()) {
            compareQueueHead(queue, expected.removeFirst());
        }
        require(queue.isEmpty(), "queue empty after wrapped growth and drain");
        queue.add(Long.MIN_VALUE, -1L);
        compareQueueHead(queue, new QueuePair(Long.MIN_VALUE, -1L));
        require(queue.isEmpty(), "queue reusable after drain");
    }

    private static void compareQueueHead(PairedLightQueue queue, QueuePair expected) {
        require(!queue.isEmpty() && queue.firstPosition() == expected.pos()
            && queue.removeFirstEntry() == expected.entry(), "FIFO pair and all 64 payload bits");
    }

    private static void testQueueDrainsAndStorage() {
        ProtoChunk chunk = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        ProbeEngine engine = new ProbeEngine(new ChunkProvider(chunk, List.of(chunk)));
        SectionPos section = SectionPos.of(NEGATIVE_CHUNK, -3);
        SectionPos adjacent = SectionPos.of(new ChunkPos(-1, -1), -3);
        long first = BlockPos.asLong(-17, -48, -1);
        long second = BlockPos.asLong(-18, -47, -2);

        DataLayer shared = new DataLayer(2);
        engine.storage().install(section.asLong(), shared);
        engine.storage().install(adjacent.asLong(), shared);
        engine.storage().publish();
        DataLayer before = engine.getDataLayerData(section);
        require(before == shared && engine.getDataLayerData(adjacent) == shared, "shared visible input");
        long source = QueueEntry.increaseLightFromEmission(11, true) | Long.MIN_VALUE;
        long stale = QueueEntry.increaseSkipOneDirection(8, true, Direction.WEST);
        long live = QueueEntry.increaseSkipOneDirection(2, true, Direction.EAST);
        long decrease = 0xFEDCBA9876543210L;

        engine.enqueueDecrease(first, decrease);
        engine.enqueueDecrease(second, decrease + 1);
        engine.enqueueIncrease(first, stale);
        engine.enqueueIncrease(first, source);
        engine.enqueueIncrease(first, stale);
        engine.enqueueIncrease(second, live);
        require(engine.hasLightWork(), "pending queue visible to engine");
        require(engine.runLightUpdates() == 6, "return count includes stale entries");
        require(!engine.hasLightWork(), "queues empty after both drains");
        require(engine.trace.equals(List.of(
            new QueuePair(first, decrease), new QueuePair(second, decrease + 1),
            new QueuePair(first, source), new QueuePair(second, live)
        )), "decrease before increase, ordered source raise and stale suppression");
        require(engine.getLightValue(BlockPos.of(first)) == 11, "queued source raises the level");
        require(before.isDefinitelyHomogenous() && before.get(15, 0, 15) == 2
            && engine.getDataLayerData(adjacent) == before, "first write preserves old and aliased layers");

        engine.updateSectionStatus(section, false);
        DataLayer implicitZero = new DataLayer();
        DataLayer explicitZero = new DataLayer(new byte[2048]);
        engine.queueSectionData(section.asLong(), implicitZero);
        engine.queueSectionData(section.asLong(), explicitZero);
        engine.queueSectionData(adjacent.asLong(), implicitZero);
        require(engine.getDataLayerData(section) == explicitZero, "latest replacement exposed while queued");
        engine.queueSectionData(adjacent.asLong(), null);
        require(engine.getDataLayerData(adjacent) == before, "cancellation exposes visible layer");
        engine.runLightUpdates();
        require(engine.getDataLayerData(section) == explicitZero && !explicitZero.isDefinitelyHomogenous(),
            "installed materialized zero stays materialized");
    }

    private static void testPackedNibbles() {
        Random random = new Random(631);
        byte[] bytes = new byte[2048];
        random.nextBytes(bytes);
        DataLayer pattern = new DataLayer(bytes);
        DataLayer implicitZero = new DataLayer();
        DataLayer implicitFull = new DataLayer(15);
        byte[] output = new byte[2048];
        for (int sectionY : new int[] {-5, -4, -1, 0, 19, 20}) {
            for (int index = 0; index < 4096; index++) {
                int x = index & 15;
                int y = index >>> 8;
                int z = (index >>> 4) & 15;
                long pos = BlockPos.asLong(-32 + x, 16 * sectionY + y, -16 + z);
                require(NibbleAccess.index(pos) == index, "packed-to-local index");
                int nibble = (bytes[index >>> 1] >>> ((index & 1) << 2)) & 15;
                require(pattern.get(x, y, z) == nibble, "nibble order matches vanilla");
                require(NibbleAccess.get(bytes, index) == nibble, "indexed nibble matches vanilla");
                NibbleAccess.set(output, index, nibble);
                require(NibbleAccess.get(output, index) == nibble, "indexed nibble write");
            }
        }
        require(Arrays.equals(bytes, output), "indexed writes preserve adjacent nibbles");
        require(implicitZero.isEmpty() && implicitFull.isDefinitelyFilledWith(15), "read preserves lazy tags");
    }

    private static void testOcclusion() throws ReflectiveOperationException {
        ProtoChunk chunk = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        ProbeEngine engine = new ProbeEngine(new ChunkProvider(chunk, List.of(chunk)));
        Method vanillaSky = ChunkSkyLightSources.class.getDeclaredMethod(
            "isEdgeOccluded", BlockState.class, BlockState.class
        );
        vanillaSky.setAccessible(true);
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cube = Blocks.STONE.defaultBlockState();
        BlockState topSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP);
        BlockState bottomSlab = topSlab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM);
        require(Blocks.OAK_STAIRS.getStateDefinition().getPossibleStates().size() == 80, "all stair states");

        List<Block> fixtures = List.of(
            Blocks.OAK_SLAB, Blocks.STONE_SLAB, Blocks.OAK_STAIRS, Blocks.STONE_STAIRS,
            Blocks.PISTON, Blocks.STICKY_PISTON, Blocks.PISTON_HEAD, Blocks.MOVING_PISTON, Blocks.SNOW,
            Blocks.SCAFFOLDING, Blocks.DIRT_PATH, Blocks.DIRT, Blocks.FARMLAND, Blocks.LECTERN,
            Blocks.DAYLIGHT_DETECTOR, Blocks.OAK_TRAPDOOR, Blocks.IRON_TRAPDOOR, Blocks.OAK_DOOR, Blocks.IRON_DOOR,
            Blocks.AIR, Blocks.STONE, Blocks.WATER, Blocks.ICE, Blocks.OAK_LEAVES, Blocks.TINTED_GLASS,
            Blocks.GLASS, Blocks.COBWEB, Blocks.LAVA, Blocks.GLOWSTONE, Blocks.LANTERN, Blocks.REDSTONE_LAMP,
            Blocks.SEA_LANTERN, Blocks.CANDLE, Blocks.AMETHYST_CLUSTER, Blocks.LIGHT
        );
        List<Block> allFixtures = new ArrayList<>(fixtures);
        BuiltInRegistries.BLOCK.stream()
            .filter(block -> BuiltInRegistries.BLOCK.getKey(block).getPath().endsWith("_stained_glass"))
            .forEach(allFixtures::add);

        for (Block block : allFixtures) {
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                for (BlockState partner : List.of(air, cube, topSlab, bottomSlab, state)) {
                    checkFaces(engine, vanillaSky, state, partner);
                    checkFaces(engine, vanillaSky, partner, state);
                }
            }
        }
        require(Blocks.TINTED_GLASS.defaultBlockState().getLightDampening() == 15
            && Blocks.WATER.defaultBlockState().getLightDampening() == 1
            && Blocks.OAK_LEAVES.defaultBlockState().getLightDampening() == 1
            && Blocks.STAINED_GLASS.white().defaultBlockState().getLightDampening() == 0,
            "filter controls match the realized 26.3 states");
    }

    private static void checkFaces(ProbeEngine engine, Method vanillaSky, BlockState from, BlockState to)
        throws ReflectiveOperationException {
        boolean emptyPair = LightStateLookup.areBothShapesEmpty(from, to);
        for (Direction direction : DIRECTIONS) {
            boolean expected = Shapes.faceShapeOccludes(
                LightEngine.getOcclusionShape(from, direction), LightEngine.getOcclusionShape(to, direction.getOpposite())
            );
            boolean vanilla = engine.occludes(from, to, direction);
            if (expected != vanilla || (emptyPair && vanilla)) {
                throw new AssertionError("directional face mismatch for " + from + " -> " + to + " " + direction);
            }
            int dampening = to.getLightDampening();
            int actualDampening = LightEngine.getLightDampeningInto(from, to, direction, dampening);
            boolean merged = Shapes.mergedFaceOccludes(
                LightStateLookup.isEmptyShape(from) ? Shapes.empty() : from.getOcclusionShape(),
                LightStateLookup.isEmptyShape(to) ? Shapes.empty() : to.getOcclusionShape(), direction
            );
            if (actualDampening != (merged ? 16 : dampening)) {
                throw new AssertionError("merged dampening mismatch for " + from + " -> " + to + " " + direction);
            }
        }
        boolean expectedSky = (boolean) vanillaSky.invoke(null, from, to);
        require(expectedSky == LightStateLookup.isSkyEdgeOccluded(from, to), "vertical sky edge and lower damping");
    }

    private static void testColumnSources() throws ReflectiveOperationException {
        ProtoChunk chunk = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        chunk.initializeLightSources();
        ChunkSkyLightSources sources = chunk.getSkyLightSources();
        int floor = chunk.getMinY() - 1;
        SkySectionIndex empty = new SkySectionIndex();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                require(sources.getLowestSourceY(x, z) == UNBOUNDED
                    && empty.findLowestSourceY(chunk, -1, x, z, floor) == floor, "all-air column");
            }
        }
        require(!empty.didJump() && sources.getHighestLowestSourceY() == UNBOUNDED, "all-air chunk");

        BlockState slab = Blocks.OAK_SLAB.defaultBlockState();
        put(chunk, 0, -64, 0, Blocks.STONE.defaultBlockState());
        put(chunk, 15, -49, 15, Blocks.WATER.defaultBlockState());
        put(chunk, 4, -33, 2, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP));
        put(chunk, 5, -32, 2, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
        put(chunk, 14, 63, 0, Blocks.GLASS.defaultBlockState());
        put(chunk, 0, 159, 15, Blocks.TINTED_GLASS.defaultBlockState());
        put(chunk, 14, 319, 15, Blocks.STONE.defaultBlockState());
        chunk.initializeLightSources();

        int top = chunk.getHighestFilledSectionIndex();
        SkySectionIndex index = new SkySectionIndex();
        require(index.findLowestSourceY(chunk, top, 14, 15, floor) == 320 && !index.didJump(),
            "top of build height");
        require(index.findLowestSourceY(chunk, top, 0, 0, floor) == -63 && index.didJump(),
            "jump across empty sections to the bottom of the world");

        Method vanillaColumn = ChunkSkyLightSources.class.getDeclaredMethod(
            "findLowestSourceY", ChunkAccess.class, int.class, int.class, int.class
        );
        vanillaColumn.setAccessible(true);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int expected = (int) vanillaColumn.invoke(sources, chunk, top, x, z);
                require(index.findLowestSourceY(chunk, top, x, z, floor) == expected,
                    "indexed scan differs from vanilla at " + x + "," + z);
                require(sources.getLowestSourceY(x, z) == (expected == floor ? UNBOUNDED : expected),
                    "fillFrom differs from vanilla at " + x + "," + z);
            }
        }
        require(sources.getLowestSourceY(15, 15) == -48
            && sources.getLowestSourceY(4, 2) == -32
            && sources.getLowestSourceY(5, 2) == -32
            && sources.getLowestSourceY(14, 0) == UNBOUNDED
            && sources.getLowestSourceY(0, 15) == 160
            && sources.getHighestLowestSourceY() == 320, "damping, slab faces and transparent edge");
        require(LightStateLookup.getProtoState(chunk, localPos(chunk, 0, -65, 0)).is(Blocks.VOID_AIR)
            && LightStateLookup.getProtoState(chunk, localPos(chunk, 14, 63, 0)).is(Blocks.GLASS)
            && LightStateLookup.getProtoState(chunk, localPos(chunk, 0, 64, 0)).is(Blocks.AIR),
            "proto state at negative coordinates and build limits");
    }

    private static void testColumnSourceChangesDuringFill() {
        PalettedContainerFactory factory = paletteFactory();
        ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, LevelHeightAccessor.create(0, 64),
            factory, null);
        LevelChunkSection lower = chunk.getSection(0);
        LevelChunkSection upper = new LevelChunkSection(factory) {
            private boolean placed;

            @Override
            public BlockState getBlockState(int x, int y, int z) {
                if (!placed) {
                    placed = true;
                    lower.setBlockState(1, 8, 0, Blocks.STONE.defaultBlockState());
                }
                return super.getBlockState(x, y, z);
            }
        };
        upper.setBlockState(15, 0, 15, Blocks.STONE.defaultBlockState());
        chunk.getSections()[1] = upper;
        require(lower.hasOnlyAir(), "lower section starts empty");

        chunk.initializeLightSources();

        require(chunk.getSkyLightSources().getLowestSourceY(1, 0) == 9,
            "skylight scan sees the first block placed in a previously empty section");
    }

    private static void testSkySeeding() {
        ProtoChunk center = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        ProtoChunk north = newChunk(new ChunkPos(-2, -2), OVERWORLD_HEIGHT);
        ProtoChunk south = newChunk(new ChunkPos(-2, 0), OVERWORLD_HEIGHT);
        ProtoChunk west = newChunk(new ChunkPos(-3, -1), OVERWORLD_HEIGHT);
        ProtoChunk east = newChunk(new ChunkPos(-1, -1), OVERWORLD_HEIGHT);
        List<ProtoChunk> chunks = List.of(center, north, south, west, east);
        chunks.forEach(ProtoChunk::initializeLightSources);
        List<ChunkSkyLightSources> sources = chunks.stream().map(ProtoChunk::getSkyLightSources).toList();
        DataLayer lazyFull = new DataLayer(15);
        require(lazyFull.isDefinitelyHomogenous(), "lazy 15 fixture starts without bytes");
        verifySeeding(sources, -2, lazyFull, true, false, true, false);

        BlockState stone = Blocks.STONE.defaultBlockState();
        put(center, 0, -33, 0, stone);
        put(center, 1, -32, 0, stone);
        put(center, 2, -18, 0, stone);
        put(center, 3, -17, 0, stone);
        put(north, 4, -20, 15, stone);
        put(south, 5, -19, 0, stone);
        put(west, 15, -17, 6, stone);
        put(east, 0, -21, 7, stone);
        chunks.forEach(ProtoChunk::initializeLightSources);

        byte[] bytes = new byte[DataLayer.SIZE];
        new Random(9263).nextBytes(bytes);
        verifySeeding(sources, -2, new DataLayer(bytes.clone()), false, true, true, true);
        verifySeeding(sources, -2, new DataLayer(6), false, true, true, true);
        verifySeeding(sources, -1, new DataLayer(bytes.clone()), true, false, true, true);

        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                put(center, x, -33, z, stone);
            }
        }
        center.initializeLightSources();
        verifySeeding(sources, -3, new DataLayer(7), false, false, false, false);
        verifySeeding(sources, -3, new DataLayer(bytes.clone()), false, false, false, false);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                put(center, x, -17, z, stone);
            }
        }
        center.initializeLightSources();
        verifySeeding(sources, -1, new DataLayer(), true, false, false, true);
    }

    private static void verifySeeding(
        List<ChunkSkyLightSources> sources, int sectionY, DataLayer input,
        boolean full, boolean partial, boolean continues, boolean enqueues
    ) {
        ChunkSkyLightSources center = sources.get(0);
        DataLayer expected = input.copy();
        List<QueuePair> expectedQueue = new ArrayList<>();
        int bottom = SectionPos.sectionToBlockCoord(sectionY);
        boolean expectedContinuation = false;
        // Use vanilla's scalar DataLayer writes and original z/x/descending-y queue order.
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int lowest = center.getLowestSourceY(x, z);
                int north = z == 0 ? sources.get(1).getLowestSourceY(x, 15) : center.getLowestSourceY(x, z - 1);
                int south = z == 15 ? sources.get(2).getLowestSourceY(x, 0) : center.getLowestSourceY(x, z + 1);
                int west = x == 0 ? sources.get(3).getLowestSourceY(15, z) : center.getLowestSourceY(x - 1, z);
                int east = x == 15 ? sources.get(4).getLowestSourceY(0, z) : center.getLowestSourceY(x + 1, z);
                for (int y = bottom + 15; y >= Math.max(bottom, lowest); y--) {
                    expected.set(x, y - bottom, z, 15);
                    if (y == lowest || y < north || y < south || y < west || y < east) {
                        expectedQueue.add(new QueuePair(BlockPos.asLong(-32 + x, y, -16 + z),
                            QueueEntry.increaseSkySourceInDirections(
                                y == lowest, y < north, y < south, y < west, y < east
                            )));
                    }
                }
                expectedContinuation |= lowest < bottom;
            }
        }

        List<QueuePair> actualQueue = new ArrayList<>();
        SkySourceSeeder.Result result = SkySourceSeeder.seedSection(
            input, NEGATIVE_CHUNK, sectionY, center, sources.get(1), sources.get(2), sources.get(3), sources.get(4),
            (pos, entry) -> actualQueue.add(new QueuePair(pos, entry))
        );
        require(result.continuesBelow() == expectedContinuation && result.continuesBelow() == continues,
            "seeding continuation");
        require((result == SkySourceSeeder.Result.FULL_CONTINUE || result == SkySourceSeeder.Result.FULL_STOP) == full
            && (result == SkySourceSeeder.Result.PARTIAL_CONTINUE
                || result == SkySourceSeeder.Result.PARTIAL_STOP) == partial, "seeding path");
        require(actualQueue.equals(expectedQueue) && enqueues == !actualQueue.isEmpty(), "exact sky queue order and masks");
        compareLayers(expected, input, "seeded section " + sectionY);
        if (full) {
            require(!input.isDefinitelyHomogenous() && input.getData().length == 2048,
                "full section materializes the original lazy layer");
            for (byte packed : input.getData()) {
                require(packed == (byte) 0xFF, "full section uses materialized 0xFF bytes");
            }
        }
    }

    private static void testSkySeedingInterleaving(boolean raiseNorth) {
        ProtoChunk center = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        ProtoChunk north = newChunk(new ChunkPos(-2, -2), OVERWORLD_HEIGHT);
        BlockState stone = Blocks.STONE.defaultBlockState();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                put(center, x, 15, z, stone);
            }
        }
        center.initializeLightSources();
        north.initializeLightSources();
        ChunkSkyLightSources centerSources = center.getSkyLightSources();
        ChunkSkyLightSources northSources = north.getSkyLightSources();
        ChunkSkyLightSources empty = new ChunkSkyLightSources(OVERWORLD_HEIGHT);
        ProtoChunk changed = raiseNorth ? north : center;
        int changedZ = raiseNorth ? 15 : 0;
        FutureTask<Void> raiseSource = new FutureTask<>(() -> {
            put(changed, 4, 31, changedZ, stone);
            ChunkSkyLightSources changedSources = changed.getSkyLightSources();
            require(changedSources.update(changed, 4, 31, changedZ)
                && changedSources.getLowestSourceY(4, changedZ) == 32, "live source raised to 32");
            return null;
        });

        DataLayer layer = new DataLayer();
        List<QueuePair> queue = new ArrayList<>();
        SkySourceSeeder.seedSection(layer, NEGATIVE_CHUNK, 1, centerSources, northSources, empty, empty, empty,
            (pos, entry) -> {
                if (queue.isEmpty()) {
                    require(layer.get(4, 0, 0) == 0, "future column remains untouched at first enqueue");
                    Thread.ofPlatform().daemon().start(raiseSource);
                    try {
                        raiseSource.get(5, TimeUnit.SECONDS);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(error);
                    } catch (ExecutionException | TimeoutException error) {
                        throw new AssertionError(error);
                    }
                }
                queue.add(new QueuePair(pos, entry));
            });
        require(queue.size() == (raiseNorth ? 271 : 300), "live update preserves vanilla queue count");
        require(layer.get(4, 0, 0) == (raiseNorth ? 15 : 0), "live update preserves vanilla stored light");
    }

    private static void testBlockSources() {
        ProtoChunk chunk = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        BlockState lamp = Blocks.REDSTONE_LAMP.defaultBlockState();
        BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
        BlockState torch = Blocks.TORCH.defaultBlockState();
        BlockState light = Blocks.LIGHT.defaultBlockState().setValue(BlockStateProperties.LEVEL, 3);
        put(chunk, 15, 319, 15, torch);
        put(chunk, 4, 32, 6, lamp);
        put(chunk, 0, -48, 0, light);
        put(chunk, 15, -49, 0, glowstone);
        put(chunk, 0, -50, 15, torch);
        put(chunk, 2, -50, 0, lamp.setValue(BlockStateProperties.LIT, true));
        put(chunk, 1, -50, 0, torch);
        put(chunk, 0, -64, 15, glowstone);

        List<Emitter> expected = new ArrayList<>();
        chunk.findBlockLightSources((pos, state) -> expected.add(new Emitter(
            pos.asLong(), state.getLightEmission(), !state.canOcclude() || !state.useShapeForLightOcclusion()
        )));
        List<Emitter> actual = new ArrayList<>();
        BlockSourceScanner.scan(chunk, (pos, emission, emptyShape) ->
            actual.add(new Emitter(pos.asLong(), emission, emptyShape)));
        require(actual.equals(expected), "exact scanner parity with vanilla emitter positions, levels and shape flags");
        require(actual.stream().map(Emitter::pos).toList().equals(List.of(
            localPos(chunk, 0, -64, 15).asLong(), localPos(chunk, 1, -50, 0).asLong(),
            localPos(chunk, 2, -50, 0).asLong(), localPos(chunk, 0, -50, 15).asLong(),
            localPos(chunk, 15, -49, 0).asLong(), localPos(chunk, 0, -48, 0).asLong(),
            localPos(chunk, 15, 319, 15).asLong()
        )), "emitters ordered by section Y, then local Y, Z and X");
        require(actual.get(5).level() == 3 && actual.get(5).emptyShape(), "low-emission invisible light");

        actual.clear();
        BlockSourceScanner.scan(newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT), (pos, emission, emptyShape) ->
            actual.add(new Emitter(pos.asLong(), emission, emptyShape)));
        require(actual.isEmpty(), "empty block source scan");
    }

    private static void testLightEngines(MessageDigest digest) {
        ProtoChunk center = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        ChunkPos eastPos = new ChunkPos(-1, -1);
        ProtoChunk east = newChunk(eastPos, OVERWORLD_HEIGHT);
        List<ProtoChunk> chunks = List.of(center, east);
        BlockPos lamp = localPos(center, 15, -48, 8);
        BlockPos acrossBoundary = lamp.east();
        BlockPos belowBoundary = lamp.below();
        BlockPos roof = localPos(center, 7, -34, 8);
        BlockPos sheltered = roof.below();
        BlockState stone = Blocks.STONE.defaultBlockState();
        put(center, 15, -48, 8, Blocks.GLOWSTONE.defaultBlockState());
        put(center, 1, 47, 1, Blocks.GLASS.defaultBlockState());
        put(east, 3, -63, 2, Blocks.TORCH.defaultBlockState());
        for (int z = 6; z <= 10; z++) {
            for (int x = 5; x <= 9; x++) {
                put(center, x, -34, z, stone);
            }
        }
        chunks.forEach(ProtoChunk::initializeLightSources);

        ChunkProvider combinedSource = new ChunkProvider(center, chunks);
        ChunkProvider directSource = new ChunkProvider(center, chunks);
        LevelLightEngine combined = new LevelLightEngine(combinedSource, true, true);
        BlockLightEngine block = new BlockLightEngine(directSource);
        SkyLightEngine sky = new SkyLightEngine(directSource);
        initializeEngines(chunks, List.of(combined, block, sky));

        verifyPropagation(combined, block, sky, combinedSource, directSource, digest);
        require(block.getLightValue(lamp) == 15 && block.getLightValue(acrossBoundary) == 14
            && block.getLightValue(belowBoundary) == 14, "block light crosses chunk and section boundaries");
        require(sky.getLightValue(roof.above()) == 15 && sky.getLightValue(sheltered) < 15,
            "roof shades skylight");
        require(combined.getRawBrightness(acrossBoundary, 15) == 14, "raw brightness uses block light");
        require(combined.getRawBrightness(roof.above(), 0) == 15, "raw brightness uses open skylight");

        BlockState air = Blocks.AIR.defaultBlockState();
        put(center, 15, -48, 8, air);
        put(center, 7, -34, 8, air);
        center.initializeLightSources();
        for (LightEventListener engine : List.of(combined, block, sky)) {
            engine.checkBlock(lamp);
            engine.checkBlock(roof);
        }
        verifyPropagation(combined, block, sky, combinedSource, directSource, digest);
        require(block.getLightValue(acrossBoundary) == 0 && block.getLightValue(belowBoundary) == 0,
            "removing the emitter clears block light across boundaries");
        require(sky.getLightValue(sheltered) == 15, "opening roof restores direct skylight");

        ProtoChunk nether = new ProtoChunk(
            NEGATIVE_CHUNK, UpgradeData.EMPTY, LevelHeightAccessor.create(0, 256), paletteFactory(), null
        ) {
            @Override
            public ChunkSkyLightSources getSkyLightSources() {
                throw new AssertionError("block-only engine requested Nether skylight sources");
            }
        };
        BlockPos netherLamp = localPos(nether, 8, 32, 8);
        put(nether, 8, 32, 8, Blocks.GLOWSTONE.defaultBlockState());
        ChunkProvider netherSource = new ChunkProvider(nether, List.of(nether));
        ChunkProvider directNetherSource = new ChunkProvider(nether, List.of(nether));
        LevelLightEngine blockOnly = new LevelLightEngine(netherSource, true, false);
        BlockLightEngine netherBlock = new BlockLightEngine(directNetherSource);
        initializeEngines(List.of(nether), List.of(blockOnly, netherBlock));
        verifyPropagation(blockOnly, netherBlock, null, netherSource, directNetherSource, digest);
        LayerLightEventListener noSky = blockOnly.getLayerListener(LightLayer.SKY);
        SectionPos netherSection = SectionPos.of(netherLamp);
        blockOnly.queueSectionData(LightLayer.SKY, netherSection, new DataLayer(15));
        require(noSky.getDataLayerData(netherSection) == null && noSky.getLightValue(netherLamp) == 0
            && !blockOnly.hasLightWork() && blockOnly.getRawBrightness(netherLamp.east(), 0) == 14,
            "Nether has block light and ignores skylight data");
    }

    private static void testComplexPropagation(MessageDigest digest) {
        ProtoChunk center = newChunk(NEGATIVE_CHUNK, OVERWORLD_HEIGHT);
        ProtoChunk east = newChunk(new ChunkPos(-1, -1), OVERWORLD_HEIGHT);
        List<ProtoChunk> chunks = List.of(center, east);
        List<BlockState> filters = List.of(Blocks.STONE.defaultBlockState(), Blocks.TINTED_GLASS.defaultBlockState(),
            Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP),
            Blocks.OAK_STAIRS.defaultBlockState(), Blocks.WATER.defaultBlockState(), Blocks.GLASS.defaultBlockState());
        for (ProtoChunk chunk : chunks) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    put(chunk, x, -52, z, filters.getFirst());
                    put(chunk, x, 49, z, filters.get(x % filters.size()));
                }
            }
        }
        // Keep a vertical storage gap on the west and reach it from the neighboring section.
        put(east, 0, 0, 8, Blocks.GLOWSTONE.defaultBlockState());
        chunks.forEach(ProtoChunk::initializeLightSources);

        ChunkProvider combinedSource = new ChunkProvider(center, chunks);
        ChunkProvider directSource = new ChunkProvider(center, chunks);
        LevelLightEngine combined = new LevelLightEngine(combinedSource, true, true);
        BlockLightEngine block = new BlockLightEngine(directSource);
        SkyLightEngine sky = new SkyLightEngine(directSource);
        List<LightEventListener> engines = List.of(combined, block, sky);
        initializeEngines(chunks, engines);
        verifyPropagation(combined, block, sky, combinedSource, directSource, digest);

        for (int phase = 0; phase < 4; phase++) {
            for (int z = 0; z < 16; z++) {
                setAndCheck(center, 15, 49, z, phase == 1 ? Blocks.AIR.defaultBlockState() : filters.get(z % 6), engines);
                setAndCheck(east, 0, 49, z, phase == 2 ? Blocks.AIR.defaultBlockState() : filters.get((z + phase) % 6),
                    engines);
            }
            setAndCheck(east, 0, 0, 8, phase % 2 == 0 ? Blocks.AIR.defaultBlockState() : Blocks.TORCH.defaultBlockState(),
                engines);
            verifyPropagation(combined, block, sky, combinedSource, directSource, digest);
            digestSources(chunks, digest);
        }

        // The End, like the Nether, has only the block engine.
        ProtoChunk end = newChunk(NEGATIVE_CHUNK, LevelHeightAccessor.create(0, 256));
        put(end, 15, 63, 15, Blocks.END_STONE.defaultBlockState());
        put(end, 14, 64, 15, Blocks.END_ROD.defaultBlockState());
        ChunkProvider combinedEnd = new ChunkProvider(end, List.of(end));
        ChunkProvider directEnd = new ChunkProvider(end, List.of(end));
        LevelLightEngine endLight = new LevelLightEngine(combinedEnd, true, false);
        BlockLightEngine endBlock = new BlockLightEngine(directEnd);
        initializeEngines(List.of(end), List.of(endLight, endBlock));
        verifyPropagation(endLight, endBlock, null, combinedEnd, directEnd, digest);
        put(end, 14, 64, 15, Blocks.AIR.defaultBlockState());
        endLight.checkBlock(localPos(end, 14, 64, 15));
        endBlock.checkBlock(localPos(end, 14, 64, 15));
        verifyPropagation(endLight, endBlock, null, combinedEnd, directEnd, digest);
    }

    private static void testCustomStorage(MessageDigest digest) {
        BlockPos emitter = new BlockPos(4, 2, 4);
        ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, OVERWORLD_HEIGHT, paletteFactory(), null) {
            @Override
            public BlockState getBlockState(BlockPos pos) {
                return emitter.equals(pos) ? Blocks.GLOWSTONE.defaultBlockState() : super.getBlockState(pos);
            }
        };
        ChunkProvider provider = new ChunkProvider(chunk, List.of(chunk));
        BlockLightEngine block = new BlockLightEngine(provider);
        SectionPos section = SectionPos.of(emitter);
        block.updateSectionStatus(section, false);
        block.setLightEnabled(chunk.getPos(), true);
        int[] customWrites = {0};
        DataLayer original = new DataLayer() {
            @Override
            public DataLayer copy() {
                return new DataLayer() {
                    @Override
                    public void set(int x, int y, int z, int value) {
                        customWrites[0]++;
                        super.set(x, y, z, value);
                    }
                };
            }
        };
        block.queueSectionData(section.asLong(), original);
        block.runLightUpdates();
        block.checkBlock(emitter);
        require(block.runLightUpdates() > 0, "custom chunk emits");
        DataLayer written = block.getDataLayerData(section);
        require(written != original && original.isEmpty() && !written.isDefinitelyHomogenous(), "custom layer COW");
        require(customWrites[0] > 1, "light engine preserves virtual writes on a custom layer");
        require(block.getLightValue(emitter) == 15 && block.getLightValue(emitter.above()) == 14,
            "custom chunk state lookup and custom layer writes");
        digestLayer(written, digest);
    }

    private static void testNestedPublicationAtFace() {
        BlockPos emitter = new BlockPos(15, 8, 8);
        BlockPos receiver = emitter.below();
        SectionPos section = SectionPos.of(emitter);
        class FaceChunk extends ProtoChunk {
            private ChunkProvider provider;
            private BlockLightEngine engine;
            private DataLayer retained;
            private List<LightUpdate> nestedUpdates;

            FaceChunk() {
                super(ChunkPos.ZERO, UpgradeData.EMPTY, OVERWORLD_HEIGHT, paletteFactory(), null);
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                if (receiver.equals(pos)) {
                    if (retained == null) {
                        engine.runLightUpdates();
                        retained = engine.getDataLayerData(section);
                        require(retained.get(15, 7, 8) == 0, "receiver at nested publication");
                        nestedUpdates = List.copyOf(provider.updates);
                        provider.updates.clear();
                    }
                    return Blocks.AIR.defaultBlockState();
                }
                return emitter.equals(pos) ? Blocks.GLOWSTONE.defaultBlockState() : Blocks.STONE.defaultBlockState();
            }
        }
        FaceChunk chunk = new FaceChunk();
        chunk.provider = new ChunkProvider(chunk, List.of(chunk));
        chunk.engine = new BlockLightEngine(chunk.provider);
        chunk.engine.setLightEnabled(ChunkPos.ZERO, true);
        chunk.engine.updateSectionStatus(section, false);
        chunk.engine.runLightUpdates();
        chunk.provider.updates.clear();

        chunk.engine.checkBlock(emitter);
        int updates = chunk.engine.runLightUpdates();

        List<LightUpdate> face = List.of(new LightUpdate(LightLayer.BLOCK, SectionPos.of(0, 0, 0)),
            new LightUpdate(LightLayer.BLOCK, SectionPos.of(1, 0, 0)));
        require(chunk.retained != null && chunk.retained.get(15, 7, 8) == 0,
            "outer propagation preserves the bytes retained at nested publication");
        require(face.equals(chunk.nestedUpdates), "nested face notifications: " + chunk.nestedUpdates);
        require(face.equals(chunk.provider.updates), "outer face notifications: " + chunk.provider.updates);
        require(chunk.engine.getLightValue(receiver) == 14 && updates == 3, "face receiver brightness and update count");
    }

    private static void testNestedPublicationDuringDampening() {
        BlockPos emitter = new BlockPos(15, 8, 8);
        BlockPos receiver = emitter.below();
        SectionPos section = SectionPos.of(emitter);
        class PublishingState extends BlockState {
            private ChunkProvider provider;
            private BlockLightEngine engine;
            private DataLayer retained;
            private List<LightUpdate> nestedUpdates;

            PublishingState() {
                super(Blocks.AIR, new Property<?>[0], new Comparable<?>[0]);
                initCache();
            }

            @Override
            public int getLightDampening() {
                if (retained == null && engine != null) {
                    engine.runLightUpdates();
                    retained = engine.getDataLayerData(section);
                    require(retained.get(15, 7, 8) == 0, "receiver at dampening nested publication");
                    nestedUpdates = List.copyOf(provider.updates);
                    provider.updates.clear();
                }
                return 0;
            }
        }
        PublishingState publishingAir = new PublishingState();
        ProtoChunk chunk = new ProtoChunk(ChunkPos.ZERO, UpgradeData.EMPTY, OVERWORLD_HEIGHT, paletteFactory(), null) {
            @Override
            public BlockState getBlockState(BlockPos pos) {
                if (receiver.equals(pos)) {
                    return publishingAir;
                }
                return emitter.equals(pos) ? Blocks.GLOWSTONE.defaultBlockState() : Blocks.STONE.defaultBlockState();
            }
        };
        ChunkProvider provider = new ChunkProvider(chunk, List.of(chunk));
        BlockLightEngine engine = new BlockLightEngine(provider);
        publishingAir.provider = provider;
        publishingAir.engine = engine;
        engine.setLightEnabled(ChunkPos.ZERO, true);
        engine.updateSectionStatus(section, false);
        engine.runLightUpdates();
        provider.updates.clear();

        engine.checkBlock(emitter);
        int updates = engine.runLightUpdates();

        List<LightUpdate> face = List.of(new LightUpdate(LightLayer.BLOCK, SectionPos.of(0, 0, 0)),
            new LightUpdate(LightLayer.BLOCK, SectionPos.of(1, 0, 0)));
        require(publishingAir.retained != null && publishingAir.retained.get(15, 7, 8) == 0,
            "outer dampening propagation preserves the bytes retained at nested publication");
        require(face.equals(publishingAir.nestedUpdates), "dampening nested face notifications: " + publishingAir.nestedUpdates);
        require(face.equals(provider.updates), "dampening outer face notifications: " + provider.updates);
        require(engine.getLightValue(receiver) == 14 && updates == 3,
            "dampening face receiver brightness and update count");
    }

    private static void testNestedPublicationDuringChunkLookup() {
        ProtoChunk center = newChunk(ChunkPos.ZERO, OVERWORLD_HEIGHT);
        ProtoChunk west = newChunk(new ChunkPos(-1, 0), OVERWORLD_HEIGHT);
        BlockPos emitter = new BlockPos(0, 8, 8);
        BlockPos receiver = emitter.east();
        SectionPos section = SectionPos.of(emitter);
        BlockState stone = Blocks.STONE.defaultBlockState();
        put(center, 0, 8, 8, Blocks.GLOWSTONE.defaultBlockState());
        put(west, 15, 8, 8, stone);
        for (Direction direction : DIRECTIONS) {
            BlockPos neighbor = emitter.relative(direction);
            if (neighbor.getX() >= 0 && !neighbor.equals(receiver)) {
                put(center, neighbor.getX(), neighbor.getY(), neighbor.getZ(), stone);
            }
            neighbor = receiver.relative(direction);
            if (!neighbor.equals(emitter)) {
                put(center, neighbor.getX(), neighbor.getY(), neighbor.getZ(), stone);
            }
        }

        class PublishingProvider extends ChunkProvider {
            private BlockLightEngine engine;
            private DataLayer retained;

            PublishingProvider() {
                super(center, List.of(center, west));
            }

            @Override
            public LightChunk getChunkForLighting(int x, int z) {
                if (x == -1 && z == 0 && engine != null && retained == null) {
                    // West is visited before east, where propagation writes to the emitter's section again.
                    engine.runLightUpdates();
                    retained = engine.getDataLayerData(section);
                }
                return super.getChunkForLighting(x, z);
            }
        }
        PublishingProvider provider = new PublishingProvider();
        BlockLightEngine engine = new BlockLightEngine(provider);
        engine.setLightEnabled(ChunkPos.ZERO, true);
        engine.updateSectionStatus(section, false);
        engine.runLightUpdates();
        provider.engine = engine;

        engine.checkBlock(emitter);
        engine.runLightUpdates();

        require(provider.retained != null && provider.retained.get(1, 8, 8) == 0,
            "native chunk lookup preserves the layer retained at nested publication");
        require(engine.getLightValue(receiver) == 14, "native chunk lookup reaches the receiver");
    }

    private static void testStaleIncreaseDrainStats() throws ReflectiveOperationException {
        ProtoChunk chunk = newChunk(ChunkPos.ZERO, OVERWORLD_HEIGHT);
        BlockLightEngine engine = new BlockLightEngine(new ChunkProvider(chunk, List.of(chunk)));
        Method enqueue = LightEngine.class.getDeclaredMethod("enqueueIncrease", long.class, long.class);
        enqueue.setAccessible(true);
        BlockPos origin = new BlockPos(8, 8, 8);
        engine.updateSectionStatus(SectionPos.of(origin), false);
        engine.runLightUpdates();
        LuxStrideStats.Snapshot before = LuxStrideStats.snapshot();
        enqueue.invoke(engine, origin.asLong(), QueueEntry.increaseOnlyOneDirection(5, true, Direction.EAST));
        require(engine.runLightUpdates() == 1, "stale increase still counts as an update");
        LuxStrideStats.Snapshot after = LuxStrideStats.snapshot();
        require(before.fastStateLookups() == after.fastStateLookups()
            && before.emptyShapeShortcuts() == after.emptyShapeShortcuts(),
            "stale increase did not look up block states or skip shape checks");
    }

    private static void setAndCheck(
        ProtoChunk chunk, int x, int y, int z, BlockState state, List<LightEventListener> engines
    ) {
        put(chunk, x, y, z, state);
        boolean empty = chunk.getSection(chunk.getSectionIndex(y)).hasOnlyAir();
        chunk.getSkyLightSources().update(chunk, x, y, z);
        BlockPos pos = localPos(chunk, x, y, z);
        SectionPos section = SectionPos.of(pos);
        for (LightEventListener engine : engines) {
            engine.updateSectionStatus(section, empty);
            engine.checkBlock(pos);
        }
    }

    private static void digestSources(List<ProtoChunk> chunks, MessageDigest digest) {
        ByteBuffer height = ByteBuffer.allocate(Integer.BYTES);
        for (ProtoChunk chunk : chunks) {
            ChunkSkyLightSources sources = chunk.getSkyLightSources();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    height.putInt(0, sources.getLowestSourceY(x, z));
                    digest.update(height.array());
                }
            }
        }
    }

    private static void digestLayer(DataLayer data, MessageDigest digest) {
        if (data == null) {
            digest.update((byte) 0);
        } else if (data.isEmpty()) {
            digest.update((byte) 1);
        } else if (data.isDefinitelyHomogenous()) {
            digest.update((byte) 2);
            digest.update((byte) data.get(0, 0, 0));
        } else {
            digest.update((byte) 3);
            digest.update(data.getData());
        }
    }

    private static void benchmark(String scenario) throws NoSuchAlgorithmException {
        boolean sky = switch (scenario) {
            case "sky-flood" -> true;
            case "block-grid" -> false;
            default -> throw new IllegalArgumentException(scenario);
        };
        List<ProtoChunk> chunks = new ArrayList<>();
        for (int z = -3; z <= 2; z++) {
            for (int x = -3; x <= 2; x++) {
                ProtoChunk chunk = newChunk(new ChunkPos(x, z), OVERWORLD_HEIGHT);
                chunks.add(chunk);
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        put(chunk, lx, 63, lz, Blocks.STONE.defaultBlockState());
                    }
                }
                // Support the roof and grid sections even during the open and off phases.
                put(chunk, 0, sky ? 129 : 64, 0, Blocks.GLASS.defaultBlockState());
                chunk.initializeLightSources();
            }
        }
        LightChunkGetter provider = new ChunkProvider(chunks.getFirst(), chunks) {
            @Override
            public void onLightUpdate(LightLayer layer, SectionPos section) {
            }
        };
        LightEngine<?, ?> engine = sky ? new SkyLightEngine(provider) : new BlockLightEngine(provider);
        List<LightEventListener> engines = List.of(engine);
        initializeEngines(chunks, engines);
        engine.runLightUpdates();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");

        int warmup = 12;
        long nanos = 0;
        long onNanos = 0;
        long offNanos = 0;
        long updates = 0;
        for (int cycle = -warmup; cycle < 16; cycle++) {
            for (boolean on : new boolean[] {true, false}) {
                BlockState state = on ? (sky ? Blocks.STONE : Blocks.GLOWSTONE).defaultBlockState()
                    : Blocks.AIR.defaultBlockState();
                int y = sky ? 128 : 65;
                int stride = sky ? 1 : 2;
                for (ProtoChunk chunk : chunks) {
                    ChunkPos chunkPos = chunk.getPos();
                    if (chunkPos.x() == -3 || chunkPos.x() == 2 || chunkPos.z() == -3 || chunkPos.z() == 2) {
                        continue;
                    }
                    for (int z = 0; z < 16; z += stride) {
                        for (int x = 0; x < 16; x += stride) {
                            setAndCheck(chunk, x, y, z, state, engines);
                        }
                    }
                }
                long start = System.nanoTime();
                int entries = engine.runLightUpdates();
                long elapsed = System.nanoTime() - start;
                if (cycle >= 0) {
                    nanos += elapsed;
                    onNanos += on ? elapsed : 0;
                    offNanos += on ? 0 : elapsed;
                    updates += entries;
                    for (ProtoChunk chunk : chunks) {
                        for (int sectionY = chunk.getMinSectionY() - 1; sectionY <= chunk.getMaxSectionY(); sectionY++) {
                            digestLayer(engine.getDataLayerData(SectionPos.of(chunk.getPos(), sectionY)), digest);
                        }
                    }
                    digestSources(chunks, digest);
                }
                int receiver = engine.getLightValue(new BlockPos(0, sky ? 127 : 65, 0));
                require((sky ? receiver < 15 : receiver > 0) == on, "benchmark receiver switched");
            }
        }
        Bootstrap.realStdoutPrintln(String.format(Locale.ROOT,
            "Propagation benchmark %s %.3f ms (on %.3f ms, off %.3f ms), %d updates, %s",
            scenario, nanos / 1e6, onNanos / 1e6, offNanos / 1e6, updates, HexFormat.of().formatHex(digest.digest())));
    }

    private static void initializeEngines(List<ProtoChunk> chunks, List<LightEventListener> engines) {
        for (LightEventListener engine : engines) {
            for (ProtoChunk chunk : chunks) {
                for (int index = 0; index < chunk.getSectionsCount(); index++) {
                    if (!chunk.getSection(index).hasOnlyAir()) {
                        engine.updateSectionStatus(SectionPos.of(chunk.getPos(), chunk.getSectionYFromSectionIndex(index)),
                            false);
                    }
                }
            }
            for (ProtoChunk chunk : chunks) {
                engine.propagateLightSources(chunk.getPos());
            }
        }
    }

    private static void verifyPropagation(
        LevelLightEngine combined, BlockLightEngine block, SkyLightEngine sky,
        ChunkProvider combinedSource, ChunkProvider directSource, MessageDigest digest
    ) {
        require(combined.hasLightWork(), "engine has queued propagation");
        int combinedUpdates = combined.runLightUpdates();
        int directUpdates = block.runLightUpdates() + (sky == null ? 0 : sky.runLightUpdates());
        require(combinedUpdates > 0 && combinedUpdates == directUpdates, "combined and direct engine update counts");
        require(!combined.hasLightWork() && !block.hasLightWork() && (sky == null || !sky.hasLightWork()),
            "real engine queues drained");
        require(!combinedSource.updates.isEmpty() && combinedSource.updates.equals(directSource.updates),
            "matching light update notifications");
        digest.update(ByteBuffer.allocate(2 * Integer.BYTES)
            .putInt(combinedUpdates).putInt(combinedSource.updates.size()).array());
        ByteBuffer record = ByteBuffer.allocate(Long.BYTES + 1);
        for (LightUpdate update : combinedSource.updates) {
            record.clear();
            record.putLong(update.section().asLong()).put((byte) update.layer().ordinal());
            digest.update(record.array());
        }

        combinedSource.updates.clear();
        directSource.updates.clear();
        int eastEdge = sky == null ? -1 : 0;
        for (LightLayer layer : LightLayer.values()) {
            LayerLightEventListener expected = layer == LightLayer.BLOCK ? block : sky;
            LayerLightEventListener actual = combined.getLayerListener(layer);
            for (int z = -2; z <= 0; z++) {
                for (int x = -3; x <= eastEdge; x++) {
                    for (int y = combined.getMinLightSection(); y < combined.getMaxLightSection(); y++) {
                        SectionPos section = SectionPos.of(x, y, z);
                        DataLayer data = actual.getDataLayerData(section);
                        compareLayers(expected == null ? null : expected.getDataLayerData(section), data,
                            layer + " layer at " + section);
                        digestLayer(data, digest);
                    }
                }
            }
        }
    }

    private static void compareLayers(DataLayer expected, DataLayer actual, String context) {
        if (expected == null || actual == null) {
            require(expected == actual, context + " layer presence");
            return;
        }
        require(expected.isDefinitelyHomogenous() == actual.isDefinitelyHomogenous(), context + " storage tag");
        if (expected.isDefinitelyHomogenous()) {
            require(expected.get(0, 0, 0) == actual.get(0, 0, 0), context + " lazy default");
        } else {
            require(Arrays.equals(expected.getData(), actual.getData()), context + " materialized bytes");
        }
    }

    private static ProtoChunk newChunk(ChunkPos pos, LevelHeightAccessor height) {
        return new ProtoChunk(pos, UpgradeData.EMPTY, height, paletteFactory(), null);
    }

    private static PalettedContainerFactory paletteFactory() {
        // These fixtures only create sections. Serialization and worldgen do not participate.
        IdMapper<Holder<Biome>> biomeIds = new IdMapper<>();
        Holder<Biome> biome = Holder.direct(new Biome.BiomeBuilder().hasPrecipitation(false)
            .temperature(0.5F).downfall(0.5F)
            .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build());
        biomeIds.add(biome);
        return new PalettedContainerFactory(Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
            Blocks.AIR.defaultBlockState(), null, Strategy.createForBiomes(biomeIds), biome, null);
    }

    private static void put(ProtoChunk chunk, int x, int y, int z, BlockState state) {
        // Section writes keep fixture setup independent of world-generation heightmaps and tags.
        chunk.getSection(chunk.getSectionIndex(y)).setBlockState(x, y & 15, z, state);
    }

    private static BlockPos localPos(ProtoChunk chunk, int x, int y, int z) {
        return new BlockPos(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private record QueuePair(long pos, long entry) {
    }

    private record Emitter(long pos, int level, boolean emptyShape) {
    }

    private record LightUpdate(LightLayer layer, SectionPos section) {
    }

    private static class ChunkProvider implements LightChunkGetter {
        private final ProtoChunk level;
        private final List<ProtoChunk> chunks;
        private final List<LightUpdate> updates = new ArrayList<>();

        private ChunkProvider(ProtoChunk level, List<ProtoChunk> chunks) {
            this.level = level;
            this.chunks = chunks;
        }

        @Override
        public LightChunk getChunkForLighting(int x, int z) {
            for (ProtoChunk chunk : chunks) {
                ChunkPos pos = chunk.getPos();
                if (pos.x() == x && pos.z() == z) {
                    return chunk;
                }
            }
            return null;
        }

        @Override
        public BlockGetter getLevel() {
            return level;
        }

        @Override
        public void onLightUpdate(LightLayer layer, SectionPos section) {
            updates.add(new LightUpdate(layer, section));
        }
    }

    private static final class ProbeEngine extends LightEngine<LayerMap, ProbeStorage> {
        private final List<QueuePair> trace = new ArrayList<>();

        private ProbeEngine(LightChunkGetter provider) {
            super(provider, new ProbeStorage(provider));
        }

        private ProbeStorage storage() {
            return storage;
        }

        private boolean occludes(BlockState from, BlockState to, Direction direction) {
            return shapeOccludes(from, to, direction);
        }

        @Override
        public void enqueueDecrease(long pos, long entry) {
            super.enqueueDecrease(pos, entry);
        }

        @Override
        public void enqueueIncrease(long pos, long entry) {
            super.enqueueIncrease(pos, entry);
        }

        @Override
        protected void checkNode(long pos) {
            throw new AssertionError("unexpected node check");
        }

        @Override
        protected void propagateIncrease(long pos, long entry, int level) {
            trace.add(new QueuePair(pos, entry));
        }

        @Override
        protected void propagateDecrease(long pos, long entry) {
            trace.add(new QueuePair(pos, entry));
        }

        @Override
        public void propagateLightSources(ChunkPos pos) {
            throw new AssertionError("unexpected source propagation");
        }
    }

    private static final class ProbeStorage extends LayerLightSectionStorage<LayerMap> {
        private ProbeStorage(LightChunkGetter provider) {
            super(LightLayer.BLOCK, provider, new LayerMap(new CountingLayers()));
        }

        private void install(long section, DataLayer layer) {
            updatingSectionData.setLayer(section, layer);
            changedSections.add(section);
        }

        private void publish() {
            swapSectionMap();
        }

        @Override
        protected int getLightValue(long pos) {
            DataLayer layer = getDataLayer(SectionPos.blockToSection(pos), false);
            BlockPos block = BlockPos.of(pos);
            return layer == null ? 0 : layer.get(block.getX() & 15, block.getY() & 15, block.getZ() & 15);
        }
    }

    private static final class LayerMap extends DataLayerStorageMap<LayerMap> {
        private final CountingLayers backing;

        private LayerMap(CountingLayers backing) {
            super(backing);
            this.backing = backing;
        }

        @Override
        public LayerMap copy() {
            CountingLayers copy = new CountingLayers();
            copy.putAll(backing);
            return new LayerMap(copy);
        }
    }

    private static final class CountingLayers extends Long2ObjectOpenHashMap<DataLayer> {
        private static final long serialVersionUID = 1L;
        private int reads;

        @Override
        public DataLayer get(long key) {
            reads++;
            return super.get(key);
        }
    }
}
