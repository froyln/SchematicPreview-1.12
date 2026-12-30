package dev.froyln.schematicpreview.gui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;

import org.lwjgl.opengl.GL11;

import dev.froyln.schematicpreview.materials.SchematicFileRevision;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;

/** Reads the Litematica metadata image without constructing its block containers. */
public final class SchematicThumbnailCache
{
    private static final int MAX_ENTRIES = 96;
    private static final long STAT_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final ThreadPoolExecutor LOADER = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(128), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-ThumbnailLoader");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());
    private static final Map<Path, Entry> ENTRIES = new LinkedHashMap<Path, Entry>(16, 0.75f, true);

    private SchematicThumbnailCache()
    {
    }

    public static boolean render(Path path, int x, int y, int width, int height, float z)
    {
        if (width <= 0 || height <= 0 || path.getFileName() == null ||
            path.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".litematic") == false)
        {
            return false;
        }

        Entry entry = getEntry(path);
        if (entry == null)
        {
            return false;
        }

        if (entry.image == null && entry.imageFuture.isDone())
        {
            try
            {
                entry.image = entry.imageFuture.getNow(null);
            }
            catch (RuntimeException ignored)
            {
                entry.image = null;
            }
        }

        if (entry.image == null)
        {
            return false;
        }

        if (entry.textureId == 0)
        {
            int id = TextureUtil.glGenTextures();
            TextureUtil.uploadTextureImageAllocate(id, entry.image, false, true);
            entry.textureId = id;
        }

        int imageWidth = entry.image.getWidth();
        int imageHeight = entry.image.getHeight();
        float scale = Math.min((float) width / imageWidth, (float) height / imageHeight);
        int drawWidth = Math.max(1, Math.round(imageWidth * scale));
        int drawHeight = Math.max(1, Math.round(imageHeight * scale));
        int drawX = x + (width - drawWidth) / 2;
        int drawY = y + (height - drawHeight) / 2;

        GlStateManager.enableTexture2D();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.bindTexture(entry.textureId);

        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buffer.pos(drawX, drawY + drawHeight, z).tex(0.0, 1.0).endVertex();
        buffer.pos(drawX + drawWidth, drawY + drawHeight, z).tex(1.0, 1.0).endVertex();
        buffer.pos(drawX + drawWidth, drawY, z).tex(1.0, 0.0).endVertex();
        buffer.pos(drawX, drawY, z).tex(0.0, 0.0).endVertex();
        tessellator.draw();

        GlStateManager.disableBlend();
        GlStateManager.resetColor();
        return true;
    }

    @Nullable
    private static synchronized Entry getEntry(Path path)
    {
        long now = System.nanoTime();
        Entry entry = ENTRIES.get(path);

        if (entry != null && now - entry.lastStat < STAT_INTERVAL_NANOS)
        {
            return entry;
        }

        try
        {
            BasicFileAttributes revision = Files.readAttributes(path, BasicFileAttributes.class);

            if (revision.isRegularFile() == false)
            {
                delete(ENTRIES.remove(path));
                return null;
            }

            if (entry == null || SchematicFileRevision.sameRevision(entry.revision, revision) == false)
            {
                if (entry != null)
                {
                    delete(ENTRIES.remove(path));
                }
                entry = new Entry(path, revision, now);
                ENTRIES.put(path, entry);
            }
            else
            {
                entry.lastStat = now;
            }

            evictOverflow();
            return entry;
        }
        catch (RejectedExecutionException e)
        {
            // Saturation is temporary. Leave the path uncached so it can retry.
            return null;
        }
        catch (IOException e)
        {
            if (entry != null)
            {
                delete(entry);
                ENTRIES.remove(path);
            }
            return null;
        }
    }

    public static synchronized void invalidate(Path path)
    {
        delete(ENTRIES.remove(path));
    }

    public static synchronized void close()
    {
        for (Entry entry : ENTRIES.values()) delete(entry);
        ENTRIES.clear();
    }

    public static synchronized boolean hasEntries()
    {
        return ENTRIES.isEmpty() == false;
    }

    private static void evictOverflow()
    {
        while (ENTRIES.size() > MAX_ENTRIES)
        {
            Iterator<Entry> iterator = ENTRIES.values().iterator();
            Entry oldest = iterator.next();
            iterator.remove();
            delete(oldest);
        }
    }

    private static void delete(@Nullable Entry entry)
    {
        if (entry != null)
        {
            entry.imageFuture.cancel(false);

            if (entry.textureId != 0)
            {
                TextureUtil.deleteTexture(entry.textureId);
            }
        }
    }

    private static final class Entry
    {
        private final BasicFileAttributes revision;
        private long lastStat;
        private final CompletableFuture<java.awt.image.BufferedImage> imageFuture;
        @Nullable private java.awt.image.BufferedImage image;
        private int textureId;

        Entry(Path path, BasicFileAttributes revision, long lastStat)
        {
            this.revision = revision;
            this.lastStat = lastStat;
            this.imageFuture = new CompletableFuture<>();
            Runnable task = () -> {
                if (this.imageFuture.isCancelled() == false)
                {
                    try
                    {
                        this.imageFuture.complete(SchematicThumbnailReader.read(path, this.imageFuture::isCancelled));
                    }
                    catch (RuntimeException e)
                    {
                        this.imageFuture.completeExceptionally(e);
                    }
                }
            };
            this.imageFuture.whenComplete((image, error) -> LOADER.remove(task));
            LOADER.execute(task);
        }
    }

}
