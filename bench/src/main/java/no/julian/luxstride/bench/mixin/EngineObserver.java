package no.julian.luxstride.bench.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import no.julian.luxstride.bench.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ThreadedLevelLightEngine.class)
abstract class EngineObserver implements LightBarrier.Generation {
    @Unique private volatile AtomicLong bench$submitted = new AtomicLong();
    @Unique private long bench$runStart;
    @Unique private static final ThreadLocal<LightWork> bench$worker=new ThreadLocal<>();

    @Unique private AtomicLong bench$counter() {
        var c = bench$submitted;
        if (c == null) {
            synchronized (this) {
                c = bench$submitted;
                if (c == null) { c = new AtomicLong(); bench$submitted = c; }
            }
        }
        return c;
    }

    @Override public long bench$generation() { return bench$counter().get(); }

    @Inject(method="addTask(IILjava/util/function/IntSupplier;Lnet/minecraft/server/level/ThreadedLevelLightEngine$TaskType;Ljava/lang/Runnable;)V", at=@At("HEAD"))
    private void bench$submit(CallbackInfo ci) { if (LightWork.AUDIT || LightWork.captureAudit) bench$counter().incrementAndGet(); }

    @Inject(method="runUpdate()V",at=@At("HEAD"))
    private void bench$enter(CallbackInfo ci) { bench$worker.set(LightWork.current(this)); }

    @Inject(method="runUpdate()V",at=@At("RETURN"))
    private void bench$leave(CallbackInfo ci) { bench$worker.remove(); }

    @Inject(method="runUpdate()V",at=@At(value="INVOKE",target="Lnet/minecraft/world/level/lighting/LevelLightEngine;runLightUpdates()I"))
    private void bench$start(CallbackInfo ci) { if (bench$worker.get()!=null) bench$runStart=System.nanoTime(); }

    @ModifyExpressionValue(method="runUpdate()V",at=@At(value="INVOKE",target="Lnet/minecraft/world/level/lighting/LevelLightEngine;runLightUpdates()I"))
    private int bench$stop(int work) {
        var scope=bench$worker.get();
        if (scope!=null) scope.interval(0,bench$runStart,System.nanoTime(),work);
        return work;
    }

    @WrapMethod(method="lambda$initializeLight$0(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;)V")
    private void bench$initPre(ChunkAccess chunk,ChunkPos pos,Operation<Void> original) {
        var scope=LightWork.current(this);
        long start=scope==null?0:System.nanoTime();
        original.call(chunk,pos);
        if (scope!=null) scope.interval(1,start,System.nanoTime(),0);
    }

    @WrapMethod(method="lambda$initializeLight$2(Lnet/minecraft/world/level/ChunkPos;ZLnet/minecraft/world/level/chunk/ChunkAccess;)Lnet/minecraft/world/level/chunk/ChunkAccess;")
    private ChunkAccess bench$initPost(ChunkPos pos,boolean reused,ChunkAccess chunk,Operation<ChunkAccess> original) {
        var scope=LightWork.current(this);
        long start=scope==null?0:System.nanoTime();
        var result=original.call(pos,reused,chunk);
        if (scope!=null) scope.interval(1,start,System.nanoTime(),0);
        return result;
    }

    @WrapMethod(method="lambda$lightChunk$0(ZLnet/minecraft/world/level/ChunkPos;)V")
    private void bench$lightPre(boolean reused,ChunkPos pos,Operation<Void> original) {
        var scope=LightWork.current(this);
        long start=scope==null?0:System.nanoTime();
        original.call(reused,pos);
        if (scope!=null) scope.interval(2,start,System.nanoTime(),0);
    }

    @WrapMethod(method="lambda$lightChunk$2(Lnet/minecraft/world/level/chunk/ChunkAccess;)Lnet/minecraft/world/level/chunk/ChunkAccess;")
    private static ChunkAccess bench$lightPost(ChunkAccess chunk,Operation<ChunkAccess> original) {
        var scope=bench$worker.get();
        long start=scope==null?0:System.nanoTime();
        var result=original.call(chunk);
        if (scope!=null) scope.interval(2,start,System.nanoTime(),0);
        return result;
    }

    @WrapMethod(method="initializeLight")
    private CompletableFuture<ChunkAccess> bench$init(ChunkAccess chunk,boolean reused,Operation<CompletableFuture<ChunkAccess>> original) {
        var scope=LightWork.current(this);
        if (scope==null) return original.call(chunk,reused);
        scope.stage(true,chunk.getPos(),reused);
        long start=System.nanoTime();
        var result=original.call(chunk,reused);
        scope.interval(3,start,System.nanoTime(),0);
        return result;
    }

    @WrapMethod(method="lightChunk")
    private CompletableFuture<ChunkAccess> bench$light(ChunkAccess chunk,boolean reused,Operation<CompletableFuture<ChunkAccess>> original) {
        var scope=LightWork.current(this);
        if (scope==null) return original.call(chunk,reused);
        scope.stage(false,chunk.getPos(),reused);
        long start=System.nanoTime();
        var result=original.call(chunk,reused);
        scope.interval(4,start,System.nanoTime(),0);
        return result;
    }
}
