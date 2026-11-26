package no.julian.luxstride.config;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class LuxStrideConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("LuxStride");
    private static final TypeAdapter<JsonElement> JSON = new Gson().getAdapter(JsonElement.class);
    private static final String FILE_NAME = "luxstride.json";
    private static final List<String> MODULE_IDS = List.of(
            "section_lookup", "state_opacity", "sky_columns", "nibble_access", "queues", "block_sources");

    private static volatile LuxStrideConfig active;

    public boolean enabled = true;
    public boolean sectionLookup = true;
    public boolean stateOpacity = true;
    public boolean skyColumns = true;
    public boolean nibbleAccess = true;
    public boolean queues = true;
    public boolean blockSources = true;

    private final Map<String, String> disabled = new ConcurrentHashMap<>();
    private Path path;
    private JsonObject original = new JsonObject();
    private volatile boolean lithiumLoaded;

    public static LuxStrideConfig get() {
        LuxStrideConfig config = active;
        return config == null ? initialize() : config;
    }

    private static synchronized LuxStrideConfig initialize() {
        if (active == null) {
            FabricLoader loader = FabricLoader.getInstance();
            if (loader.getModContainer("luxstride").isEmpty()) {
                active = new LuxStrideConfig();
            } else {
                try {
                    active = loadFrom(loader.getConfigDir().resolve(FILE_NAME));
                } catch (RuntimeException exception) {
                    active = invalidConfig(Path.of("config", FILE_NAME), exception);
                }
            }
        }
        return active;
    }

    public static synchronized void setActive(LuxStrideConfig config) {
        active = config;
    }

    public static LuxStrideConfig loadFrom(Path path) {
        Path target = path.toAbsolutePath().normalize();
        if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
            LuxStrideConfig config = new LuxStrideConfig();
            config.path = target;
            config.save();
            return config;
        }

        try (JsonReader reader = new JsonReader(Files.newBufferedReader(target))) {
            JsonObject document = readDocument(reader);
            LuxStrideConfig config = new LuxStrideConfig();
            config.enabled = readBoolean(document, "enabled");
            config.sectionLookup = readBoolean(document, "section_lookup");
            config.stateOpacity = readBoolean(document, "state_opacity");
            config.skyColumns = readBoolean(document, "sky_columns");
            config.nibbleAccess = readBoolean(document, "nibble_access");
            config.queues = readBoolean(document, "queues");
            config.blockSources = readBoolean(document, "block_sources");
            config.path = target;
            config.original = document;
            List<String> unknown = document.keySet().stream()
                    .filter(key -> !key.equals("enabled") && !MODULE_IDS.contains(key))
                    .toList();
            if (!unknown.isEmpty()) {
                LOGGER.info("Ignoring unrecognized LuxStride settings in {}: {}", target, unknown);
            }
            return config;
        } catch (IOException | JsonParseException | IllegalStateException exception) {
            return invalidConfig(target, exception);
        }
    }

    private static JsonObject readDocument(JsonReader reader) throws IOException {
        reader.setStrictness(Strictness.STRICT);
        JsonObject document = new JsonObject();
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if (document.has(key)) {
                throw new JsonParseException("Duplicate setting " + key);
            }
            document.add(key, JSON.read(reader));
        }
        reader.endObject();
        if (reader.peek() != JsonToken.END_DOCUMENT) {
            throw new JsonParseException("Unexpected data after the configuration object");
        }
        return document;
    }

    private static boolean readBoolean(JsonObject document, String key) {
        JsonElement value = document.get(key);
        if (value == null) {
            return true;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new JsonParseException("Expected a boolean for " + key);
        }
        return value.getAsBoolean();
    }

    private static LuxStrideConfig invalidConfig(Path target, Exception exception) {
        LOGGER.warn("Could not read LuxStride configuration at {}. Using vanilla lighting. {}",
                target, exception.getMessage());
        LuxStrideConfig config = new LuxStrideConfig();
        config.enabled = false;
        for (String moduleId : MODULE_IDS) {
            config.recordDisabledReason(moduleId, "luxstride.command.reason.invalid_config");
        }
        return config;
    }

    public synchronized void save() {
        if (path == null) {
            return;
        }

        JsonObject document = original.deepCopy();
        document.addProperty("enabled", enabled);
        document.addProperty("section_lookup", sectionLookup);
        document.addProperty("state_opacity", stateOpacity);
        document.addProperty("sky_columns", skyColumns);
        document.addProperty("nibble_access", nibbleAccess);
        document.addProperty("queues", queues);
        document.addProperty("block_sources", blockSources);
        Path temporary = null;
        try {
            Files.createDirectories(path.getParent());
            temporary = Files.createTempFile(path.getParent(), ".luxstride-", ".json");
            try (var output = Files.newBufferedWriter(temporary); JsonWriter writer = new JsonWriter(output)) {
                writer.setStrictness(Strictness.STRICT);
                writer.setIndent("  ");
                writer.setSerializeNulls(true);
                JSON.write(writer, document);
                output.write('\n');
            }
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            original = document;
        } catch (IOException exception) {
            LOGGER.warn("Could not save LuxStride configuration to {}", path, exception);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    LOGGER.warn("Could not remove temporary LuxStride configuration at {}", temporary, exception);
                }
            }
        }
    }

    public static List<String> moduleIds() {
        return MODULE_IDS;
    }

    public boolean isModuleEnabled(String moduleId) {
        boolean batchAccess = queues && !disabled.containsKey("queues");
        boolean requested = switch (moduleId) {
            case "section_lookup" -> batchAccess && sectionLookup;
            case "state_opacity" -> batchAccess && stateOpacity;
            case "sky_columns" -> skyColumns;
            case "nibble_access" -> batchAccess && nibbleAccess;
            case "queues" -> queues;
            case "block_sources" -> blockSources;
            default -> false;
        };
        return enabled && requested && !disabled.containsKey(moduleId);
    }

    public Map<String, String> disabledReasons() {
        return Map.copyOf(disabled);
    }

    public void recordDisabledReason(String moduleId, String reason) {
        disabled.put(moduleId, reason);
    }

    public boolean isLithiumLoaded() {
        return lithiumLoaded;
    }

    public void setLithiumLoaded(boolean loaded) {
        lithiumLoaded = loaded;
    }
}
