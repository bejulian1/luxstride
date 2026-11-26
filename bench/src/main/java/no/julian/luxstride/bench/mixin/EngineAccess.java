package no.julian.luxstride.bench.mixin;

import it.unimi.dsi.fastutil.objects.ObjectList;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.server.level.*;
import net.minecraft.util.thread.ConsecutiveExecutor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ThreadedLevelLightEngine.class)
public interface EngineAccess {
    @Accessor("taskDispatcher") ChunkTaskDispatcher bench$taskDispatcher();
    @Accessor("consecutiveExecutor") ConsecutiveExecutor bench$executor();
    @Accessor("lightTasks") ObjectList<?> bench$tasks();
    @Accessor("scheduled") AtomicBoolean bench$scheduled();
}
