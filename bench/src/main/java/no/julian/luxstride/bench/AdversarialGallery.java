package no.julian.luxstride.bench;

import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LightEngine;

/** Version 1 case IDs are the canonical registry state strings, assigned in lexical order. */
final class AdversarialGallery {
    static final List<String> ACTIONS=List.of("insert","remove","reverse","extinguish");
    static final String[] PARTNERS={"air","stone","stone_slab[type=bottom]","stone_slab[type=top]"};
    final LightBenchFixture f;
    final boolean overworld;
    final List<BlockState> cases;
    final List<String> phases=new ArrayList<>();
    final List<Map<String,Object>> manifest=new ArrayList<>();
    private final Set<ChunkPos> footprint=new TreeSet<>(LightingOracle.ORDER);
    private final BlockPos station;

    AdversarialGallery(LightBenchFixture fixture) {
        f=fixture; overworld=f.level.dimension()==Level.OVERWORLD;
        station=overworld?new BlockPos(-16,80,-16):new BlockPos(4096,96,4096);
        var ordered=new TreeMap<String,BlockState>();
        if (overworld) {
            for (String name:("stone_slab stone_stairs piston sticky_piston snow scaffolding dirt_path dirt farmland "
                    +"lectern daylight_detector oak_door oak_trapdoor water ice oak_leaves tinted_glass glass cobweb "
                    +"air stone lava glowstone lantern redstone_lamp sea_lantern candle amethyst_cluster light").split(" ")) {
                var block=BuiltInRegistries.BLOCK.getValue(Identifier.parse(name));
                for (var state:block.getStateDefinition().getPossibleStates()) {
                    String id=LightingOracle.stateName(state);
                    if (id.contains("powered=true") || id.contains("half=upper") || id.contains("persistent=false")
                            || id.contains("type=double,waterlogged=true") || id.contains("lit=true,waterlogged=true")) continue;
                    if ((name.equals("daylight_detector") && !id.matches(".*power=(0|15)[]].*"))
                            || (name.equals("farmland") && !id.matches(".*moisture=(0|7)[]].*"))) continue;
                    ordered.put(id,state);
                }
            }
            for(var block:BuiltInRegistries.BLOCK)
                if (BuiltInRegistries.BLOCK.getKey(block).getPath().endsWith("_stained_glass"))
                    ordered.put(LightingOracle.stateName(block.defaultBlockState()),block.defaultBlockState());
        }
        cases=List.copyOf(ordered.values());
        for (int n=0;n<cases.size();n++) {
            BlockPos p=center(n);
            area(p.getX()-4,p.getZ()-4,p.getX()+4,p.getZ()+4);
            var state=cases.get(n);
            manifest.add(Map.of("id",LightingOracle.stateName(state),"x",p.getX(),"z",p.getZ(),"y",p.getY(),
                    "dampening",state.getLightDampening(),"skyDown",state.propagatesSkylightDown(),
                    "canOcclude",state.canOcclude(),"emission",state.getLightEmission()));
        }
        area(station.getX()-9,station.getZ()-9,station.getX()+9,station.getZ()+9);
        if (overworld) {
            area(-32,-32,20,20);
            area(-63,16,-40,36);
            for(int pair=0;pair<8;pair++) for(String action:ACTIONS) phases.add("faces-"+pair+"-"+action);
            for(int n=1;n<=8;n++) phases.add("snow-grow-"+n);
            for(int n=7;n>=0;n--) phases.add("snow-remove-"+n);
            phases.addAll(List.of("power-on","power-settled","power-off","power-retracted","lamp-off-settled"));
        } else {
            area(-4100,-4100,-4092,-4092);
        }
        phases.addAll(List.of("add","lower","compete","remove-one","remove-last","readd",
                "shaft-cap","shaft-filter","shaft-open","side-entry","section-empty","section-recreate","packet"));
    }

    private void area(int x,int z,int xx,int zz) {
        for(int cx=x>>4;cx<=xx>>4;cx++) for(int cz=z>>4;cz<=zz>>4;cz++) footprint.add(new ChunkPos(cx,cz));
    }
    Collection<ChunkPos> footprint() { return footprint; }
    private BlockPos center(int n) { return new BlockPos(64+12*(n%16),80,64+12*(n/16)); }

    void build() {
        for(int n=0;n<cases.size();n++) {
            var p=center(n);
            // Each of six independent sealed ducts occupies a distinct height. A solid shell
            // eliminates bypass around the touching faces and allows both source directions.
            for (var d:Direction.values()) {
                var c=p.above(d.ordinal()*12);
                shellDuct(c,d);
                var state=cases.get(n);
                for (String id:PARTNERS) {
                    var partner=f.state(id);
                    LightEngine.getLightDampeningInto(state,partner,d,partner.getLightDampening());
                    LightEngine.getLightDampeningInto(partner,state,d,state.getLightDampening());
                }
            }
        }
        room(station);
        if (!overworld) room(new BlockPos(-4096,96,-4096));
        if (overworld) {
            for(int y:new int[]{-64,-63,318,319}) {
                f.put(-20,y,-21,y%2==0?"stone":"light[level=14]");
            }
            for(int seam:new int[]{-16,0,16}) for(int y:new int[]{-1,0,15,16,80}) {
                f.put(seam-1,y,seam-1,"glowstone"); f.put(seam,y,seam-1,"stone_slab[type=top]");
                f.put(seam-1,y,seam,"stone_stairs[facing=east]");
            }
            for(int y=56;y<=256;y++) {
                for(var d:Direction.Plane.HORIZONTAL) f.put(-24+d.getStepX(),y,-24+d.getStepZ(),"stone");
                f.put(-24,y,-24,"air");
            }
            f.fill(-62,80,18,-42,83,34,"stone");
            f.fill(-62,74,18,-42,79,34,"stone");
            f.fill(-60,75,20,-44,79,32,"air");
            f.put(-49,79,26,"tinted_glass");
            f.put(-3,79,-8,"stone"); f.put(-3,80,-8,"snow");
            f.put(4,79,4,"stone"); f.put(4,80,4,"piston[facing=east]");
            f.put(4,79,6,"stone"); f.put(4,80,6,"oak_door[half=lower]"); f.put(4,81,6,"oak_door[half=upper]");
            f.put(6,80,5,"redstone_lamp");
        } else if (f.level.dimension()==Level.END) {
            f.fill(4096,97,4096,4096,255,4096,"air");
        }
    }

