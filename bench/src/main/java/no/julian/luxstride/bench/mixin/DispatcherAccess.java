package no.julian.luxstride.bench.mixin;

import net.minecraft.server.level.*;
import net.minecraft.util.thread.PriorityConsecutiveExecutor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkTaskDispatcher.class)
public interface DispatcherAccess {
    @Accessor("dispatcher") PriorityConsecutiveExecutor bench$dispatcher();
    @Accessor("queue") ChunkTaskPriorityQueue bench$queue();
    @Accessor("sleeping") boolean bench$sleeping();
}
