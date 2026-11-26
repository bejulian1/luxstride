package no.julian.luxstride;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import no.julian.luxstride.config.LuxStrideConfig;
import no.julian.luxstride.config.LuxStrideMixinPlugin;
import no.julian.luxstride.diag.LuxStrideStats;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class CoreTests {
    private static final List<String> MODULES = List.of(
            "section_lookup", "state_opacity", "sky_columns", "nibble_access", "queues", "block_sources");
    private static final Map<String, List<String>> MIXINS_BY_MODULE = Map.of(
            "sky_columns", List.of("ChunkSkyLightSourcesMixin", "SkyLightEngineMixin", "SkyStorageInvoker"),
            "nibble_access", List.of("DataLayerAccessor"),
            "queues", List.of("LightEngineQueueMixin", "PropagationStorageAccessor", "SkyPropagationInvoker"),
            "block_sources", List.of("BlockLightEngineMixin"));
    private static final String MIXIN_PACKAGE = "no.julian.luxstride.mixin";

    private CoreTests() {
    }

    public static void main(String[] args) throws Exception {
        Path temporary = Files.createTempDirectory("luxstride-core-");
        try {
            configRoundTrip(temporary);
            malformedConfig(temporary);
            mixinSelection(temporary);
            counters();
            commands();
        } finally {
            LuxStrideConfig.setActive(null);
            List<Path> paths;
            try (var tree = Files.walk(temporary)) {
                paths = tree.sorted(Comparator.reverseOrder()).toList();
            }
            for (Path path : paths) {
                Files.delete(path);
            }
        }
        System.out.println("LuxStride core tests passed.");
    }

    private static void configRoundTrip(Path temporary) throws IOException {
        Path path = temporary.resolve("config/luxstride.json");
        LuxStrideConfig config = LuxStrideConfig.loadFrom(path);
        equal(MODULES, LuxStrideConfig.moduleIds(), "module IDs");
        check(config.enabled, "master defaults on");
        for (String module : MODULES) {
            check(config.isModuleEnabled(module), module + " defaults on");
        }
        equal(Map.of(), config.disabledReasons(), "empty runtime disable reasons");
        check(!config.isModuleEnabled("unknown"), "unknown module");

        JsonObject created = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        for (String module : MODULES) {
            check(created.get(module).getAsBoolean(), module + " default persisted");
        }
        check(created.get("enabled").getAsBoolean(), "master default persisted");

        String original = """
                {"queues":false,"future":{"entries":[true,null,4],"empty":null},"extra":null}
                """;
        Files.writeString(path, original);
        config = LuxStrideConfig.loadFrom(path);
        check(!config.queues && config.blockSources, "read configured and omitted options");
        config.queues = true;
        config.skyColumns = false;
        config.setLithiumLoaded(true);
        config.recordDisabledReason("section_lookup", "test guard");
        config.save();

        JsonObject before = JsonParser.parseString(original).getAsJsonObject();
        JsonObject after = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        equal(before.get("future"), after.get("future"), "preserved nested settings");
        equal(before.get("extra"), after.get("extra"), "preserved unknown null");
        equal(MODULES.size() + 3, after.size(), "only known and original keys persisted");
        config = LuxStrideConfig.loadFrom(path);
        check(config.isModuleEnabled("queues") && !config.isModuleEnabled("sky_columns"), "saved option changes");
        check(!config.isLithiumLoaded() && config.disabledReasons().isEmpty(), "compatibility decisions are runtime state");
        check(config.isModuleEnabled("section_lookup"), "compatibility guard is not persisted as an option");
        try (var contents = Files.list(path.getParent())) {
            equal(List.of(path), contents.toList(), "temporary save files cleaned up");
        }
    }

    private static void malformedConfig(Path temporary) throws IOException {
        Path path = temporary.resolve("malformed.json");
        for (String original : List.of(
                "", "[true]", "{\"enabled\": \"true\"}", "{\"nibble_access\": null}", "{\"queues\":false,}",
                "{\"queues\":false,\"queues\":true}", "{\"enabled\":true} {}", "{\"future\":NaN}",
                "{/* comment */\"enabled\":true}")) {
            Files.writeString(path, original);
            LuxStrideConfig config = LuxStrideConfig.loadFrom(path);
            check(!config.enabled, "invalid config disables master");
            for (String module : MODULES) {
                check(!config.isModuleEnabled(module), "invalid config disables " + module);
                check(config.disabledReasons().containsKey(module), "invalid config reason for " + module);
            }
            config.enabled = true;
            config.save();
            equal(original, Files.readString(path), "kept malformed input byte for byte");
        }
    }

    private static void mixinSelection(Path temporary) throws IOException {
        LuxStrideMixinPlugin plugin = new LuxStrideMixinPlugin();
        for (String disabled : MODULES) {
            Path path = temporary.resolve("gating.json");
            Files.writeString(path, "{\"" + disabled + "\":false}");
            LuxStrideConfig config = LuxStrideConfig.loadFrom(path);
            LuxStrideConfig.setActive(config);
            equal(config, LuxStrideConfig.get(), "active config");
            plugin.onLoad(MIXIN_PACKAGE);
            for (var entry : MIXINS_BY_MODULE.entrySet()) {
                for (String mixin : entry.getValue()) {
                    boolean expected = !entry.getKey().equals(disabled)
                        && !(List.of("DataLayerAccessor", "SkyStorageInvoker").contains(mixin) && disabled.equals("queues"));
                    equal(expected, applies(plugin, mixin), "module gating for " + mixin);
                }
            }
        }
        LuxStrideConfig config = new LuxStrideConfig();
        LuxStrideConfig.setActive(config);
        plugin.onLoad(MIXIN_PACKAGE);
        config.setLithiumLoaded(true);
        check(applies(plugin, "LightEngineQueueMixin"), "Lithium keeps batch propagation");
        check(applies(plugin, "DataLayerAccessor"), "Lithium keeps nibble access");
        check(!applies(plugin, "UnknownMixin"), "unknown mixin rejected");
        check(!plugin.shouldApplyMixin("target", "outside.DataLayerAccessor"), "foreign mixin rejected");

        config.enabled = false;
        checkNoMixins(plugin, "master switch");
        config.enabled = true;
        for (String module : MODULES) {
            config.recordDisabledReason(module, "lighting engine conflict");
        }
        checkNoMixins(plugin, "lighting engine conflict");
    }

    private static boolean applies(LuxStrideMixinPlugin plugin, String name) {
        return plugin.shouldApplyMixin("target", MIXIN_PACKAGE + "." + name);
    }

    private static void checkNoMixins(LuxStrideMixinPlugin plugin, String description) {
        for (List<String> mixins : MIXINS_BY_MODULE.values()) {
            for (String mixin : mixins) {
                check(!applies(plugin, mixin), description + " disables " + mixin);
            }
        }
    }

    private static void counters() throws Exception {
        LuxStrideStats.reset();
        equal(snapshot(0), LuxStrideStats.snapshot(), "initial counters");
        List<Runnable> events = List.of(
                LuxStrideStats::recordSectionCacheInvalidation, LuxStrideStats::recordFastStateLookup,
                LuxStrideStats::recordEmptyShapeShortcut, LuxStrideStats::recordSkyAirSectionJump,
                LuxStrideStats::recordSkyBulkColumnWrite, LuxStrideStats::recordSkyBulkSectionFill,
                LuxStrideStats::recordFastNibbleRead, LuxStrideStats::recordPairedQueueDrain,
                LuxStrideStats::recordBlockSourceFastScan);
        int threads = 4;
        int repeats = 1_000;
        try (var executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> work = new ArrayList<>();
            for (int thread = 0; thread < threads; thread++) {
                work.add(executor.submit(() -> {
                    for (int index = 0; index < events.size(); index++) {
                        for (int count = 0; count < repeats * (index + 1); count++) {
                            events.get(index).run();
                        }
                    }
                }));
            }
            for (Future<?> task : work) {
                task.get();
            }
        }

        LuxStrideStats.Snapshot before = LuxStrideStats.snapshot();
        equal(snapshot(threads * repeats), before, "parallel increments per counter");
        LuxStrideStats.reset();
        equal(snapshot(0), LuxStrideStats.snapshot(), "reset counters");
        equal(snapshot(threads * repeats), before, "snapshot retains original counts");
    }

    private static LuxStrideStats.Snapshot snapshot(long step) {
        return new LuxStrideStats.Snapshot(step, 2 * step, 3 * step, 4 * step, 5 * step,
                6 * step, 7 * step, 8 * step, 9 * step);
    }

    private static void commands() throws CommandSyntaxException {
        LuxStrideConfig config = new LuxStrideConfig();
        LuxStrideConfig.setActive(config);
        LuxStrideStats.reset();
        LuxStrideStats.recordFastNibbleRead();

        new LuxStrideMod().onInitialize();
        for (Commands.CommandSelection selection : List.of(
                Commands.CommandSelection.DEDICATED, Commands.CommandSelection.INTEGRATED)) {
            CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
            CommandRegistrationCallback.EVENT.invoker().register(dispatcher, null, selection);
            List<String> messages = new ArrayList<>();
            CommandSource output = new CommandSource() {
                @Override
                public void sendSystemMessage(Component message) {
                    messages.add(message.getString());
                }

                @Override
                public boolean acceptsSuccess() {
                    return true;
                }

                @Override
                public boolean acceptsFailure() {
                    return true;
                }

                @Override
                public boolean shouldInformAdmins() {
                    return false;
                }
            };
            CommandSourceStack source = new CommandSourceStack(output, Vec3.ZERO, Vec2.ZERO, null,
                    LevelBasedPermissionSet.MODERATOR, Component.empty(), null);
            var reset = dispatcher.getRoot().getChild("luxstride").getChild("reset");
            check(!reset.canUse(source), "permission level 1 cannot reset statistics");
            source = source.withPermission(LevelBasedPermissionSet.ALL);
            dispatcher.execute("luxstride status", source);
            dispatcher.execute("luxstride modules", source);
            dispatcher.execute("luxstride stats", source);
            equal(1 + MODULES.size() + MODULES.size(), messages.size(), "public command output");
            check(messages.getFirst().contains("6 of 6"), "localized status text");
            check(messages.stream().anyMatch(line -> line.equals("Lighting storage batches with fast nibble reads 1")), "localized statistics");

            source = source.withPermission(LevelBasedPermissionSet.GAMEMASTER);
            dispatcher.execute("luxstride reset", source);
            equal(snapshot(0), LuxStrideStats.snapshot(), "permission level 2 can reset statistics");
            equal("LuxStride statistics reset.", messages.getLast(), "localized reset feedback");
            LuxStrideStats.recordFastNibbleRead();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void equal(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + ": expected " + expected + ", got " + actual);
        }
    }
}
