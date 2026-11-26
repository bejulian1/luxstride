package no.julian.luxstride.bench;

import java.util.*;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

class LightBenchFixture {
    static final String[] FACING={"north","east","south","west"};
    static final int PRESERVE=Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    final ServerLevel level;
    final String scene;
    final SortedSet<ChunkPos> targets=new TreeSet<>(LightingOracle.ORDER), pins=new TreeSet<>(LightingOracle.ORDER);
    private final Map<String,BlockState> states=new HashMap<>();
    final Map<String,Number> readings=new LinkedHashMap<>();
    private final List<BlockState> emitters=new ArrayList<>();
    AdversarialGallery gallery;
    int initialSky;

    LightBenchFixture(ServerLevel level,String scene) {
        this.level=level; this.scene=scene;
    }

    static SortedSet<ChunkPos> ring(Collection<ChunkPos> centers,int radius) {
        var result=new TreeSet<>(LightingOracle.ORDER);
        for (var p:centers) for(int x=-radius;x<=radius;x++) for(int z=-radius;z<=radius;z++)
            result.add(new ChunkPos(p.x()+x,p.z()+z));
        return result;
    }

    static List<ChunkPos> grid(int low,int high) {
        var keys=new ArrayList<ChunkPos>();
        for(int cx=low;cx<=high;cx++) for(int cz=low;cz<=high;cz++) keys.add(new ChunkPos(cx,cz));
        return keys;
    }

    void pin(Collection<ChunkPos> keys) {
        if (scene.equals("l1-chunkgen") || level.dimension()==Level.NETHER) {
            // Adjacent decorations can read and write the same blocks. Finish each
            // FEATURES request in coordinate order before forced tickets fan out.
            int radius=ChunkLevel.byStatus(ChunkStatus.FEATURES)-ChunkMap.FORCED_TICKET_LEVEL;
            for (var p:ring(keys,radius)) {
                var chunk=level.getChunkSource().getChunk(p.x(),p.z(),ChunkStatus.FEATURES,true);
                if (chunk==null || chunk.getPersistedStatus()!=ChunkStatus.FEATURES)
                    throw new IllegalStateException("Expected cold FEATURES chunk "+p);
            }
        }
        for(var p:keys) {
            level.setChunkForced(p.x(),p.z(),true);
            if (!(level.getChunkSource().getChunk(p.x(),p.z(),ChunkStatus.FULL,true) instanceof LevelChunk))
                throw new IllegalStateException("Missing FULL "+p);
            pins.add(p);
        }
    }

