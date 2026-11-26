package no.julian.luxstride.bench;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import net.minecraft.server.level.*;
import net.minecraft.world.level.ChunkPos;
import no.julian.luxstride.bench.mixin.*;

public final class LightBarrier {
    public interface Generation { long bench$generation(); }
    private final ServerChunkCache cache;
    private final ThreadedLevelLightEngine engine;
    private final EngineAccess access;
    private final DispatcherAccess dispatcher;
    private final long deadline;
    private final String context;
    private String probe = "starting";

    LightBarrier(ServerLevel level, String phase) {
        cache=level.getChunkSource(); engine=cache.getLightEngine();
        access=(EngineAccess)engine;
        dispatcher=(DispatcherAccess)access.bench$taskDispatcher();
        deadline=System.nanoTime()+TimeUnit.MINUTES.toNanos(10);
        context=level.dimension().identifier()+" "+phase;
    }

    private <T> T await(CompletableFuture<T> f) {
        while (!f.isDone()) {
            checkDeadline();
            engine.tryScheduleUpdate();
            if (!cache.pollTask()) LockSupport.parkNanos(50_000);
        }
        return f.join();
    }

    private void checkDeadline() {
        if (System.nanoTime() >= deadline) throw new IllegalStateException(context+" barrier timed out: "+probe);
    }

    long generation() { return ((Generation)engine).bench$generation(); }

    long fence(Collection<ChunkPos> keys) {
        while (true) {
            checkDeadline();
            while (!GenerationWatch.closed(cache.chunkMap)) {
                checkDeadline(); cache.chunkMap.runGenerationTasks();
                engine.tryScheduleUpdate();
                if (!cache.pollTask()) LockSupport.parkNanos(50_000);
            }
            var markers = keys.stream().map(p -> engine.waitForPendingTasks(p.x(),p.z())).toList();
            long start=generation();
            probe="waiting for "+markers.size()+" markers";
            await(CompletableFuture.allOf(markers.toArray(CompletableFuture[]::new)));
            boolean drained=false;
            while (!drained) {
                checkDeadline();
                boolean idle=await(dispatcher.bench$dispatcher().<Boolean>scheduleWithResult(3, f ->
                        f.complete(dispatcher.bench$sleeping() && !dispatcher.bench$queue().hasWork())));
                probe="dispatcher idle="+idle;
                if (idle) {
                    drained=await(CompletableFuture.supplyAsync(() -> access.bench$tasks().isEmpty()
                            && !access.bench$scheduled().get() && !engine.hasLightWork(),access.bench$executor()::schedule));
                    probe += ", light executor idle="+drained;
                }
                if (!drained) { engine.tryScheduleUpdate(); cache.pollTask(); }
            }
            if (start==generation() && GenerationWatch.closed(cache.chunkMap)) return start;
        }
    }

    /** Freeze game time on the main thread. Callers finish all FULL requests and fixture writes first. */
    <T> T frozen(Collection<ChunkPos> keys,Supplier<T> capture) {
        while (true) {
            long before=fence(keys);
            T snapshot=capture.get();
            if (before==generation() && GenerationWatch.closed(cache.chunkMap)) return snapshot;
        }
    }

    void qualify(List<ChunkPos> keys) {
        // Hold a dispatcher poll while queuing a batch crossing the 1,000-task boundary.
        var entered=new CompletableFuture<Void>();
        var release=new CountDownLatch(1);
        var held=dispatcher.bench$dispatcher().<Void>scheduleWithResult(3,f -> {
            entered.complete(null);
            try {
                if (!release.await(30,TimeUnit.SECONDS)) throw new IllegalStateException("held dispatcher timeout");
                f.complete(null);
            } catch (Exception e) { f.completeExceptionally(e); }
        });
        await(entered);
        var first=keys.getFirst();
        var last=keys.getLast();
        var terminal=new CompletableFuture<Void>();
        try {
            for (int i=0;i<1100;i++) {
                var key=(i&1)==0?first:last;
                engine.checkBlock(new net.minecraft.core.BlockPos(key.x()*16+(i&15),70,key.z()*16+((i>>4)&15)));
            }
            engine.waitForPendingTasks(last.x(),last.z()).thenRun(() -> {
                engine.checkBlock(new net.minecraft.core.BlockPos(first.x()*16,71,first.z()*16));
                engine.waitForPendingTasks(first.x(),first.z()).whenComplete((v,e) -> {
                    if (e==null) terminal.complete(null); else terminal.completeExceptionally(e);
                });
            });
        } finally { release.countDown(); }
        await(held);
        fence(keys);
        if (!terminal.isDone()) throw new IllegalStateException("Barrier missed a follow-up callback");
        terminal.join();
    }
}
