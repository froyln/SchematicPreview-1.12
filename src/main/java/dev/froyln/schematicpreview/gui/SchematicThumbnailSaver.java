package dev.froyln.schematicpreview.gui;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.function.Consumer;
import javax.annotation.Nullable;

import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.ConfirmActionScreen;
import fi.dy.masa.malilib.gui.util.GuiUtils;
import fi.dy.masa.malilib.overlay.message.MessageDispatcher;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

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

    private static boolean isCurrent(Path file, @Nullable FileStamp expected)
    {
        if (expected != null && expected.equals(stamp(file)))
        {
            return true;
        }

        MessageDispatcher.warning().translate("schematicpreview.message.thumbnail_changed");
        return false;
    }

    private static void save(ISchematic schematic, Path file, FileStamp expected, BufferedImage capture,
                             Consumer<FileStamp> onSaved)
    {
        if (isCurrent(file, expected) == false)
        {
            return;
        }

        int[] pixels = resize(capture);

        if (SchematicFileWriter.overwrite(file, temporary ->
                writeThumbnail(file, temporary, pixels) && isCurrent(file, expected)))
        {
            schematic.getMetadata().setPreviewImagePixelData(pixels);
            FileStamp updated = stamp(file);
            if (updated != null) onSaved.accept(updated);
            PreviewCache.invalidateThumbnail(file);
            MessageDispatcher.success().translate("schematicpreview.message.thumbnail_saved", file.getFileName().toString());
        }
    }

    private static boolean writeThumbnail(Path file, Path temporary, int[] pixels)
    {
        try (InputStream source = Files.newInputStream(file))
        {
            NBTTagCompound root = CompressedStreamTools.readCompressed(source);

            if (root.hasKey("Metadata", 10) == false)
            {
                MessageDispatcher.error().translate("schematicpreview.message.thumbnail_save_failed");
                return false;
            }

            root.getCompoundTag("Metadata").setIntArray("PreviewImageData", pixels);

            try (OutputStream output = Files.newOutputStream(temporary))
            {
                CompressedStreamTools.writeCompressed(root, output);
            }

            return true;
        }
        catch (IOException e)
        {
            MessageDispatcher.error().translate("schematicpreview.message.thumbnail_save_failed");
            return false;
        }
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
