package dev.laffey.weallgonnadie;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Loads, validates and persists {@code config/weallgonnadie.json}.
 *
 * <p>Published snapshots are treated as immutable: {@link #update(Consumer)}
 * copies the current snapshot, applies the mutator, sanitizes the copy and
 * publishes it before writing it to disk.</p>
 */
public final class WeAllGonnaDieConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path PATH = FabricLoader.getInstance().getConfigDir().resolve("weallgonnadie.json");
    private static final Path TEMP_PATH = PATH.resolveSibling("weallgonnadie.json.tmp");
    private static final Path BROKEN_PATH = PATH.resolveSibling("weallgonnadie.json.broken");

    private static volatile Data data = new Data();

    private WeAllGonnaDieConfig() {
    }

    /**
     * Reloads the config file, keeping the current snapshot if the file is broken.
     *
     * @return {@code true} when the config was loaded (or created), {@code false}
     *         when the file was invalid/unreadable and the current snapshot was kept
     */
    public static synchronized boolean reload() {
        if (!Files.isRegularFile(PATH)) {
            data = new Data();
            save();
            return true;
        }

        Data loaded;
        try (Reader reader = Files.newBufferedReader(PATH)) {
            JsonElement tree = JsonParser.parseReader(reader);
            if (tree == null || !tree.isJsonObject() || !hasValidFieldTypes(tree.getAsJsonObject())) {
                backupBroken(null);
                return false;
            }
            loaded = GSON.fromJson(tree, Data.class);
        } catch (IOException | JsonParseException | IllegalArgumentException exception) {
            backupBroken(exception);
            return false;
        }

        if (loaded == null) {
            backupBroken(null);
            return false;
        }

        Data before = copy(loaded);
        sanitize(loaded);
        data = loaded;
        if (!sameValues(before, loaded)) {
            save();
        }
        return true;
    }

    /** Rejects values whose JSON type or enum value does not match the schema. */
    private static boolean hasValidFieldTypes(JsonObject object) {
        for (String field : new String[]{"enabled", "broadcastMessages"}) {
            JsonElement element = object.get(field);
            if (element != null && !(element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean())) {
                return false;
            }
        }
        JsonElement modeElement = object.get("mode");
        if (modeElement != null) {
            if (!(modeElement.isJsonPrimitive() && modeElement.getAsJsonPrimitive().isString())) {
                return false;
            }
            if (LinkMode.fromId(modeElement.getAsString()) == null) {
                return false;
            }
        }
        return true;
    }

    private static void backupBroken(Throwable cause) {
        try {
            Files.move(PATH, BROKEN_PATH, StandardCopyOption.REPLACE_EXISTING);
            if (cause != null) {
                WeAllGonnaDie.LOGGER.warn("Failed to read {}, keeping current config; backed up broken file to {}",
                        PATH, BROKEN_PATH, cause);
            } else {
                WeAllGonnaDie.LOGGER.warn("Failed to read {}, keeping current config; backed up broken file to {}",
                        PATH, BROKEN_PATH);
            }
        } catch (IOException | RuntimeException exception) {
            WeAllGonnaDie.LOGGER.warn("Failed to read {}, keeping current config; could not back up broken file to {}",
                    PATH, BROKEN_PATH, exception);
        }
        save();
    }

    /** Normalizes config fields into valid defaults. */
    public static void sanitize(Data config) {
        LinkMode parsed = LinkMode.fromId(config.mode);
        config.mode = parsed != null ? parsed.id() : LinkMode.DEATH_LINK.id();
    }

    /** Writes the current snapshot atomically, never truncating the live file on failure. */
    public static synchronized void save() {
        try {
            Files.createDirectories(PATH.getParent());
            Data snapshot = data;
            try (Writer writer = Files.newBufferedWriter(TEMP_PATH)) {
                GSON.toJson(snapshot, writer);
            }
            try {
                Files.move(TEMP_PATH, PATH, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(TEMP_PATH, PATH, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException exception) {
            try {
                Files.deleteIfExists(TEMP_PATH);
            } catch (IOException deleteException) {
                exception.addSuppressed(deleteException);
            }
            WeAllGonnaDie.LOGGER.warn("Failed to write {}", PATH, exception);
        }
    }

    /** Returns the current immutable snapshot. */
    public static Data get() {
        return data;
    }

    public static boolean isEnabled() {
        return data.enabled;
    }

    public static LinkMode getMode() {
        LinkMode parsed = LinkMode.fromId(data.mode);
        return parsed != null ? parsed : LinkMode.DEATH_LINK;
    }

    public static boolean isBroadcastMessages() {
        return data.broadcastMessages;
    }

    public static synchronized void update(Consumer<Data> mutator) {
        Data next = copy(data);
        mutator.accept(next);
        sanitize(next);
        data = next;
        save();
    }

    public static Data snapshot() {
        return copy(data);
    }

    public static synchronized void restore(Data saved) {
        Data next = saved != null ? copy(saved) : new Data();
        sanitize(next);
        data = next;
        save();
    }

    public static Data copy(Data source) {
        Data copy = new Data();
        copy.enabled = source.enabled;
        copy.mode = source.mode;
        copy.broadcastMessages = source.broadcastMessages;
        return copy;
    }

    private static boolean sameValues(Data left, Data right) {
        return left.enabled == right.enabled
                && Objects.equals(left.mode, right.mode)
                && left.broadcastMessages == right.broadcastMessages;
    }

    public static final class Data {
        public boolean enabled = true;
        public String mode = LinkMode.DEATH_LINK.id();
        public boolean broadcastMessages = true;
    }
}
