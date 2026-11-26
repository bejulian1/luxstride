package no.julian.luxstride.bench;

import com.sun.management.ThreadMXBean;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.FlatLevelSource;

/** One controller per dedicated-server process. All fixture writes and captures run on the server thread. */
public final class LightBenchServer {
    private static final String PREFIX = "luxstride.bench.";
    private static LightBenchServer run;

    private record Step(String phase, boolean scored, boolean checkpoint) {}
    private record Sample(String dimension, String phase, long gameTime, long ns, long fixtureNs,
                          long allocatedBytes, Instant begin, Instant end) {}
    private record Checkpoint(String dimension, String phase, String index, Map<String,String> hashes) {}

    private final String scene = System.getProperty(PREFIX+"scene");
    private final String profile = System.getProperty(PREFIX+"profile");
    private final int cycles = Integer.getInteger(PREFIX+"cycles",16);
    private final int warmup = Integer.getInteger(PREFIX+"warmup",4);
    private final Path out = Path.of(System.getProperty(PREFIX+"out"));
    private final ThreadMXBean allocations = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private final Recording recording = new Recording();
    private final List<Checkpoint> checkpoints = new ArrayList<>();
    private final List<Sample> samples = new ArrayList<>();
    private final Map<String,Object> dimensions = new LinkedHashMap<>();
    private final Map<String,Number> measurements = new LinkedHashMap<>();
    private final List<ResourceKey<Level>> levels;
    private final List<Step> schedule = new ArrayList<>();
    private LightBenchFixture fixture;
    private LightWork work;
    private ReloadProbe reload;
    private int dimensionIndex, stepIndex;
    private long gameTime, startBytes, fixtureNs;
    private Instant begin;
    private boolean done;

