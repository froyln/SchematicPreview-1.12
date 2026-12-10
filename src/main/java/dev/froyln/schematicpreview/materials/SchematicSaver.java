package dev.froyln.schematicpreview.materials;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import javax.annotation.Nullable;

import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.ConfirmActionScreen;
import fi.dy.masa.malilib.gui.TextInputScreen;
import fi.dy.masa.malilib.gui.util.GuiUtils;
import fi.dy.masa.malilib.util.FileNameUtils;
import fi.dy.masa.malilib.overlay.message.MessageDispatcher;

import dev.froyln.schematicpreview.gui.PopupScreenCompat;
import dev.froyln.schematicpreview.render.PreviewCache;

/**
 * "Save" / "Save as" for a schematic read straight from disk for a material list, so Replace
 * edits can be written back. Only schematics with a backing file can be saved.
 */
public final class SchematicSaver
{
    private SchematicSaver()
    {
    }

    /**
     * Opens a confirm dialog, then overwrites {@code schematic}'s own file on confirm.
     */
    public static void save(ISchematic schematic)
    {
        Path file = schematic.getFile();
        BasicFileAttributes expected = SchematicFileRevision.get(schematic);

        if (isCurrent(file, expected) == false)
        {
            return;
        }

        String name = file.getFileName().toString();

        ConfirmActionScreen screen = new ConfirmActionScreen(280,
                "schematicpreview.gui.save_schematic.confirm_title",
                () -> overwrite(schematic, file, name, expected),
                "schematicpreview.gui.save_schematic.confirm_message", name);
        screen.setParent(GuiUtils.getCurrentScreen());
        BaseScreen.openScreen(PopupScreenCompat.keepPopupSize(screen));
    }

    /**
     * Opens a text input pre-filled with a "_replaced" suggestion and writes a new file next to
     * the source without replacing any existing file.
     */
    public static void saveAs(ISchematic schematic)
    {
        Path dir = schematic.getFile().getParent();
        String defaultName = FileNameUtils.getFileNameWithoutExtension(schematic.getFile().getFileName().toString()) + "_replaced";

        BaseScreen.openScreenWithParent(PopupScreenCompat.keepPopupSize(
                new TextInputScreen("schematicpreview.gui.save_schematic_as.title",
                                    defaultName, (name) -> writeAs(schematic, dir, name))));
    }

    private static boolean isCurrent(Path file, @Nullable BasicFileAttributes expected)
    {
        if (SchematicFileRevision.matches(file, expected))
        {
            return true;
        }

        MessageDispatcher.warning().translate("schematicpreview.message.schematic_save_revision");
        return false;
    }

    private static void overwrite(ISchematic schematic, Path file, String name, BasicFileAttributes expected)
    {
        if (isCurrent(file, expected) && SchematicFileWriter.overwrite(file,
                temporary -> schematic.writeToFile(temporary, true) && isCurrent(file, expected)))
        {
            SchematicFileRevision.remember(schematic, SchematicFileRevision.read(file));
            schematic.getMetadata().clearModifiedSinceSaved();
            PreviewCache.invalidate(file);
            MessageDispatcher.success().translate("schematicpreview.message.schematic_saved", name);
        }
    }

    private static boolean writeAs(ISchematic schematic, Path dir, String name)
    {
        if (name.trim().isEmpty())
        {
            return false;
        }

        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 ||
            name.indexOf(':') >= 0 || name.indexOf('\0') >= 0)
        {
            MessageDispatcher.error().translate("malilib.message.error.illegal_characters_in_file_name", name);
            return false;
        }

        String extension = schematic.getType().getFileNameExtension();
        Path file;

        try
        {
            file = dir.resolve(name.endsWith(extension) ? name : name + extension);
        }
        catch (InvalidPathException e)
        {
            MessageDispatcher.error().translate("malilib.message.error.illegal_characters_in_file_name", name);
            return false;
        }

        boolean success = SchematicFileWriter.create(file, temporary -> schematic.writeToFile(temporary, true));

        if (success)
        {
            PreviewCache.invalidateDirectory(dir);
            MessageDispatcher.success().translate("schematicpreview.message.schematic_saved", name);
        }

        return success;
    }
}
