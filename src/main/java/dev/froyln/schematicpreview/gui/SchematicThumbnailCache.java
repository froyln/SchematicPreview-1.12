package dev.froyln.schematicpreview.gui;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;

import org.lwjgl.opengl.GL11;

import dev.froyln.schematicpreview.materials.SchematicFileRevision;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;

/**
 * Reads Litematica's embedded 2D metadata image off-thread without constructing block
 * containers. Uploaded textures are kept across menu opens (LRU-bounded) and validated
 * asynchronously so reopening the browser never stalls on disk I/O or GZIP decompression.
 */
public final class SchematicThumbnailCache
{
    private static final int MAX_ENTRIES = 96;
    private static final int MAX_UPLOADS_PER_WINDOW = 4;
    private static final long UPLOAD_WINDOW_NANOS = TimeUnit.MILLISECONDS.toNanos(8);
    private static final long BASE_STAT_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(3);
    private static final long STAT_JITTER_MASK_NANOS = TimeUnit.SECONDS.toNanos(2);

    private static final AtomicInteger LOADER_THREAD_ID = new AtomicInteger(1);
    private static final ThreadPoolExecutor LOADER = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(128), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-ThumbnailLoader-" + LOADER_THREAD_ID.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    private static final ThreadPoolExecutor STAT_EXECUTOR = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(128), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-ThumbnailStat");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    private static final Map<Path, Entry> ENTRIES = new LinkedHashMap<>(16, 0.75f, true);
    private static long uploadWindowStartNanos;
    private static int uploadsInWindow;

    private SchematicThumbnailCache()
    {
    }

    public static boolean render(Path path, int x, int y, int width, int height, float z)
    {
        if (width <= 0 || height <= 0 || path.getFileName() == null ||
            path.toString().toLowerCase(Locale.ROOT).endsWith(".litematic") == false)
        {
            return false;
        }

        Entry entry = getEntry(path);

        if (entry == null)
        {
            return false;
        }

        if (entry.textureId == 0)
        {
            if (entry.loadDone == false)
            {
                if (entry.future.isDone() == false)
                {
                    return false;
                }

                LoadResult result = null;
                try
                {
                    result = entry.future.getNow(null);
                }
                catch (RuntimeException ignored)
                {
                }

                entry.loadDone = true;
                entry.revision = result != null ? result.revision : null;
                entry.pendingImage = result != null ? result.image : null;
            }

            if (entry.pendingImage == null)
            {
                return false;
            }

            if (tryAcquireUploadSlot() == false)
            {
                return false;
            }

            BufferedImage image = entry.pendingImage;
            int id = TextureUtil.glGenTextures();
            TextureUtil.uploadTextureImageAllocate(id, image, false, true);
            entry.textureId = id;
            entry.imageWidth = image.getWidth();
            entry.imageHeight = image.getHeight();
            // Release heap pixel buffer immediately after GPU upload.
            entry.pendingImage = null;
        }

        int imageWidth = entry.imageWidth;
        int imageHeight = entry.imageHeight;

        if (imageWidth <= 0 || imageHeight <= 0)
        {
            return false;
        }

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

    private static boolean tryAcquireUploadSlot()
    {
        long now = System.nanoTime();

        if (now - uploadWindowStartNanos >= UPLOAD_WINDOW_NANOS)
        {
            uploadWindowStartNanos = now;
            uploadsInWindow = 0;
        }

        if (uploadsInWindow >= MAX_UPLOADS_PER_WINDOW)
        {
            return false;
        }

        ++uploadsInWindow;
        return true;
    }

    @Nullable
    private static Entry getEntry(Path path)
    {
        long now = System.nanoTime();
        Entry entry = ENTRIES.get(path);

        if (entry != null)
        {
            if (entry.stale)
            {
                delete(ENTRIES.remove(path));
                entry = null;
            }
            else
            {
                if (entry.loadDone && now - entry.lastStat >= entry.statIntervalNanos)
                {
                    scheduleRevisionCheck(path, entry, now);
                }

                return entry;
            }
        }

        try
        {
            entry = new Entry(path, now);
            ENTRIES.put(path, entry);
            evictOverflow();
            return entry;
        }
        catch (RejectedExecutionException e)
        {
            // Saturation is temporary. Leave the path uncached so it can retry.
            return null;
        }
    }

    private static void scheduleRevisionCheck(Path path, Entry entry, long now)
    {
        if (entry.checking.compareAndSet(false, true) == false)
        {
            return;
        }

        entry.lastStat = now;
        BasicFileAttributes expected = entry.revision;

        try
        {
            STAT_EXECUTOR.execute(() -> {
                try
                {
                    BasicFileAttributes current = SchematicFileRevision.read(path);

                    if (SchematicFileRevision.sameRevision(expected, current) == false)
                    {
                        entry.stale = true;
                    }
                }
                finally
                {
                    entry.checking.set(false);
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            entry.checking.set(false);
        }
    }

    public static void invalidate(Path path)
    {
        delete(ENTRIES.remove(path));
    }

    public static void close()
    {
        for (Entry entry : ENTRIES.values())
        {
            delete(entry);
        }

        ENTRIES.clear();
    }

    public static boolean hasEntries()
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
            entry.future.cancel(false);
            entry.pendingImage = null;

            if (entry.textureId != 0)
            {
                TextureUtil.deleteTexture(entry.textureId);
                entry.textureId = 0;
            }
        }
    }

    private static final class LoadResult
    {
        @Nullable private final BasicFileAttributes revision;
        @Nullable private final BufferedImage image;

        private LoadResult(@Nullable BasicFileAttributes revision, @Nullable BufferedImage image)
        {
            this.revision = revision;
            this.image = image;
        }
    }

    private static final class Entry
    {
        private final CompletableFuture<LoadResult> future;
        private final long statIntervalNanos;
        private final AtomicBoolean checking = new AtomicBoolean();
        private long lastStat;
        private boolean loadDone;
        @Nullable private BasicFileAttributes revision;
        @Nullable private BufferedImage pendingImage;
        private int textureId;
        private int imageWidth;
        private int imageHeight;
        private volatile boolean stale;

        Entry(Path path, long now)
        {
            this.lastStat = now;
            // Stagger rechecks per path so visible tiles never stat in lockstep.
            long jitter = (path.hashCode() & 0x7FFFFFFFL) % STAT_JITTER_MASK_NANOS;
            this.statIntervalNanos = BASE_STAT_INTERVAL_NANOS + jitter;
            this.future = new CompletableFuture<>();
            Runnable task = () -> {
                if (this.future.isCancelled() == false)
                {
                    try
                    {
                        BasicFileAttributes rev = SchematicFileRevision.read(path);
                        BufferedImage img = rev != null
                                ? SchematicThumbnailReader.read(path, this.future::isCancelled)
                                : null;
                        this.future.complete(new LoadResult(rev, img));
                    }
                    catch (RuntimeException e)
                    {
                        this.future.completeExceptionally(e);
                    }
                }
            };
            this.future.whenComplete((result, error) -> LOADER.remove(task));
            LOADER.execute(task);
        }
    }
}