    private LightBenchServer(MinecraftServer server) throws IOException {
        if (cycles < 1 || warmup < 0) throw new IllegalArgumentException("Invalid cycle count");
        Files.createDirectories(out);
        levels = scene.equals("l4-adversarial-parity")
                ? List.of(Level.OVERWORLD,Level.NETHER,Level.END) : List.of(Level.OVERWORLD);
        var rules = server.getGameRules();
        for (var rule : List.of(GameRules.SPAWN_MOBS,GameRules.SPAWN_MONSTERS,GameRules.SPAWNER_BLOCKS_WORK,
                                GameRules.ADVANCE_TIME,GameRules.ADVANCE_WEATHER)) {
            rules.set(rule,false,server);
            if (rules.get(rule)) throw new IllegalStateException("Failed to disable "+rule);
        }
        rules.set(GameRules.RANDOM_TICK_SPEED,0,server);
        if (rules.get(GameRules.RANDOM_TICK_SPEED)!=0) throw new IllegalStateException("Random tick speed");
        server.setWeatherParameters(1_000_000,0,false,false);
        if (allocations==null || !allocations.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("Server thread allocation counter unavailable");
        allocations.setThreadAllocatedMemoryEnabled(true);
        if (allocations.getCurrentThreadAllocatedBytes()<0) throw new IllegalStateException("Allocation counter disabled");
        recording.enable("jdk.GCPhasePause").withThreshold(Duration.ZERO);
        recording.start();
    }

    public static void before(MinecraftServer server) {
        try {
            if (run==null) run=new LightBenchServer(server);
            if (!run.done) run.startTick(server);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static void after(MinecraftServer server,long start,long end) {
        if (run.done) return;
        try { run.finishTick(server,start,end); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private void prepare(MinecraftServer server) throws IOException {
        var level=Objects.requireNonNull(server.getLevel(levels.get(dimensionIndex)));
        fixture=new LightBenchFixture(level,scene);
        if (level.dimension()==Level.OVERWORLD && !scene.equals("l1-chunkgen")
                && !(level.getChunkSource().getGenerator() instanceof FlatLevelSource))
            throw new IllegalStateException("Expected a flat Overworld");
        fixture.prepare();
        work=new LightWork(level.getChunkSource().getLightEngine());
        stepIndex=0;
        schedule.clear();
        reload=null;
        boolean cold=scene.equals("l1-chunkgen");
        schedule.add(new Step("initial",false,!cold));
        if (cold) schedule.add(new Step("cold",true,true));
        else if (fixture.gallery!=null) {
            for (String phase : fixture.gallery.phases) {
                // Allow the normal delayed lamp-off tick to run before the settled checkpoint.
                if (phase.equals("lamp-off-settled"))
                    for (int i=0;i<3;i++) schedule.add(new Step("settling",false,false));
                schedule.add(new Step(phase,true,true));
            }
            if (level.dimension()==Level.OVERWORLD) {
                reload=new ReloadProbe(fixture);
                schedule.add(new Step("reload-before",true,true));
                schedule.add(new Step("reload-release",false,false));
                // Let ordinary ticket expiry and the chunk map's asynchronous unload callbacks complete.
                for (int i=0;i<320;i++) schedule.add(new Step("settling",false,false));
                for (String phase : List.of("reload-after","reload-remove","reload-readd"))
                    schedule.add(new Step(phase,true,true));
            }
        } else {
            for (int i=1-warmup;i<=cycles;i++) {
                schedule.add(new Step("on-"+i,i>0,i>0));
                schedule.add(new Step("off-"+i,i>0,i>0));
            }
        }
        var description=new LinkedHashMap<String,Object>();
        description.put("generator",level.getChunkSource().getGenerator().getClass().getName());
        description.put("seed",level.getSeed());
        description.put("hasSkyLight",level.dimensionType().hasSkyLight());
        description.put("targets",fixture.targets);
        description.put("pins",List.copyOf(fixture.pins));
        if (reload!=null) description.put("reloadTargets",reload.targets);
        description.put("phases",schedule.stream().filter(Step::checkpoint).map(Step::phase).toList());
        if (fixture.gallery!=null) description.put("cases",fixture.gallery.manifest);
        dimensions.put(dimension(),description);
        write("fixtures.json",dimensions);
    }

    private String dimension() { return fixture.level.dimension().identifier().toString(); }

    private void startTick(MinecraftServer server) throws IOException {
        if (fixture==null) prepare(server);
        Step step=schedule.get(stepIndex);
        gameTime=server.overworld().getGameTime();
        if (step.scored()) {
            begin=Instant.now();
            startBytes=allocations.getCurrentThreadAllocatedBytes();
            LightWork.active=work;
        }
        long start=System.nanoTime();
        try {
            if (stepIndex==0 || step.phase().equals("settling")) return;
            if (step.phase().startsWith("reload-")) reload.action(step.phase());
            else if (fixture.gallery!=null) {
                if (step.phase().equals("packet")) fixture.fence("before-packet");
                fixture.gallery.action(step.phase());
                fixture.fence(step.phase());
            } else if (scene.equals("l1-chunkgen")) fixture.cold();
            else fixture.toggle(step.phase().startsWith("on-"));
        } finally {
            fixtureNs=System.nanoTime()-start;
            LightWork.active=null;
        }
    }

    private void finishTick(MinecraftServer server,long start,long end) throws IOException {
        Instant stop=Instant.now();
        long bytes=allocations.getCurrentThreadAllocatedBytes();
        Step step=schedule.get(stepIndex);
        if (server.overworld().getGameTime()!=gameTime+1)
            throw new IllegalStateException("Overworld did not advance one tick at "+step.phase());
        if (step.scored() && bytes<startBytes) throw new IllegalStateException("Allocation counter regressed");
        if (step.scored()) samples.add(new Sample(dimension(),step.phase(),gameTime+1,end-start,fixtureNs,
                bytes-startBytes,begin,stop));
        boolean last=stepIndex+1==schedule.size();
        if (step.checkpoint() && (LightWork.AUDIT || last)) {
            LightWork.captureAudit=true;
            try { capture(step.phase()); } finally { LightWork.captureAudit=false; }
        }
        stepIndex++;
        if (!last) return;
        var counters=work.metrics();
        if (counters.get("runLightUpdatesWallCalls").longValue()==0)
            throw new IllegalStateException("No scored light worker callbacks in "+dimension());
        if (scene.equals("l1-chunkgen")) {
            var dependencyKeys=new TreeSet<>(LightingOracle.ORDER);
            dependencyKeys.addAll(work.initialized.keySet());
            dependencyKeys.addAll(work.lit.keySet());
            dependencyKeys.removeAll(fixture.targets);
            write("generation-dependencies.json",dependencyKeys);
        }
        // L4 is parity-only. Keep each engine's counters with its dimension.
        write("work-"+fixture.level.dimension().identifier().getPath()+".json",counters);
        if (levels.size()==1) measurements.putAll(counters);
        measurements.putAll(fixture.readings);
        if (++dimensionIndex<levels.size()) {
            for (var p : fixture.pins) fixture.level.setChunkForced(p.x(),p.z(),false);
            fixture=null;
            return;
        }
        done=true;
        finish(server);
        server.halt(false);
    }

    private void capture(String phase) throws IOException {
        var targets=phase.startsWith("reload-") ? reload.targets : fixture.targets;
        var snapshot=new LightBarrier(fixture.level,phase).frozen(fixture.pins,() -> {
            try { return LightingOracle.capture(fixture.level,phase,targets,out); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
        String name="snapshot-"+fixture.level.dimension().identifier().getPath()+"-"+phase+".json";
        write(name,snapshot);
        checkpoints.add(new Checkpoint(dimension(),phase,name,snapshot.hashes()));
    }

    private void write(String name,Object value) throws IOException {
        try (var writer=Files.newBufferedWriter(out.resolve(name))) { LightingOracle.JSON.toJson(value,writer); }
    }

    private void finish(MinecraftServer server) throws IOException {
        Path jfr=out.resolve("gc.jfr");
        try (recording) { recording.stop(); recording.dump(jfr); }
        long pauses=0, pauseNs=0;
        try (var events=new RecordingFile(jfr)) {
            while (events.hasMoreEvents()) {
                var event=events.readEvent();
                if (!event.getEventType().getName().equals("jdk.GCPhasePause")) continue;
                boolean overlaps=false;
                for (var sample : samples) {
                    Instant a=event.getStartTime().isAfter(sample.begin())?event.getStartTime():sample.begin();
                    Instant b=event.getEndTime().isBefore(sample.end())?event.getEndTime():sample.end();
                    if (a.isBefore(b)) { overlaps=true; pauseNs+=Duration.between(a,b).toNanos(); }
                }
                if (overlaps) pauses++;
            }
        }
        try (var ticks=Files.newBufferedWriter(out.resolve("ticks.csv"))) {
            ticks.write("dimension,phase,gameTime,tickNs,fixtureNs,allocatedBytes,startUtc,endUtc\n");
            for (var s : samples) ticks.write(s.dimension()+","+s.phase()+","+s.gameTime()+","+s.ns()+","+
                    s.fixtureNs()+","+s.allocatedBytes()+","+s.begin()+","+s.end()+"\n");
        }
        long[] times=samples.stream().mapToLong(Sample::ns).sorted().toArray();
        long totalNs=Arrays.stream(times).sum(), bytes=samples.stream().mapToLong(Sample::allocatedBytes).sum();
        measurements.put("sampleCount",times.length);
        measurements.put("meanMspt",totalNs/1e6/times.length);
        for (int p : List.of(50,95,99)) measurements.put("p"+p+"Mspt",times[(int)Math.ceil(times.length*p/100.0)-1]/1e6);
        measurements.put("tickWallMs",totalNs/1e6);
        measurements.put("fixtureWallMs",samples.stream().mapToLong(Sample::fixtureNs).sum()/1e6);
        measurements.put("serverAllocatedBytes",bytes);
        measurements.put("serverAllocMiBPerSec",bytes/1048576.0/(totalNs/1e9));
        measurements.put("gcPauseCount",pauses);
        measurements.put("gcPauseMs",pauseNs/1e6);
        var mods=new TreeMap<String,String>();
        for (var mod : FabricLoader.getInstance().getAllMods())
            mods.put(mod.getMetadata().getId(),mod.getMetadata().getVersion().getFriendlyString());
        var result=new LinkedHashMap<String,Object>();
        result.put("schema",1); result.put("scene",scene); result.put("profile",profile);
        result.put("mode",LightWork.AUDIT?"parity":"performance"); result.put("seed",server.overworld().getSeed());
        result.put("cycles",cycles); result.put("warmup",warmup); result.put("mods",mods);
        result.put("dataPacks",server.getPackRepository().getSelectedIds());
        result.put("java",System.getProperty("java.runtime.version"));
        result.put("jvmFlags",ManagementFactory.getRuntimeMXBean().getInputArguments());
        result.put("processors",Runtime.getRuntime().availableProcessors());
        result.put("gcCollectors",ManagementFactory.getGarbageCollectorMXBeans().stream().map(b->b.getName()).toList());
        result.put("checkpoints",checkpoints); result.put("measurements",measurements);
        write("result.json",result);
    }
}
