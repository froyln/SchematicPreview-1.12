package dev.froyln.schematicpreview.gui;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import javax.annotation.Nullable;

import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.litematica.schematic.SchematicMetadata;
import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.ConfirmActionScreen;
import fi.dy.masa.malilib.gui.util.GuiUtils;
import fi.dy.masa.malilib.overlay.message.MessageDispatcher;
import java.util.function.Consumer;

import dev.froyln.schematicpreview.materials.SchematicFileWriter;
import dev.froyln.schematicpreview.render.PreviewCache;

/** Saves the current render into Litematica's embedded 140x140 metadata image. */
public final class SchematicThumbnailSaver
{
    private static final int SIZE = 140;

    private SchematicThumbnailSaver()
    {
    }

    @Nullable
    public static FileStamp stamp(Path file)
    {
        try
        {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            return attrs.isRegularFile() ? new FileStamp(attrs.lastModifiedTime(), attrs.size(), attrs.fileKey()) : null;
        }
        catch (IOException e)
        {
            return null;
        }
    }

    public static boolean isSupported(Path file, @Nullable ISchematic schematic)
    {
        return schematic != null && file.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".litematic") &&
               file.equals(schematic.getFile());
    }

    public static void confirm(ISchematic schematic, Path file, FileStamp expected, BufferedImage capture,
                               Consumer<FileStamp> onSaved)
    {
        String key = schematic.getMetadata().getPreviewImagePixelData() == null
                ? "schematicpreview.message.thumbnail_save_confirm"
                : "schematicpreview.message.thumbnail_replace_confirm";
        String name = file.getFileName().toString();
        ConfirmActionScreen screen = new ConfirmActionScreen(280,
                "schematicpreview.gui.thumbnail_save.title",
                () -> save(schematic, file, expected, capture, onSaved), key, name);
        screen.setParent(GuiUtils.getCurrentScreen());
        BaseScreen.openScreen(PopupScreenCompat.keepPopupSize(screen));
    }

    private static void save(ISchematic schematic, Path file, FileStamp expected, BufferedImage capture,
                             Consumer<FileStamp> onSaved)
    {
        FileStamp current = stamp(file);
        if (expected.equals(current) == false)
        {
            MessageDispatcher.warning().translate("schematicpreview.message.thumbnail_changed");
            return;
        }

        SchematicMetadata metadata = schematic.getMetadata();
        int[] previousPixels = metadata.getPreviewImagePixelData();
        long previousModified = metadata.getTimeModified();
        boolean wasDirty = metadata.wasModifiedSinceSaved();
        int[] pixels = resize(capture);
        metadata.setPreviewImagePixelData(pixels);
        metadata.setTimeModifiedToNow();
        metadata.setModifiedSinceSaved();

        if (SchematicFileWriter.overwrite(file, temporary -> schematic.writeToFile(temporary, true)))
        {
            metadata.clearModifiedSinceSaved();
            PreviewCache.invalidateThumbnail(file);
            FileStamp updated = stamp(file);
            if (updated != null) onSaved.accept(updated);
            MessageDispatcher.success().translate("schematicpreview.message.thumbnail_saved", file.getFileName().toString());
        }
        else
        {
            restore(metadata, previousPixels, previousModified, wasDirty);
            MessageDispatcher.error().translate("schematicpreview.message.thumbnail_save_failed");
        }
    }

    private static void restore(SchematicMetadata metadata, @Nullable int[] pixels, long modified, boolean wasDirty)
    {
        metadata.setPreviewImagePixelData(pixels);
        metadata.setTimeModified(modified);
        if (wasDirty) metadata.setModifiedSinceSaved(); else metadata.clearModifiedSinceSaved();
    }

    private static int[] resize(BufferedImage source)
    {
        BufferedImage target = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = target.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.drawImage(source, 0, 0, SIZE, SIZE, null);
        graphics.dispose();
        return target.getRGB(0, 0, SIZE, SIZE, null, 0, SIZE);
    }

    public static final class FileStamp
    {
        private final FileTime modified;
        private final long size;
        @Nullable private final Object fileKey;

        private FileStamp(FileTime modified, long size, @Nullable Object fileKey)
        {
            this.modified = modified;
            this.size = size;
            this.fileKey = fileKey;
        }

        @Override
        public boolean equals(Object other)
        {
            if (this == other) return true;
            if (other instanceof FileStamp == false) return false;
            FileStamp stamp = (FileStamp) other;
            return this.size == stamp.size && this.modified.equals(stamp.modified) &&
                   java.util.Objects.equals(this.fileKey, stamp.fileKey);
        }

        @Override
        public int hashCode()
        {
            return java.util.Objects.hash(this.modified, this.size, this.fileKey);
        }
    }
}
