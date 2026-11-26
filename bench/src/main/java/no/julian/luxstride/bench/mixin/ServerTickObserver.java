package no.julian.luxstride.bench.mixin;

import java.util.function.BooleanSupplier;
import com.llamalad7.mixinextras.injector.wrapoperation.*;
import net.minecraft.server.MinecraftServer;
import no.julian.luxstride.bench.LightBenchServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MinecraftServer.class)
abstract class ServerTickObserver {
    @WrapOperation(method="processPacketsAndTick(Z)V", at=@At(value="INVOKE",
            target="Lnet/minecraft/server/MinecraftServer;tickServer(Ljava/util/function/BooleanSupplier;)V"))
    private void bench$tick(MinecraftServer server, BooleanSupplier supplier, Operation<Void> original) {
        long start=System.nanoTime();
        LightBenchServer.before(server);
        original.call(server,supplier);
        LightBenchServer.after(server,start,System.nanoTime());
    }
}
