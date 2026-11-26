package no.julian.luxstride.diag;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import no.julian.luxstride.config.LuxStrideConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;

public final class LuxStrideCommand {
    private static final Map<String, String> ENGLISH = loadEnglish();

    private LuxStrideCommand() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) ->
                dispatcher.register(Commands.literal("luxstride")
                        .then(Commands.literal("status").executes(command -> status(command.getSource())))
                        .then(Commands.literal("modules").executes(command -> modules(command.getSource())))
                        .then(Commands.literal("stats").executes(command -> stats(command.getSource())))
                        .then(Commands.literal("reset")
                                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                                .executes(command -> reset(command.getSource())))));
    }

    private static int status(CommandSourceStack source) {
        LuxStrideConfig config = LuxStrideConfig.get();
        long active = LuxStrideConfig.moduleIds().stream().filter(config::isModuleEnabled).count();
        send(source, "luxstride.command.status", active, LuxStrideConfig.moduleIds().size());
        return 1;
    }

    private static int modules(CommandSourceStack source) {
        LuxStrideConfig config = LuxStrideConfig.get();
        Map<String, String> reasons = config.disabledReasons();
        for (String moduleId : LuxStrideConfig.moduleIds()) {
            String state = reasons.get(moduleId);
            if (state == null) {
                if (!config.isModuleEnabled(moduleId)) {
                    state = "luxstride.command.module.disabled";
                } else if (moduleId.equals("state_opacity") && config.isLithiumLoaded()) {
                    state = "luxstride.command.module.lithium";
                } else {
                    state = "luxstride.command.module.enabled";
                }
            }
            send(source, "luxstride.command.module.line", moduleId, translated(state));
        }
        return 1;
    }

    private static int stats(CommandSourceStack source) {
        LuxStrideStats.Snapshot snapshot = LuxStrideStats.snapshot();
        send(source, "luxstride.command.stats.section_lookup", snapshot.sectionCacheInvalidations());
        send(source, "luxstride.command.stats.state_opacity", snapshot.fastStateLookups(),
                snapshot.emptyShapeShortcuts());
        send(source, "luxstride.command.stats.sky_columns", snapshot.skyAirSectionJumps(),
                snapshot.skyBulkColumnWrites(), snapshot.skyBulkSectionFills());
        send(source, "luxstride.command.stats.nibble_access", snapshot.fastNibbleReads());
        send(source, "luxstride.command.stats.queues", snapshot.pairedQueueDrains());
        send(source, "luxstride.command.stats.block_sources", snapshot.blockSourceFastScans());
        return 1;
    }

    private static int reset(CommandSourceStack source) {
        LuxStrideStats.reset();
        send(source, "luxstride.command.reset");
        return 1;
    }

    private static void send(CommandSourceStack source, String key, Object... args) {
        source.sendSuccess(() -> translated(key, args), false);
    }

    private static Component translated(String key, Object... args) {
        return Component.translatableWithFallback(key, ENGLISH.getOrDefault(key, key), args);
    }

    private static Map<String, String> loadEnglish() {
        Map<String, String> translations = new HashMap<>();
        try (InputStream input = LuxStrideCommand.class.getResourceAsStream("/assets/luxstride/lang/en_us.json")) {
            if (input == null) {
                throw new IllegalStateException("Missing LuxStride English translations");
            }
            Language.loadFromJson(input, translations::put);
        } catch (IOException exception) {
            throw new UncheckedIOException("Could not read LuxStride English translations", exception);
        }
        return Map.copyOf(translations);
    }
}
