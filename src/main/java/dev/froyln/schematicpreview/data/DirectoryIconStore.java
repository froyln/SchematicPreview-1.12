package dev.froyln.schematicpreview.data;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import javax.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import net.minecraft.item.Item;

import fi.dy.masa.malilib.config.util.ConfigUtils;
import fi.dy.masa.malilib.util.data.json.JsonUtils;

import dev.froyln.schematicpreview.Reference;

/**
 * Per-directory custom icons, keyed by absolute path with {@code /} separators, persisted to
 * {@code config/schematicpreview_icons.json}. Unknown item ids are dropped on load; the file
 * is rewritten only after a user change.
 */
public final class DirectoryIconStore
{
    private static final String FILE_NAME = Reference.MOD_ID + "_icons.json";

    private static final Map<String, Entry> ICONS = new HashMap<>();

    private DirectoryIconStore()
    {
    }

    public static void load()
    {
        ICONS.clear();

        JsonElement root = JsonUtils.parseJsonFile(getFile());

        if (root == null || root.isJsonObject() == false)
        {
            return;
        }

        JsonObject icons = JsonUtils.getNestedObject(root.getAsJsonObject(), "icons", false);

        if (icons == null)
        {
            return;
        }

        for (Map.Entry<String, JsonElement> e : icons.entrySet())
        {
            if (e.getValue().isJsonObject() == false)
            {
                continue;
            }

            JsonObject obj = e.getValue().getAsJsonObject();
            String itemId = JsonUtils.getString(obj, "itemId");

            if (itemId == null || Item.getByNameOrId(itemId) == null)
            {
                continue;
            }

            IconPosition position = IconPosition.fromJsonName(JsonUtils.getStringOrDefault(obj, "pos", IconPosition.DEFAULT.jsonName));
            ICONS.put(e.getKey(), new Entry(itemId, position));
        }
    }

    private static boolean save()
    {
        JsonObject root = new JsonObject();
        JsonObject icons = new JsonObject();

        for (Map.Entry<String, Entry> e : ICONS.entrySet())
        {
            JsonObject obj = new JsonObject();
            obj.addProperty("itemId", e.getValue().itemId);
            obj.addProperty("pos", e.getValue().position.jsonName);
            icons.add(e.getKey(), obj);
        }

        root.add("icons", icons);
        Path file = getFile();

        try
        {
            Files.createDirectories(file.getParent());
            Path temporary = Files.createTempFile(file.getParent(), Reference.MOD_ID + "_icons-", ".tmp");

            try
            {
                Files.write(temporary, JsonUtils.GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return true;
            }
            finally
            {
                Files.deleteIfExists(temporary);
            }
        }
        catch (IOException e)
        {
            org.apache.logging.log4j.LogManager.getLogger(Reference.MOD_ID).warn("Failed to save directory icons", e);
            return false;
        }
    }

    @Nullable
    public static Entry get(Path directory)
    {
        return ICONS.get(keyFor(directory));
    }

    /**
     * @return whether the registered item was successfully saved.
     */
    public static boolean set(Path directory, String itemId, IconPosition position)
    {
        if (Item.getByNameOrId(itemId) == null)
        {
            return false;
        }

        String key = keyFor(directory);
        Entry previous = ICONS.put(key, new Entry(itemId, position));

        if (save())
        {
            return true;
        }

        if (previous != null)
        {
            ICONS.put(key, previous);
        }
        else
        {
            ICONS.remove(key);
        }

        return false;
    }

    public static boolean remove(Path directory)
    {
        String key = keyFor(directory);
        Entry previous = ICONS.remove(key);

        if (previous == null || save())
        {
            return true;
        }

        ICONS.put(key, previous);
        return false;
    }

    private static String keyFor(Path directory)
    {
        return directory.toAbsolutePath().normalize().toString().replace(File.separatorChar, '/');
    }

    private static Path getFile()
    {
        return ConfigUtils.getConfigDirectory().resolve(FILE_NAME);
    }

    public static class Entry
    {
        public final String itemId;
        public final IconPosition position;

        public Entry(String itemId, IconPosition position)
        {
            this.itemId = itemId;
            this.position = position;
        }
    }
}
