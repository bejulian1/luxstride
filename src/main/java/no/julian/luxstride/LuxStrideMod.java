package no.julian.luxstride;

import net.fabricmc.api.ModInitializer;
import no.julian.luxstride.diag.LuxStrideCommand;

public final class LuxStrideMod implements ModInitializer {
    @Override
    public void onInitialize() {
        LuxStrideCommand.register();
    }
}
