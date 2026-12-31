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
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;

import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.ConfirmActionScreen;
import fi.dy.masa.malilib.gui.util.GuiUtils;
import fi.dy.masa.malilib.overlay.message.MessageDispatcher;

import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

import dev.froyln.schematicpreview.materials.SchematicFileRevision;
import dev.froyln.schematicpreview.materials.SchematicFileWriter;
import dev.froyln.schematicpreview.render.PreviewCache;

/** Saves the current render into Litematica's embedded 140x140 metadata image off-thread. */
public final class SchematicThumbnailSaver
{
    private static final int SIZE = 140;
    private static final AtomicBoolean SAVING = new AtomicBoolean();

    private SchematicThumbnailSaver()
    {
    }

    public static boolean isSupported(Path file, @Nullable ISchematic schematic)
    {
        return schematic != null && file.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".litematic") &&
               file.equals(schematic.getFile());
    }

    public static void confirm(ISchematic schematic, Path file, BufferedImage capture)
    {
        BasicFileAttributes expected = SchematicFileRevision.get(schematic);

        if (isCurrent(file, expected) == false)
        {
            return;
        }

        String key = schematic.getMetadata().getPreviewImagePixelData() == null
                ? "schematicpreview.message.thumbnail_save_confirm"
                : "schematicpreview.message.thumbnail_replace_confirm";
        String name = file.getFileName().toString();
        ConfirmActionScreen screen = new ConfirmActionScreen(280,
                "schematicpreview.gui.thumbnail_save.title",
                () -> save(schematic, file, expected, capture), key, name);
        screen.setParent(GuiUtils.getCurrentScreen());
        BaseScreen.openScreen(PopupScreenCompat.keepPopupSize(screen));
    }

    private static boolean isCurrent(Path file, @Nullable BasicFileAttributes expected)
    {
        if (SchematicFileRevision.matches(file, expected))
        {
            return true;
        }

        MessageDispatcher.warning().translate("schematicpreview.message.thumbnail_changed");
        return false;
    }

    private static void save(ISchematic schematic, Path file, BasicFileAttributes expected, BufferedImage capture)
    {
        if (SAVING.compareAndSet(false, true) == false)
        {
            return;
        }

        Thread worker = new Thread(() -> {
            int[] pixels = null;
            boolean changed = false;
            boolean saved = false;
            BasicFileAttributes newRevision = null;

            try
            {
                if (SchematicFileRevision.matches(file, expected) == false)
                {
                    changed = true;
                }
                else
                {
                    pixels = resize(capture);
                    final int[] finalPixels = pixels;
                    final boolean[] changedDuringWrite = { false };

                    saved = SchematicFileWriter.overwrite(file, temporary -> {
                        if (writeThumbnail(file, temporary, finalPixels) == false)
                        {
                            return false;
                        }

                        if (SchematicFileRevision.matches(file, expected) == false)
                        {
                            changedDuringWrite[0] = true;
                            return false;
                        }

                        return true;
                    });

                    changed = changedDuringWrite[0];

                    if (saved)
                    {
                        newRevision = SchematicFileRevision.read(file);
                    }
                }
            }
            finally
            {
                SAVING.set(false);
            }

            final int[] resultPixels = pixels;
            final boolean resultChanged = changed;
            final boolean resultSaved = saved;
            final BasicFileAttributes resultRevision = newRevision;

            Minecraft.getMinecraft().addScheduledTask(() -> {
                if (resultSaved && resultPixels != null)
                {
                    schematic.getMetadata().setPreviewImagePixelData(resultPixels);
                    SchematicFileRevision.remember(schematic, resultRevision);
                    PreviewCache.onThumbnailUpdated(file, resultRevision);
                    MessageDispatcher.success().translate("schematicpreview.message.thumbnail_saved", file.getFileName().toString());
                }
                else if (resultChanged)
                {
                    MessageDispatcher.warning().translate("schematicpreview.message.thumbnail_changed");
                }
                else
                {
                    MessageDispatcher.error().translate("schematicpreview.message.thumbnail_save_failed");
                }
            });
        }, "SchematicPreview-ThumbnailSaver");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean writeThumbnail(Path file, Path temporary, int[] pixels)
    {
        try (InputStream source = Files.newInputStream(file))
        {
            NBTTagCompound root = CompressedStreamTools.readCompressed(source);

            if (root.hasKey("Metadata", 10) == false)
            {
                return false;
            }

            root.getCompoundTag("Metadata").setIntArray("PreviewImageData", pixels);

            try (OutputStream output = Files.newOutputStream(temporary))
            {
                CompressedStreamTools.writeCompressed(root, output);
            }

            return true;
        }
        catch (IOException | RuntimeException e)
        {
            org.apache.logging.log4j.LogManager.getLogger("SchematicPreview")
                    .warn("Could not update schematic thumbnail {}", file, e);
            return false;
        }
    }

    private static int[] resize(BufferedImage source)
    {
        BufferedImage target = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = target.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        double scale = SIZE / (double) Math.max(source.getWidth(), source.getHeight());
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        graphics.drawImage(source, (SIZE - width) / 2, (SIZE - height) / 2, width, height, null);
        graphics.dispose();
        return target.getRGB(0, 0, SIZE, SIZE, null, 0, SIZE);
    }
}
