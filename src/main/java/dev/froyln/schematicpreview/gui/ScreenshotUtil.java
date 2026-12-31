package dev.froyln.schematicpreview.gui;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import javax.imageio.ImageIO;

import net.minecraft.client.Minecraft;

import fi.dy.masa.malilib.util.FileNameUtils;

/**
 * File-save and clipboard export for a captured preview image ({@link PreviewWidget#captureImage()}).
 * Both are one-shot, stateless operations - no caller keeps a reference to anything here.
 */
public final class ScreenshotUtil
{
    private static final AtomicBoolean COPYING = new AtomicBoolean();

    private ScreenshotUtil()
    {
    }

    public static void saveAsync(BufferedImage image, Path schematicPath, Consumer<File> onComplete)
    {
        Thread worker = new Thread(() -> {
            File saved = null;

            try
            {
                saved = save(image, schematicPath);
            }
            finally
            {
                File result = saved;
                Minecraft.getMinecraft().addScheduledTask(() -> onComplete.accept(result));
            }
        }, "SchematicPreview-SavePNG");
        worker.setDaemon(true);
        worker.start();
    }

    @Nullable
    public static File save(BufferedImage image, Path schematicPath)
    {
        try
        {
            Path dir = Minecraft.getMinecraft().gameDir.toPath().resolve("screenshots").resolve("schematicpreview");
            Files.createDirectories(dir);

            String stem = getCaptureStem(schematicPath);
            Path file = dir.resolve(stem + ".png");

            for (int suffix = 1; ; ++suffix)
            {
                try
                {
                    Files.createFile(file);
                    break;
                }
                catch (FileAlreadyExistsException e)
                {
                    file = dir.resolve(stem + "_" + suffix + ".png");
                }
            }

            boolean written = false;
            try
            {
                written = ImageIO.write(image, "png", file.toFile());
                return written ? file.toFile() : null;
            }
            finally
            {
                if (written == false)
                {
                    Files.deleteIfExists(file);
                }
            }
        }
        catch (IOException e)
        {
            return null;
        }
    }

    static String getCaptureStem(Path schematicPath)
    {
        // Preserve case and leave room for the timestamp, collision suffix and temporary extension.
        String name = FileNameUtils.getFileNameWithoutExtension(schematicPath.getFileName().toString())
                                   .replaceAll("[^A-Za-z0-9_-]", "_");
        String timestamp = FileNameUtils.getDateTimeString();
        int limit = 255 - timestamp.length() - 1 - 11 - ".gif.tmp".length();
        return name.substring(0, Math.min(name.length(), limit)) + "_" + timestamp;
    }

    public static void copyToClipboard(BufferedImage image, Consumer<Boolean> onComplete)
    {
        if (COPYING.compareAndSet(false, true) == false)
        {
            onComplete.accept(false);
            return;
        }

        Thread worker = new Thread(() -> {
            boolean copied = false;

            try
            {
                copied = copyToClipboard(image);
            }
            finally
            {
                boolean result = copied;
                COPYING.set(false);
                Minecraft.getMinecraft().addScheduledTask(() -> onComplete.accept(result));
            }
        }, "SchematicPreview-Clipboard");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean copyToClipboard(BufferedImage image)
    {
        if (System.getenv("WAYLAND_DISPLAY") != null && copyViaWlCopy(image))
        {
            return true;
        }

        try
        {
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(new TransferableImage(toOpaque(image)), null);
            return true;
        }
        catch (Exception e)
        {
            return false;
        }
    }

    /**
     * Under Wayland the game is an XWayland client and the compositor's clipboard bridge
     * truncates AWT's INCR transfer for large images, so hand the PNG to {@code wl-copy}
     * (a native owner) and fall back to AWT only if it isn't installed. See docs/development.md Gotchas.
     */
    private static boolean copyViaWlCopy(BufferedImage image)
    {
        Path png = null;
        Process process = null;

        try
        {
            png = Files.createTempFile("schematicpreview-clipboard-", ".png");

            if (ImageIO.write(image, "png", png.toFile()) == false)
            {
                return false;
            }

            process = new ProcessBuilder("wl-copy", "--type", "image/png")
                    .redirectInput(png.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(new File("/dev/null"))
                    .start();

            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
        catch (IOException e)
        {
            return false;
        }
        finally
        {
            if (process != null && process.isAlive())
            {
                process.destroyForcibly();
            }

            if (png != null)
            {
                try
                {
                    Files.deleteIfExists(png);
                }
                catch (IOException ignored)
                {
                }
            }
        }
    }

    /**
     * AWT re-encodes the clipboard image on demand and the JDK JPEG writer mangles ARGB input
     * (inverted colors), so the clipboard gets an opaque {@code TYPE_INT_RGB} composite over
     * the preview's background color.
     */
    private static BufferedImage toOpaque(BufferedImage image)
    {
        BufferedImage opaque = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = opaque.createGraphics();
        g.setColor(CLIPBOARD_BACKGROUND);
        g.fillRect(0, 0, opaque.getWidth(), opaque.getHeight());
        g.drawImage(image, 0, 0, null);
        g.dispose();
        return opaque;
    }

    private static final Color CLIPBOARD_BACKGROUND = new Color(13, 13, 13);

    private static final class TransferableImage implements Transferable
    {
        private final BufferedImage image;

        private TransferableImage(BufferedImage image)
        {
            this.image = image;
        }

        @Override
        public DataFlavor[] getTransferDataFlavors()
        {
            return new DataFlavor[] { DataFlavor.imageFlavor };
        }

        @Override
        public boolean isDataFlavorSupported(DataFlavor flavor)
        {
            return DataFlavor.imageFlavor.equals(flavor);
        }

        @Override
        public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException
        {
            if (DataFlavor.imageFlavor.equals(flavor) == false)
            {
                throw new UnsupportedFlavorException(flavor);
            }

            return this.image;
        }
    }
}
