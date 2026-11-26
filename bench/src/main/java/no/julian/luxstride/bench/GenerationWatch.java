package no.julian.luxstride.bench;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.level.GeneratingChunkMap;

public final class GenerationWatch {
    private static final ConcurrentHashMap<GeneratingChunkMap,AtomicInteger> counts = new ConcurrentHashMap<>();
    public static void change(GeneratingChunkMap map,int delta) {
        if (counts.computeIfAbsent(map,k->new AtomicInteger()).addAndGet(delta)<0)
            throw new IllegalStateException("Unbalanced generation tasks");
    }
    static boolean closed(GeneratingChunkMap map) {
        var count=counts.get(map);
        return count==null || count.get()==0;
    }
}