    private void shellDuct(BlockPos p,Direction d) {
        int hx=d.getAxis()==Direction.Axis.X?4:1, hy=d.getAxis()==Direction.Axis.Y?4:1, hz=d.getAxis()==Direction.Axis.Z?4:1;
        f.fill(p.getX()-hx,p.getY()-hy,p.getZ()-hz,p.getX()+hx,p.getY()+hy,p.getZ()+hz,"stone");
        for(int a=-3;a<=3;a++) f.put(p.relative(d,a),f.state("air"),LightBenchFixture.PRESERVE);
    }
    private void room(BlockPos c) {
        int x=c.getX(),y=c.getY(),z=c.getZ();
        f.fill(x-4,y-3,z-4,x+4,y+3,z+4,"stone");
        f.fill(x-3,y-2,z-3,x+3,y+2,z+3,"air");
        f.put(x,y,z,"stone_slab[type=bottom]");
    }
    private void facePhase(int pair,String action) {
        for(int n=0;n<cases.size();n++) for(var d:Direction.values()) {
            var c=center(n).above(d.ordinal()*12);
            var specimen=cases.get(n); var partner=f.state(PARTNERS[pair%4]); var air=f.state("air");
            boolean insert=action.equals("insert") || action.equals("reverse");
            var left=pair<4?specimen:partner; var right=pair<4?partner:specimen;
            f.put(c,insert?left:air,LightBenchFixture.PRESERVE);
            f.put(c.relative(d),insert?right:air,LightBenchFixture.PRESERVE);
            boolean reverse=action.equals("reverse");
            f.put(c.relative(d,-2),!reverse && !action.equals("extinguish")?f.state("glowstone"):air,LightBenchFixture.PRESERVE);
            f.put(c.relative(d,3),reverse?f.state("glowstone"):air,LightBenchFixture.PRESERVE);
        }
    }

    void action(String phase) {
        if (phase.startsWith("faces-")) {
            var parts=phase.split("-"); facePhase(Integer.parseInt(parts[1]),parts[2]); return;
        }
        if (phase.startsWith("snow-")) {
            int n=Integer.parseInt(phase.substring(phase.lastIndexOf('-')+1));
            f.put(-3,80,-8,n==0?"air":"snow[layers="+n+"]"); return;
        }
        if (phase.equals("power-on") || phase.equals("power-off")) {
            var power=f.state(phase.equals("power-on")?"redstone_block":"air");
            for(var p:List.of(new BlockPos(4,80,5),new BlockPos(5,80,5)))
                f.put(p,power,Block.UPDATE_ALL);
            return;
        }
        int x=station.getX(),y=station.getY(),z=station.getZ();
        int sx=overworld?-24:x,sz=overworld?-24:z,top=overworld?256:y+3;
        switch(phase) {
            case "add","readd" -> f.put(x-1,y,z,"light[level=15]");
            case "lower" -> f.put(x-1,y,z,"light[level=4]");
            case "compete" -> { f.put(x-1,y,z,"light[level=12]"); f.put(x+1,y,z,"light[level=12]"); }
            case "remove-one" -> f.put(x-1,y,z,"air");
            case "remove-last" -> f.put(x+1,y,z,"air");
            case "shaft-cap" -> f.put(sx,top,sz,"stone");
            case "shaft-filter" -> { f.put(sx,top,sz,"air"); f.put(sx,overworld?156:y+1,sz,"tinted_glass"); }
            case "shaft-open" -> f.put(sx,overworld?156:y+1,sz,"air");
            case "side-entry" -> {
                f.put(sx+1,overworld?57:y,sz,"air");
                if (overworld) f.fill(-62,76,25,-60,77,25,"air");
            }
            case "section-empty" -> f.put(x+6,overworld?240:208,z,"air");
            case "section-recreate" -> f.put(x+6,overworld?240:208,z,"stone");
            case "packet" -> PacketOracle.verify(f.level,station);
            default -> { /* A normal world tick advances the powered transition. */ }
        }
        if (phase.equals("add")) f.put(x+6,overworld?240:208,z,"light[level=15]");
        if (phase.equals("remove-last")) f.put(x+6,overworld?240:208,z,"stone");
        if (!overworld && List.of("add","lower","remove-last","readd").contains(phase))
            f.put(-4097,96,-4096,phase.equals("remove-last")?"air":phase.equals("lower")?"light[level=4]":"glowstone");
    }
}
