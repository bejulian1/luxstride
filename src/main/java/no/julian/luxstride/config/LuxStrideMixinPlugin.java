package no.julian.luxstride.config;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

public final class LuxStrideMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("LuxStride");

    private String prefix;
    private LuxStrideConfig config;

    @Override
    public void onLoad(String mixinPackage) {
        prefix = mixinPackage + ".";
        config = LuxStrideConfig.get();
        FabricLoader loader = FabricLoader.getInstance();
        config.setLithiumLoaded(loader.isModLoaded("lithium"));

        boolean scalableLux = loader.isModLoaded("scalablelux");
        boolean starlight = loader.isModLoaded("starlight");
        if (scalableLux || starlight) {
            String reason;
            String mods;
            if (scalableLux && starlight) {
                reason = "luxstride.command.reason.scalablelux_starlight";
                mods = "scalablelux, starlight";
            } else if (scalableLux) {
                reason = "luxstride.command.reason.scalablelux";
                mods = "scalablelux";
            } else {
                reason = "luxstride.command.reason.starlight";
                mods = "starlight";
            }
            for (String moduleId : LuxStrideConfig.moduleIds()) {
                config.recordDisabledReason(moduleId, reason);
            }
            LOGGER.info("Disabling LuxStride mixins because these lighting mods are loaded: {}", mods);
        }
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (prefix == null || !mixinClassName.startsWith(prefix)) {
            return false;
        }
        return switch (mixinClassName.substring(prefix.length())) {
            case "ChunkSkyLightSourcesMixin", "SkyLightEngineMixin" -> config.isModuleEnabled("sky_columns");
            case "SkyStorageInvoker" -> config.isModuleEnabled("queues") && config.isModuleEnabled("sky_columns");
            case "DataLayerAccessor" -> config.isModuleEnabled("queues") && config.isModuleEnabled("nibble_access");
            case "PropagationStorageAccessor", "LayerLightSectionStorageMixin", "SkyPropagationInvoker", "LightEngineQueueMixin" ->
                config.isModuleEnabled("queues");
            case "BlockLightEngineMixin" -> config.isModuleEnabled("block_sources");
            default -> false;
        };
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
