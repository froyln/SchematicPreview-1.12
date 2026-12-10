package dev.froyln.schematicpreview.materials;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import javax.annotation.Nullable;

import fi.dy.masa.litematica.schematic.ISchematic;

/** Tracks the disk revision that a loaded schematic represents. */
public final class SchematicFileRevision
{
    private static final Map<ISchematic, BasicFileAttributes> REVISIONS = new WeakHashMap<>();

    private SchematicFileRevision()
    {
    }

    @Nullable
    public static BasicFileAttributes read(Path path)
    {
        try
        {
            BasicFileAttributes revision = Files.readAttributes(path, BasicFileAttributes.class);
            return revision.isRegularFile() ? revision : null;
        }
        catch (IOException e)
        {
            return null;
        }
    }

    public static boolean matches(Path path, @Nullable BasicFileAttributes expected)
    {
        return expected != null && sameRevision(expected, read(path));
    }

    public static boolean sameRevision(@Nullable BasicFileAttributes expected, @Nullable BasicFileAttributes current)
    {
        if (expected == null || current == null)
        {
            return expected == current;
        }

        return expected.size() == current.size() &&
                expected.lastModifiedTime().equals(current.lastModifiedTime()) &&
                Objects.equals(expected.fileKey(), current.fileKey());
    }

    @Nullable
    public static synchronized BasicFileAttributes get(ISchematic schematic)
    {
        return REVISIONS.get(schematic);
    }

    public static synchronized void remember(ISchematic schematic, @Nullable BasicFileAttributes revision)
    {
        REVISIONS.put(schematic, revision);
    }
}