    void prepare() {
        if (level.getSeed()!=263) throw new IllegalStateException("Unexpected world seed");
        boolean overworld=level.dimension()==Level.OVERWORLD;
        if (level.dimensionType().hasSkyLight()!=(level.dimension()!=Level.NETHER)
                || level.getMinY()!=(overworld?-64:0) || level.getMaxY()!=(overworld?319:255))
            throw new IllegalStateException("Unexpected dimension type "+level.dimension());
        if (scene.equals("l1-chunkgen")) {
            if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator noise)
                    || !noise.generatorSettings().value().disableMobGeneration())
                throw new IllegalStateException("Expected mob-free stock Overworld settings");
            var warm=grid(768,772); pin(warm); fence("warmup");
            if (LightWork.AUDIT) new LightBarrier(level,"qualify-warm").qualify(warm);
            targets.addAll(grid(1024,1036));
            for (var p:targets) if (level.getChunkSource().getChunkNow(p.x(),p.z())!=null)
                throw new IllegalStateException("Warm target "+p);
            return;
        }
        Collection<ChunkPos> footprint;
        if (scene.equals("l4-adversarial-parity")) {
            gallery=new AdversarialGallery(this); footprint=gallery.footprint();
        } else footprint=grid(-2,1);
        targets.addAll(ring(footprint,1));
        pin(ring(targets,1));
        if (gallery!=null) gallery.build();
        else if (scene.equals("l2-sky-flood")) buildFlood();
        else if (scene.equals("l3-block-grid")) buildEmitterGrid();
        else throw new IllegalArgumentException(scene);
        fence("prepare");
        if (LightWork.AUDIT) new LightBarrier(level,"qualify").qualify(List.copyOf(pins));
        initialSky=level.getBrightness(LightLayer.SKY,new BlockPos(0,127,0));
    }

    BlockState state(String description) {
        return states.computeIfAbsent(description,key -> {
            try { return BlockStateParser.parseForBlock(level.registryAccess().lookupOrThrow(Registries.BLOCK),key,false).blockState(); }
            catch (Exception e) { throw new IllegalArgumentException(key,e); }
        });
    }
    void put(int x,int y,int z,String description) { put(new BlockPos(x,y,z),state(description),PRESERVE); }
    void put(BlockPos p,BlockState state,int flags) {
        level.setBlock(p,state,flags,512);
        if (level.getBlockState(p)!=state) throw new IllegalStateException("Placement failed at "+p+": "+state);
    }

    void fill(int x1,int y1,int z1,int x2,int y2,int z2,String description) {
        var block=state(description); var p=new BlockPos.MutableBlockPos();
        for(int x=x1;x<=x2;x++) for(int z=z1;z<=z2;z++) for(int y=y1;y<=y2;y++)
            put(p.set(x,y,z),block,PRESERVE);
    }

    private void buildFlood() {
        fill(-32,64,-32,31,64,31,"stone");
        for(int tx=0;tx<8;tx++) for(int tz=0;tz<8;tz++) {
            int x=-28+8*tx,z=-28+8*tz;
            switch ((tx+3*tz)%6) {
                case 0 -> fill(x,65,z,x,68,z,"stone");
                case 1 -> { put(x,65,z,"stone_slab[type=bottom]"); put(x+1,65,z,"stone_slab[type=top]"); }
                case 2 -> put(x,65,z,"stone_stairs[facing="+FACING[tx%4]+"]");
                case 3 -> { fill(x-1,65,z-1,x+1,65,z+1,"glass"); put(x,65,z,"water"); }
                case 4 -> put(x,65,z,"oak_leaves[persistent=true]");
                case 5 -> fill(x-1,65,z,x+1,68,z,"tinted_glass");
            }
        }
    }

    private void buildEmitterGrid() {
        fill(-32,64,-32,31,64,31,"stone");
        for(int i=0;i<32;i++) for(int j=0;j<32;j++) {
            int x=-32+2*i,z=-32+2*j;
            emitters.add(state(switch ((i+j)%3) {
                case 0 -> "glowstone"; case 1 -> "lantern";
                default -> "light[level="+(1+(7*i+3*j)%15)+"]";
            }));
            String half=(i%2==0?"top":"bottom");
            switch ((i+2*j)%5) {
                case 0 -> put(x+1,65,z,"tinted_glass");
                case 1 -> put(x+1,65,z,"stone_slab[type="+half+"]");
                case 2 -> put(x+1,65,z,"stone_stairs[facing="+FACING[i%4]+"]");
                case 3 -> {
                    // Raised basin keeps its sealed sides clear of adjacent emitter slots.
                    put(x+1,65,z,"stone");
                    for (var d:Direction.Plane.HORIZONTAL) {
                        var side=new BlockPos(x+1,66,z).relative(d);
                        put(side,state("glass"),PRESERVE);
                    }
                    put(x+1,66,z,i%2==0?"stone_slab[waterlogged=true]":"stone_stairs[waterlogged=true]");
                }
                case 4 -> put(x+1,65,z,"oak_leaves[persistent=true]");
            }
        }
        if (emitters.size()!=1024) throw new AssertionError();
    }

    void cold() {
        long start=System.nanoTime();
        pin(targets);
        long full=System.nanoTime();
        // Include naturally generated neighbors observed by the global stage hooks.
        var scope=LightWork.active;
        var drain=new TreeSet<>(LightingOracle.ORDER);
        drain.addAll(pins);
        synchronized(scope) { drain.addAll(scope.initialized.keySet()); drain.addAll(scope.lit.keySet()); }
        new LightBarrier(level,"cold").fence(drain);
        long end=System.nanoTime();
        for (var p:targets) if (!Boolean.FALSE.equals(scope.initialized.get(p)) || !Boolean.FALSE.equals(scope.lit.get(p))
                || !level.getChunkSource().getChunkNow(p.x(),p.z()).isLightCorrect())
            throw new IllegalStateException("Missing cold generation stage "+p);
        readings.put("fullReturnWallMs",(full-start)/1e6);
        readings.put("finalFenceMs",(end-full)/1e6);
        readings.put("chunkGenWallMs",(end-start)/1e6);
    }

    void toggle(boolean on) {
        if (scene.equals("l2-sky-flood")) fill(-32,128,-32,31,128,31,on?"stone":"air");
        else {
            var air=state("air");
            for(int i=0;i<32;i++) for(int j=0;j<32;j++)
                put(new BlockPos(-32+2*i,65,-32+2*j),on?emitters.get(i*32+j):air,PRESERVE);
        }
        fence(on?"on":"off");
        if (scene.equals("l2-sky-flood")) {
            int now=level.getBrightness(LightLayer.SKY,new BlockPos(0,127,0));
            if (on?now>=initialSky:now!=initialSky) throw new IllegalStateException("Roof receiver "+now);
        } else for(int x:new int[]{-2,0}) for(int z:new int[]{-2,0}) {
            int now=level.getBrightness(LightLayer.BLOCK,new BlockPos(x,65,z));
            if ((now>0)!=on) throw new IllegalStateException("Grid receiver "+x+","+z+" = "+now);
        }
    }

    void fence(String phase) { new LightBarrier(level,phase).fence(pins); }
}
