package no.julian.luxstride.bench;

import java.util.*;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;

/** Coarse worker and submission intervals, scoped to one engine between two closed barriers. */
public final class LightWork {
    public static final boolean AUDIT="parity".equals(System.getProperty("luxstride.bench.mode","parity"));
    public static volatile boolean captureAudit;
    static volatile LightWork active;
    final ThreadedLevelLightEngine engine;
    final Map<ChunkPos,Boolean> initialized=new HashMap<>(), lit=new HashMap<>();
    final long[] ns=new long[5], calls=new long[5];
    private long[] starts=new long[8192], stops=new long[8192];
    private int intervals;
    private long work;
    LightWork(ThreadedLevelLightEngine engine) { this.engine=engine; }

    public static LightWork current(Object engine) {
        var scope=active;
        return scope!=null && scope.engine==engine?scope:null;
    }

    public synchronized void interval(int kind,long start,long stop,int operations) {
        calls[kind]++; ns[kind]+=stop-start; work+=operations;
        if (intervals==starts.length) {
            starts=Arrays.copyOf(starts,intervals*2);
            stops=Arrays.copyOf(stops,intervals*2);
        }
        starts[intervals]=start; stops[intervals++]=stop;
    }
    public synchronized void stage(boolean init,ChunkPos key,boolean reused) {
        (init?initialized:lit).merge(key,reused,Boolean::logicalOr);
    }
    Map<String,Number> metrics() {
        Map<String,Number> result=new LinkedHashMap<>();
        String[] names={"runLightUpdatesWall","initializeLightWork","lightChunkWork","initializeLightSubmission","lightChunkSubmission"};
        for (int i=0;i<names.length;i++) {
            result.put(names[i]+"Ms",ns[i]/1e6);
            result.put(names[i]+"Calls",calls[i]);
        }
        result.put("lightUpdates",work);
        result.put("lightingWorkWallMs",(ns[0]+ns[1]+ns[2])/1e6);
        Arrays.sort(starts,0,intervals); Arrays.sort(stops,0,intervals);
        int s=0,e=0,depth=0; long start=0,union=0;
        while (e<intervals) {
            if (s<intervals && starts[s]<=stops[e]) {
                if (depth++==0) start=starts[s];
                s++;
            } else {
                if (--depth==0) union+=stops[e]-start;
                e++;
            }
        }
        result.put("lightingUnionWallMs",union/1e6);
        return result;
    }
}
