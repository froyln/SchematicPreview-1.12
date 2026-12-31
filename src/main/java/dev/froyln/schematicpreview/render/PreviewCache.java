package dev.froyln.schematicpreview.render;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.annotation.Nullable;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.math.Vec3d;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.gui.PreviewFullscreenScreen;
import dev.froyln.schematicpreview.gui.SchematicThumbnailCache;
import dev.froyln.schematicpreview.materials.SchematicFileRevision;
import fi.dy.masa.litematica.gui.BaseSchematicBrowserScreen;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.litematica.schematic.ISchematicRegion;
import fi.dy.masa.litematica.schematic.SchematicType;
import fi.dy.masa.malilib.gui.BaseScreen;

/**
 * Tiered owner of off-thread schematic loads, tessellated {@link PreviewRenderer}s, and cached
 * 2D entry preview textures.
 *
 * <ul>
 *   <li>Heavy 3D resources ({@code SCHEMATICS}, {@code RENDERERS}, scratch FBO) are tightly
 *       LRU-bounded and released after an idle grace period when no screen is open.</li>
 *   <li>Lightweight 2D entry textures ({@code SMALL_PREVIEWS}), embedded 2D thumbnails
 *       ({@link SchematicThumbnailCache}), and directory first-file lookups survive menu
 *       closes/reopens and validate file revisions asynchronously off the render thread.</li>
 * </ul>
 */
public final class PreviewCache
{
    private static final int MAX_SMALL_PREVIEWS = 256;
    private static final int MAX_SKIPPED_PREVIEWS = 512;
    private static final int MAX_DIRECTORY_PREVIEWS = 256;
    private static final int MAX_CACHED_SCHEMATICS = 16;
    private static final int MAX_CACHED_RENDERERS = 8;
    private static final int MAX_ENTRY_SCHEMATICS = 8;
    private static final int MAX_ENTRY_RENDERERS = 4;
    private static final int SMALL_PREVIEW_SIZE_PX = 192;
    private static final int MAX_DISK_UPLOADS_PER_WINDOW = 4;
    private static final long DISK_UPLOAD_WINDOW_NANOS = TimeUnit.MILLISECONDS.toNanos(8);

    private static final long IDLE_CLOSE_DELAY_NANOS = TimeUnit.SECONDS.toNanos(20);
    private static final long STALE_INFLIGHT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long BASE_RECHECK_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(3);
    private static final long RECHECK_JITTER_NANOS = TimeUnit.SECONDS.toNanos(2);

    // Rolling nanosecond token bucket shared across all active tessellations so no frame stalls.
    private static final long TESSELLATE_BUCKET_CAPACITY_NANOS = 4_000_000L; // 4 ms max burst
    private static final long TESSELLATE_BUCKET_MIN_DEBT_NANOS = -4_000_000L;
    private static final long ENTRY_TESSELLATE_MAX_NANOS = 2_000_000L;
    private static final long ENTRY_TESSELLATE_MIN_REMAINING_NANOS = 1_000_000L;
    private static final long CAPTURE_COOLDOWN_NANOS = TimeUnit.MILLISECONDS.toNanos(25);

    private static final AtomicInteger ENTRY_THREAD_ID = new AtomicInteger(1);

    /** Dedicated single thread for user-selected side-panel / fullscreen schematics. */
    private static final ThreadPoolExecutor PRIORITY_LOADER = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-PriorityLoader");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    /** Background pool for browser 3D entry previews so they never block the selected preview. */
    private static final ThreadPoolExecutor ENTRY_LOADER = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(128), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-EntryLoader-" + ENTRY_THREAD_ID.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    /** Lightweight background I/O thread for directory scans and file revision stat checks. */
    private static final ThreadPoolExecutor IO_EXECUTOR = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(256), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-IO");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    private static final Map<Path, CachedSchematic> SCHEMATICS = new LinkedHashMap<>(16, 0.75f, true);
    private static final Map<Path, PreviewRenderer> RENDERERS = new LinkedHashMap<>(16, 0.75f, true);

    private static final Map<Path, EntryLoad> ENTRY_SCHEMATICS = new LinkedHashMap<>(32, 0.75f, true);
    private static final Map<Path, EntryRenderer> ENTRY_RENDERERS = new LinkedHashMap<>(8, 0.75f, true);
    private static final Map<Path, SmallPreview> SMALL_PREVIEWS = new LinkedHashMap<>(64, 0.75f, true);
    private static final Map<Path, SkippedPreview> SMALL_PREVIEW_SKIPPED = new LinkedHashMap<>(64, 0.75f, true);
    private static final Map<Path, DiskLoad> SMALL_PREVIEW_DISK_LOADS = new LinkedHashMap<>(32, 0.75f, true);

    // Directory -> its first schematic file; updated asynchronously off the render thread.
    private static final Map<Path, DirectoryPreview> FIRST_SCHEMATICS = new ConcurrentHashMap<>();

    private static final IntBuffer SMALL_CAPTURE_VIEWPORT = BufferUtils.createIntBuffer(16);
    private static final IntBuffer SMALL_CAPTURE_SCISSOR = BufferUtils.createIntBuffer(16);

    @Nullable private static Framebuffer smallPreviewScratchFbo;
    @Nullable private static IntBuffer smallPreviewPixels;
    private static long tessellateBucketNanos = TESSELLATE_BUCKET_CAPACITY_NANOS;
    private static long lastBucketRefillNanos = System.nanoTime();
    private static long lastSmallCaptureNanos;
    private static long diskUploadWindowStartNanos;
    private static int diskUploadsInWindow;
    private static long lastScreenOpenNanos = System.nanoTime();
    private static boolean hadWorld;
    private static boolean resourceSignatureValid;
    private static long cachedResourceSignature;

    public enum SmallPreviewState
    {
        RENDERED,
        LOADING,
        UNAVAILABLE
    }

    private PreviewCache()
    {
    }

    /** Result of an off-thread schematic load + off-thread block count calculation. */
    public static final class LoadedSchematic
    {
        public static final LoadedSchematic INVALID = new LoadedSchematic(null, null, 0L, false);
        public static final LoadedSchematic TOO_LARGE = new LoadedSchematic(null, null, Long.MAX_VALUE, true);

        @Nullable public final ISchematic schematic;
        @Nullable public final BasicFileAttributes revision;
        public final long blockCount;
        public final boolean tooLarge;

        LoadedSchematic(@Nullable ISchematic schematic, @Nullable BasicFileAttributes revision, long blockCount, boolean tooLarge)
        {
            this.schematic = schematic;
            this.revision = revision;
            this.blockCount = blockCount;
            this.tooLarge = tooLarge;
        }
    }

    public static CompletableFuture<LoadedSchematic> getLoadedSchematic(Path file)
    {
        long now = System.nanoTime();
        CachedSchematic entry = SCHEMATICS.get(file);

        if (entry != null)
        {
            if (entry.stale)
            {
                removePriorityEntry(file);
                entry = null;
            }
            else
            {
                if (entry.future.isDone() && now - entry.lastStat >= entry.statIntervalNanos)
                {
                    scheduleSchematicRevisionCheck(file, entry, now);
                }

                return entry.future;
            }
        }

        CachedSchematic created = createPriorityLoad(file, now);

        if (created == null)
        {
            return new CompletableFuture<>();
        }

        SCHEMATICS.put(file, created);
        evictSchematicOverflow();
        return created.future;
    }

    public static CompletableFuture<ISchematic> getSchematic(Path file)
    {
        return getLoadedSchematic(file).thenApply(loaded -> loaded != null ? loaded.schematic : null);
    }

    /**
     * Returns an already-loaded {@link ISchematic} from memory if its disk revision still matches,
     * avoiding redundant synchronous disk parses when Litematica rebuilds its info panel cache.
     */
    @Nullable
    public static ISchematic getFreshCachedSchematic(Path file)
    {
        CachedSchematic entry = SCHEMATICS.get(file);

        if (entry != null)
        {
            if (entry.stale)
            {
                removePriorityEntry(file);
            }
            else if (entry.future.isDone())
            {
                LoadedSchematic loaded = null;

                try
                {
                    loaded = entry.future.getNow(null);
                }
                catch (RuntimeException ignored)
                {
                }

                if (loaded != null && loaded.schematic != null)
                {
                    BasicFileAttributes expected = entry.expectedRevision != null ? entry.expectedRevision : loaded.revision;

                    if (SchematicFileRevision.matches(file, expected))
                    {
                        return loaded.schematic;
                    }

                    removePriorityEntry(file);
                }
            }
        }

        EntryLoad entryLoad = ENTRY_SCHEMATICS.get(file);

        if (entryLoad != null && entryLoad.future.isDone())
        {
            LoadedSchematic loaded = null;

            try
            {
                loaded = entryLoad.future.getNow(null);
            }
            catch (RuntimeException ignored)
            {
            }

            if (loaded != null && loaded.schematic != null && SchematicFileRevision.matches(file, loaded.revision))
            {
                return loaded.schematic;
            }
        }

        return null;
    }

    /**
     * Litematica's information widget has already parsed this file on selection. Warm its
     * per-container block count off-thread instead of blocking the render thread.
     */
    public static void useLoadedSchematic(Path file, ISchematic schematic)
    {
        BasicFileAttributes incomingRevision = SchematicFileRevision.get(schematic);
        CachedSchematic previous = SCHEMATICS.get(file);

        if (previous != null && previous.stale == false)
        {
            if (previous.future.isDone() == false)
            {
                if (previous.sourceSchematic == schematic || incomingRevision == null)
                {
                    return;
                }
            }
            else
            {
                LoadedSchematic cached = previous.future.getNow(null);

                if (cached != null && cached.schematic != null &&
                    (cached.schematic == schematic ||
                     (incomingRevision != null && SchematicFileRevision.sameRevision(cached.revision, incomingRevision))))
                {
                    return;
                }
            }
        }

        if (previous != null)
        {
            removePriorityEntry(file);
        }

        long now = System.nanoTime();
        CompletableFuture<LoadedSchematic> future = new CompletableFuture<>();
        Runnable task = () -> {
            if (future.isCancelled())
            {
                return;
            }

            try
            {
                BasicFileAttributes diskRevision = SchematicFileRevision.read(file);

                if (incomingRevision != null && SchematicFileRevision.sameRevision(incomingRevision, diskRevision))
                {
                    long count = getBlockCount(schematic);
                    future.complete(new LoadedSchematic(schematic, incomingRevision, count, false));
                }
                else
                {
                    future.complete(loadSchematicBlocking(file, false, future::isCancelled));
                }
            }
            catch (Throwable t)
            {
                future.complete(LoadedSchematic.INVALID);
            }
        };
        future.whenComplete((loaded, error) -> PRIORITY_LOADER.remove(task));

        try
        {
            PRIORITY_LOADER.execute(task);
        }
        catch (RejectedExecutionException e)
        {
            return;
        }

        SCHEMATICS.put(file, new CachedSchematic(future, now, file, schematic));
        evictSchematicOverflow();
    }

    @Nullable
    private static CachedSchematic createPriorityLoad(Path file, long now)
    {
        CompletableFuture<LoadedSchematic> future = new CompletableFuture<>();
        Runnable task = () -> {
            if (future.isCancelled())
            {
                return;
            }

            try
            {
                future.complete(loadSchematicBlocking(file, false, future::isCancelled));
            }
            catch (Throwable t)
            {
                future.complete(LoadedSchematic.INVALID);
            }
        };
        future.whenComplete((loaded, error) -> PRIORITY_LOADER.remove(task));

        try
        {
            PRIORITY_LOADER.execute(task);
        }
        catch (RejectedExecutionException e)
        {
            return null;
        }

        return new CachedSchematic(future, now, file, null);
    }

    private static LoadedSchematic loadSchematicBlocking(Path file, boolean enforceEntryLimits, java.util.function.BooleanSupplier cancelled)
    {
        BasicFileAttributes revision = SchematicFileRevision.read(file);

        if (revision == null || cancelled.getAsBoolean())
        {
            return LoadedSchematic.INVALID;
        }

        long maxVolume = enforceEntryLimits ? Configs.Preview.PREVIEW_MAX_VOLUME.getIntegerValue() : -1L;
        CheckedNbtReader.ReadResult nbtResult = CheckedNbtReader.read(file, maxVolume, cancelled);

        if (nbtResult.tooLarge)
        {
            return new LoadedSchematic(null, revision, Long.MAX_VALUE, true);
        }

        if (nbtResult.root == null || cancelled.getAsBoolean())
        {
            return new LoadedSchematic(null, revision, 0L, false);
        }

        ISchematic schematic = SchematicType.tryCreateSchematicFrom(file, nbtResult.root);

        if (schematic == null || cancelled.getAsBoolean())
        {
            return new LoadedSchematic(null, revision, 0L, false);
        }

        if (SchematicFileRevision.matches(file, revision))
        {
            SchematicFileRevision.remember(schematic, revision);
        }

        if (enforceEntryLimits && exceedsEntryVolume(schematic))
        {
            return new LoadedSchematic(null, revision, Long.MAX_VALUE, true);
        }

        long count = getBlockCount(schematic);

        if (enforceEntryLimits && count > Configs.Preview.PREVIEW_MAX_BLOCKS.getIntegerValue())
        {
            return new LoadedSchematic(null, revision, count, true);
        }

        BasicFileAttributes effectiveRevision = SchematicFileRevision.get(schematic);
        return new LoadedSchematic(schematic, effectiveRevision != null ? effectiveRevision : revision, count, false);
    }

    public static PreviewRenderer getRenderer(Path file, ISchematic schematic)
    {
        PreviewRenderer renderer = RENDERERS.get(file);

        if (renderer == null)
        {
            renderer = new PreviewRenderer();
            renderer.setup(schematic, true);
            RENDERERS.put(file, renderer);
            evictRendererOverflow();
        }

        return renderer;
    }

    /** Advances a side-panel / fullscreen renderer within the shared per-frame time budget. */
    public static boolean tickPriorityRenderer(PreviewRenderer renderer)
    {
        if (renderer.isTessellationDone())
        {
            return true;
        }

        refillTessellationBucket();
        long budget = Math.max(1_000_000L, tessellateBucketNanos);
        long start = System.nanoTime();
        boolean done = renderer.tick(budget);
        long after = System.nanoTime();
        consumeTessellationBudget(after - start, after);
        return done;
    }

    private static void refillTessellationBucket()
    {
        long now = System.nanoTime();
        long elapsed = now - lastBucketRefillNanos;

        if (elapsed > 0L)
        {
            lastBucketRefillNanos = now;
            // Refill at 25% of elapsed idle wall-clock time so tessellation stays smooth at any FPS.
            long refill = Math.min(TESSELLATE_BUCKET_CAPACITY_NANOS, elapsed / 4L);
            tessellateBucketNanos = Math.min(TESSELLATE_BUCKET_CAPACITY_NANOS, tessellateBucketNanos + refill);
        }
    }

    private static void consumeTessellationBudget(long spentNanos, long afterNanos)
    {
        tessellateBucketNanos = Math.max(TESSELLATE_BUCKET_MIN_DEBT_NANOS,
                tessellateBucketNanos - Math.max(0L, spentNanos));

        // Advance the refill watermark past the work we just executed so stall time inside
        // tessellation, VBO upload, or FBO capture is never credited back mid-frame.
        if (afterNanos > lastBucketRefillNanos)
        {
            lastBucketRefillNanos = afterNanos;
        }
    }

    /**
     * Draws a cached canonical-square 2D texture rendered from the 3D schematic (backed by the
     * on-disk PNG cache). Returns {@link SmallPreviewState#RENDERED} when drawn,
     * {@link SmallPreviewState#LOADING} while async disk/3D work is in flight, or
     * {@link SmallPreviewState#UNAVAILABLE} when the schematic exceeds entry limits or is invalid.
     */
    public static SmallPreviewState renderSmallPreview(Path file, int x, int y, int width, int height, float z)
    {
        if (width <= 0 || height <= 0 || OpenGlHelper.isFramebufferEnabled() == false)
        {
            return SmallPreviewState.UNAVAILABLE;
        }

        long renderSig = smallPreviewRenderSignature();
        long limitSig = smallPreviewLimitSignature();
        long resourceSig = getResourceSignature();
        long now = System.nanoTime();

        SmallPreview preview = SMALL_PREVIEWS.get(file);

        if (preview != null)
        {
            if (preview.stale)
            {
                removeSmallPreview(file);
                preview = null;
            }
            else
            {
                if (now - preview.lastStat >= preview.statIntervalNanos)
                {
                    scheduleSmallPreviewRevisionCheck(file, preview, now);
                }

                if (preview.textureId != 0 &&
                    preview.renderSignature == renderSig &&
                    preview.resourceSignature == resourceSig)
                {
                    PreviewRenderUtils.blitTopOriginFitted(preview.textureId, preview.texWidth, preview.texHeight,
                            x, y, width, height, z);
                    return SmallPreviewState.RENDERED;
                }
            }
        }

        SkippedPreview skipped = SMALL_PREVIEW_SKIPPED.get(file);

        if (skipped != null)
        {
            if (skipped.stale)
            {
                SMALL_PREVIEW_SKIPPED.remove(file);
                skipped = null;
            }
            else
            {
                if (now - skipped.lastStat >= skipped.statIntervalNanos)
                {
                    scheduleSkippedRevisionCheck(file, skipped, now);
                }

                if (skipped.limitSignature == limitSig)
                {
                    return SmallPreviewState.UNAVAILABLE;
                }

                SMALL_PREVIEW_SKIPPED.remove(file);
                skipped = null;
            }
        }

        // Step 1: check persistent on-disk PNG cache before parsing/tessellating the schematic.
        DiskLoad diskLoad = SMALL_PREVIEW_DISK_LOADS.get(file);

        if (diskLoad != null && (diskLoad.renderSignature != renderSig || diskLoad.resourceSignature != resourceSig))
        {
            diskLoad.future.cancel(false);
            SMALL_PREVIEW_DISK_LOADS.remove(file);
            diskLoad = null;
        }

        if (diskLoad == null)
        {
            CompletableFuture<SmallPreviewDiskCache.DiskLoadResult> diskFuture =
                    SmallPreviewDiskCache.loadAsync(file, renderSig, resourceSig);

            if (diskFuture == null)
            {
                return blitExistingOrLoading(preview, x, y, width, height, z);
            }

            diskLoad = new DiskLoad(diskFuture, renderSig, resourceSig, now);
            SMALL_PREVIEW_DISK_LOADS.put(file, diskLoad);
            pruneStaleDiskLoads(now);
            return blitExistingOrLoading(preview, x, y, width, height, z);
        }

        diskLoad.lastTouchedNanos = now;

        if (diskLoad.missed == false)
        {
            if (diskLoad.future.isDone() == false)
            {
                return blitExistingOrLoading(preview, x, y, width, height, z);
            }

            SmallPreviewDiskCache.DiskLoadResult diskResult = SmallPreviewDiskCache.DiskLoadResult.MISS;

            try
            {
                diskResult = diskLoad.future.getNow(SmallPreviewDiskCache.DiskLoadResult.MISS);
            }
            catch (RuntimeException ignored)
            {
            }

            if (diskResult != null && diskResult.image != null)
            {
                if (tryAcquireDiskUploadSlot() == false)
                {
                    return blitExistingOrLoading(preview, x, y, width, height, z);
                }

                SmallPreview target = preview != null ? preview : createSmallPreview(file, now);
                uploadSmallPreviewImage(target, diskResult.image);
                target.revision = diskResult.revision;
                target.renderSignature = renderSig;
                target.resourceSignature = resourceSig;
                target.lastStat = now;
                target.stale = false;
                SMALL_PREVIEW_DISK_LOADS.remove(file);

                if (target.textureId != 0)
                {
                    PreviewRenderUtils.blitTopOriginFitted(target.textureId, target.texWidth, target.texHeight,
                            x, y, width, height, z);
                    return SmallPreviewState.RENDERED;
                }
            }

            diskLoad.missed = true;
        }

        // Step 2: disk cache miss — parse off-thread, tessellate incrementally, capture, and persist to disk.
        CompletableFuture<LoadedSchematic> future = getEntrySchematic(file, now);

        if (future == null || future.isDone() == false)
        {
            return blitExistingOrLoading(preview, x, y, width, height, z);
        }

        LoadedSchematic loaded = LoadedSchematic.INVALID;

        try
        {
            loaded = future.getNow(LoadedSchematic.INVALID);
        }
        catch (RuntimeException ignored)
        {
        }

        if (loaded == null || loaded.schematic == null)
        {
            recordSkippedPreview(file, loaded != null ? loaded.revision : null, limitSig, now);
            SMALL_PREVIEW_DISK_LOADS.remove(file);
            releaseEntryWork(file);
            return SmallPreviewState.UNAVAILABLE;
        }

        if (exceedsEntryVolume(loaded.schematic) ||
            loaded.blockCount > Configs.Preview.PREVIEW_MAX_BLOCKS.getIntegerValue())
        {
            recordSkippedPreview(file, loaded.revision, limitSig, now);
            SMALL_PREVIEW_DISK_LOADS.remove(file);
            releaseEntryWork(file);
            return SmallPreviewState.UNAVAILABLE;
        }

        PreviewRenderer renderer = getEntryRenderer(file, loaded.schematic, now);

        if (renderer == null)
        {
            return blitExistingOrLoading(preview, x, y, width, height, z);
        }

        if (renderer.isTessellationDone() == false)
        {
            refillTessellationBucket();

            if (tessellateBucketNanos >= ENTRY_TESSELLATE_MIN_REMAINING_NANOS)
            {
                long budget = Math.min(ENTRY_TESSELLATE_MAX_NANOS, tessellateBucketNanos);
                long start = System.nanoTime();
                renderer.tick(budget);
                long after = System.nanoTime();
                consumeTessellationBudget(after - start, after);
            }

            // Defer FBO capture to a subsequent frame even if tessellation just finished,
            // so upload and GPU capture never stack into the same frame.
            return blitExistingOrLoading(preview, x, y, width, height, z);
        }

        // Throttle GPU scratch captures and skip when the frame budget is in debt from an earlier stall.
        refillTessellationBucket();

        if (now - lastSmallCaptureNanos < CAPTURE_COOLDOWN_NANOS || tessellateBucketNanos < 0L)
        {
            return blitExistingOrLoading(preview, x, y, width, height, z);
        }

        long captureStart = System.nanoTime();
        BufferedImage captured = captureSmallPreviewImage(renderer);
        long afterCapture = System.nanoTime();
        lastSmallCaptureNanos = afterCapture;
        consumeTessellationBudget(afterCapture - captureStart, afterCapture);

        SMALL_PREVIEW_DISK_LOADS.remove(file);
        // Free heavy VBOs and ISchematic immediately once the 2D entry image is captured.
        releaseEntryWork(file);

        if (captured == null)
        {
            return SmallPreviewState.UNAVAILABLE;
        }

        SmallPreview target = preview != null ? preview : createSmallPreview(file, now);
        uploadSmallPreviewImage(target, captured);
        target.revision = loaded.revision;
        target.renderSignature = renderSig;
        target.resourceSignature = resourceSig;
        target.lastStat = now;
        target.stale = false;

        SmallPreviewDiskCache.saveAsync(file, captured, loaded.revision, renderSig, resourceSig);

        if (target.textureId != 0)
        {
            PreviewRenderUtils.blitTopOriginFitted(target.textureId, target.texWidth, target.texHeight,
                    x, y, width, height, z);
            return SmallPreviewState.RENDERED;
        }

        return SmallPreviewState.UNAVAILABLE;
    }

    private static SmallPreviewState blitExistingOrLoading(@Nullable SmallPreview preview, int x, int y, int width, int height, float z)
    {
        if (preview != null && preview.textureId != 0)
        {
            PreviewRenderUtils.blitTopOriginFitted(preview.textureId, preview.texWidth, preview.texHeight,
                    x, y, width, height, z);
            return SmallPreviewState.RENDERED;
        }

        return SmallPreviewState.LOADING;
    }

    private static boolean tryAcquireDiskUploadSlot()
    {
        long now = System.nanoTime();

        if (now - diskUploadWindowStartNanos >= DISK_UPLOAD_WINDOW_NANOS)
        {
            diskUploadWindowStartNanos = now;
            diskUploadsInWindow = 0;
        }

        if (diskUploadsInWindow >= MAX_DISK_UPLOADS_PER_WINDOW)
        {
            return false;
        }

        ++diskUploadsInWindow;
        return true;
    }

    private static void uploadSmallPreviewImage(SmallPreview target, BufferedImage image)
    {
        if (target.textureId == 0)
        {
            target.textureId = TextureUtil.glGenTextures();
        }

        TextureUtil.uploadTextureImageAllocate(target.textureId, image, false, true);
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.bindTexture(target.textureId);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        target.texWidth = image.getWidth();
        target.texHeight = image.getHeight();
    }

    @Nullable
    private static BufferedImage captureSmallPreviewImage(PreviewRenderer renderer)
    {
        SMALL_CAPTURE_VIEWPORT.clear();
        SMALL_CAPTURE_SCISSOR.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, SMALL_CAPTURE_VIEWPORT);
        GL11.glGetInteger(GL11.GL_SCISSOR_BOX, SMALL_CAPTURE_SCISSOR);
        int vpX = SMALL_CAPTURE_VIEWPORT.get(0);
        int vpY = SMALL_CAPTURE_VIEWPORT.get(1);
        int vpW = SMALL_CAPTURE_VIEWPORT.get(2);
        int vpH = SMALL_CAPTURE_VIEWPORT.get(3);
        int scX = SMALL_CAPTURE_SCISSOR.get(0);
        int scY = SMALL_CAPTURE_SCISSOR.get(1);
        int scW = SMALL_CAPTURE_SCISSOR.get(2);
        int scH = SMALL_CAPTURE_SCISSOR.get(3);
        boolean scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int packAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int packRowLength = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int packSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int packSkipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);

        try
        {
            Framebuffer scratch = getSmallPreviewScratchFbo();
            scratch.bindFramebuffer(true);

            Vec3d center = renderer.getCenter();
            double fov = Configs.Preview.PREVIEW_FOV.getDoubleValue();
            renderer.draw(SMALL_PREVIEW_SIZE_PX, SMALL_PREVIEW_SIZE_PX, fov,
                    (float) Configs.Preview.PREVIEW_ROTATION_Y.getDoubleValue(),
                    (float) Configs.Preview.PREVIEW_ROTATION_X.getDoubleValue(),
                    renderer.getDefaultDistance(fov, 1.0),
                    center.x, center.y, center.z,
                    Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue(), true);

            GlStateManager.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GlStateManager.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
            GlStateManager.bindTexture(scratch.framebufferTexture);

            int pixelCount = SMALL_PREVIEW_SIZE_PX * SMALL_PREVIEW_SIZE_PX;

            if (smallPreviewPixels == null || smallPreviewPixels.capacity() < pixelCount)
            {
                smallPreviewPixels = BufferUtils.createIntBuffer(pixelCount);
            }

            smallPreviewPixels.clear();
            GlStateManager.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL12.GL_BGRA,
                    GL12.GL_UNSIGNED_INT_8_8_8_8_REV, smallPreviewPixels);

            BufferedImage image = new BufferedImage(SMALL_PREVIEW_SIZE_PX, SMALL_PREVIEW_SIZE_PX, BufferedImage.TYPE_INT_ARGB);
            int[] dstPixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();

            for (int row = 0; row < SMALL_PREVIEW_SIZE_PX; ++row)
            {
                int srcRowBase = (SMALL_PREVIEW_SIZE_PX - 1 - row) * SMALL_PREVIEW_SIZE_PX;
                int dstRowBase = row * SMALL_PREVIEW_SIZE_PX;

                for (int col = 0; col < SMALL_PREVIEW_SIZE_PX; ++col)
                {
                    int p = smallPreviewPixels.get(srcRowBase + col);
                    int a = (p >>> 24) & 0xFF;

                    if (a == 0)
                    {
                        dstPixels[dstRowBase + col] = 0;
                    }
                    else if (a == 255)
                    {
                        dstPixels[dstRowBase + col] = p;
                    }
                    else
                    {
                        int r = Math.min(255, (((p >>> 16) & 0xFF) * 255 + (a >> 1)) / a);
                        int g = Math.min(255, (((p >>> 8) & 0xFF) * 255 + (a >> 1)) / a);
                        int b = Math.min(255, ((p & 0xFF) * 255 + (a >> 1)) / a);
                        dstPixels[dstRowBase + col] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                }
            }

            return image;
        }
        finally
        {
            GlStateManager.glPixelStorei(GL11.GL_PACK_ALIGNMENT, packAlignment);
            GlStateManager.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, packRowLength);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, packSkipRows);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, packSkipPixels);
            Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(true);
            GL11.glViewport(vpX, vpY, vpW, vpH);
            GL11.glScissor(scX, scY, scW, scH);

            if (scissorEnabled)
            {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
            else
            {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
        }
    }

    private static Framebuffer getSmallPreviewScratchFbo()
    {
        if (smallPreviewScratchFbo == null)
        {
            smallPreviewScratchFbo = new Framebuffer(SMALL_PREVIEW_SIZE_PX, SMALL_PREVIEW_SIZE_PX, true);
            smallPreviewScratchFbo.setFramebufferFilter(GL11.GL_NEAREST);
        }

        return smallPreviewScratchFbo;
    }

    @Nullable
    private static CompletableFuture<LoadedSchematic> getEntrySchematic(Path file, long now)
    {
        // Reuse an already-loaded interactive schematic if available.
        CachedSchematic interactive = SCHEMATICS.get(file);

        if (interactive != null && interactive.stale == false && interactive.future.isDone())
        {
            LoadedSchematic loaded = interactive.future.getNow(null);

            if (loaded != null && loaded.schematic != null)
            {
                return interactive.future;
            }
        }

        EntryLoad existing = ENTRY_SCHEMATICS.get(file);

        if (existing != null)
        {
            existing.lastTouchedNanos = now;
            return existing.future;
        }

        if (ENTRY_SCHEMATICS.size() >= MAX_ENTRY_SCHEMATICS)
        {
            pruneStaleEntrySchematics(now);

            if (ENTRY_SCHEMATICS.size() >= MAX_ENTRY_SCHEMATICS)
            {
                // Keep active visible tiles progressing instead of cancelling each other.
                return null;
            }
        }

        CompletableFuture<LoadedSchematic> future = new CompletableFuture<>();
        Runnable task = () -> {
            if (future.isCancelled())
            {
                return;
            }

            try
            {
                future.complete(loadSchematicBlocking(file, true, future::isCancelled));
            }
            catch (Throwable t)
            {
                future.complete(LoadedSchematic.INVALID);
            }
        };
        future.whenComplete((loaded, error) -> ENTRY_LOADER.remove(task));

        try
        {
            ENTRY_LOADER.execute(task);
        }
        catch (RejectedExecutionException e)
        {
            // Pool saturated during rapid scroll; retry on a later frame without crashing.
            return null;
        }

        ENTRY_SCHEMATICS.put(file, new EntryLoad(future, now));
        return future;
    }

    @Nullable
    private static PreviewRenderer getEntryRenderer(Path file, ISchematic schematic, long now)
    {
        // If an interactive renderer already exists, reuse it directly.
        PreviewRenderer interactive = RENDERERS.get(file);

        if (interactive != null)
        {
            return interactive;
        }

        EntryRenderer existing = ENTRY_RENDERERS.get(file);

        if (existing != null)
        {
            existing.lastTouchedNanos = now;
            return existing.renderer;
        }

        if (ENTRY_RENDERERS.size() >= MAX_ENTRY_RENDERERS)
        {
            pruneStaleEntryRenderers(now);

            if (ENTRY_RENDERERS.size() >= MAX_ENTRY_RENDERERS)
            {
                // Let the current active entry renderers finish and capture before starting more.
                return null;
            }
        }

        PreviewRenderer renderer = new PreviewRenderer();
        renderer.setup(schematic, false);
        ENTRY_RENDERERS.put(file, new EntryRenderer(renderer, now));
        return renderer;
    }

    private static void releaseEntryWork(Path file)
    {
        EntryLoad entryLoad = ENTRY_SCHEMATICS.remove(file);

        if (entryLoad != null)
        {
            entryLoad.future.cancel(false);
        }

        EntryRenderer entryRenderer = ENTRY_RENDERERS.remove(file);

        if (entryRenderer != null)
        {
            entryRenderer.renderer.close();
        }
    }

    private static SmallPreview createSmallPreview(Path file, long now)
    {
        SmallPreview preview = new SmallPreview(file, now);
        SMALL_PREVIEWS.put(file, preview);
        evictSmallPreviewOverflow();
        return preview;
    }

    private static void recordSkippedPreview(Path file, @Nullable BasicFileAttributes revision, long limitSig, long now)
    {
        SMALL_PREVIEW_SKIPPED.put(file, new SkippedPreview(file, revision, limitSig, now));

        while (SMALL_PREVIEW_SKIPPED.size() > MAX_SKIPPED_PREVIEWS)
        {
            Iterator<Path> iterator = SMALL_PREVIEW_SKIPPED.keySet().iterator();
            iterator.next();
            iterator.remove();
        }
    }

    private static long smallPreviewRenderSignature()
    {
        long hash = SMALL_PREVIEW_SIZE_PX;
        hash = 31L * hash + Double.doubleToLongBits(Configs.Preview.PREVIEW_FOV.getDoubleValue());
        hash = 31L * hash + Double.doubleToLongBits(Configs.Preview.PREVIEW_ROTATION_Y.getDoubleValue());
        hash = 31L * hash + Double.doubleToLongBits(Configs.Preview.PREVIEW_ROTATION_X.getDoubleValue());
        return 31L * hash + (Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue() ? 1L : 0L);
    }

    private static long smallPreviewLimitSignature()
    {
        long hash = Configs.Preview.PREVIEW_MAX_VOLUME.getIntegerValue();
        return 31L * hash + Configs.Preview.PREVIEW_MAX_BLOCKS.getIntegerValue();
    }

    private static long getResourceSignature()
    {
        if (resourceSignatureValid == false)
        {
            cachedResourceSignature = computeResourceSignature();
            resourceSignatureValid = true;
        }

        return cachedResourceSignature;
    }

    private static long computeResourceSignature()
    {
        Minecraft mc = Minecraft.getMinecraft();
        long hash = 17L;
        List<String> packs = mc.gameSettings != null ? mc.gameSettings.resourcePacks : null;
        File packDir = mc.getResourcePackRepository() != null
                ? mc.getResourcePackRepository().getDirResourcepacks()
                : null;

        if (packs != null)
        {
            for (String pack : packs)
            {
                hash = 31L * hash + pack.hashCode();

                if (packDir != null)
                {
                    File packFile = new File(packDir, pack);
                    hash = 31L * hash + packFile.lastModified();
                }
            }
        }

        return hash;
    }

    private static void scheduleSchematicRevisionCheck(Path file, CachedSchematic entry, long now)
    {
        if (entry.checking.compareAndSet(false, true) == false)
        {
            return;
        }

        entry.lastStat = now;
        BasicFileAttributes expected = entry.expectedRevision;

        if (expected == null)
        {
            LoadedSchematic loaded = entry.future.getNow(null);
            expected = loaded != null ? loaded.revision : null;
            entry.expectedRevision = expected;
        }

        final BasicFileAttributes expectedRev = expected;

        try
        {
            IO_EXECUTOR.execute(() -> {
                try
                {
                    BasicFileAttributes current = SchematicFileRevision.read(file);

                    if (SchematicFileRevision.sameRevision(expectedRev, current) == false)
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

    private static void scheduleSmallPreviewRevisionCheck(Path file, SmallPreview preview, long now)
    {
        if (preview.checking.compareAndSet(false, true) == false)
        {
            return;
        }

        preview.lastStat = now;
        final BasicFileAttributes expected = preview.revision;

        try
        {
            IO_EXECUTOR.execute(() -> {
                try
                {
                    BasicFileAttributes current = SchematicFileRevision.read(file);

                    if (SchematicFileRevision.sameRevision(expected, current) == false)
                    {
                        preview.stale = true;
                    }
                }
                finally
                {
                    preview.checking.set(false);
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            preview.checking.set(false);
        }
    }

    private static void scheduleSkippedRevisionCheck(Path file, SkippedPreview skipped, long now)
    {
        if (skipped.checking.compareAndSet(false, true) == false)
        {
            return;
        }

        skipped.lastStat = now;
        final BasicFileAttributes expected = skipped.revision;

        try
        {
            IO_EXECUTOR.execute(() -> {
                try
                {
                    BasicFileAttributes current = SchematicFileRevision.read(file);

                    if (SchematicFileRevision.sameRevision(expected, current) == false)
                    {
                        skipped.stale = true;
                    }
                }
                finally
                {
                    skipped.checking.set(false);
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            skipped.checking.set(false);
        }
    }

    private static void pruneStaleDiskLoads(long now)
    {
        if (SMALL_PREVIEW_DISK_LOADS.size() <= 32)
        {
            return;
        }

        Iterator<Map.Entry<Path, DiskLoad>> iterator = SMALL_PREVIEW_DISK_LOADS.entrySet().iterator();

        while (iterator.hasNext())
        {
            Map.Entry<Path, DiskLoad> entry = iterator.next();

            if (now - entry.getValue().lastTouchedNanos >= STALE_INFLIGHT_NANOS)
            {
                entry.getValue().future.cancel(false);
                iterator.remove();
            }
        }
    }

    private static void evictSchematicOverflow()
    {
        while (SCHEMATICS.size() > MAX_CACHED_SCHEMATICS)
        {
            Path oldest = SCHEMATICS.keySet().iterator().next();
            removePriorityEntry(oldest);
        }
    }

    private static void evictRendererOverflow()
    {
        while (RENDERERS.size() > MAX_CACHED_RENDERERS)
        {
            Iterator<PreviewRenderer> iterator = RENDERERS.values().iterator();
            iterator.next().close();
            iterator.remove();
        }
    }

    private static void pruneStaleEntrySchematics(long now)
    {
        Iterator<Map.Entry<Path, EntryLoad>> iterator = ENTRY_SCHEMATICS.entrySet().iterator();

        while (iterator.hasNext())
        {
            Map.Entry<Path, EntryLoad> entry = iterator.next();

            if (now - entry.getValue().lastTouchedNanos >= STALE_INFLIGHT_NANOS)
            {
                Path path = entry.getKey();
                entry.getValue().future.cancel(false);
                iterator.remove();
                EntryRenderer renderer = ENTRY_RENDERERS.remove(path);

                if (renderer != null)
                {
                    renderer.renderer.close();
                }
            }
        }
    }

    private static void pruneStaleEntryRenderers(long now)
    {
        Iterator<Map.Entry<Path, EntryRenderer>> iterator = ENTRY_RENDERERS.entrySet().iterator();

        while (iterator.hasNext())
        {
            Map.Entry<Path, EntryRenderer> entry = iterator.next();

            if (now - entry.getValue().lastTouchedNanos >= STALE_INFLIGHT_NANOS)
            {
                entry.getValue().renderer.close();
                iterator.remove();
            }
        }
    }

    private static void evictSmallPreviewOverflow()
    {
        while (SMALL_PREVIEWS.size() > MAX_SMALL_PREVIEWS)
        {
            Iterator<SmallPreview> iterator = SMALL_PREVIEWS.values().iterator();
            iterator.next().close();
            iterator.remove();
        }
    }

    private static void removePriorityEntry(Path file)
    {
        CachedSchematic removed = SCHEMATICS.remove(file);

        if (removed != null)
        {
            removed.future.cancel(false);
        }

        PreviewRenderer renderer = RENDERERS.remove(file);

        if (renderer != null)
        {
            renderer.close();
        }
    }

    private static void removeSmallPreview(Path file)
    {
        SmallPreview preview = SMALL_PREVIEWS.remove(file);

        if (preview != null)
        {
            preview.close();
        }

        SMALL_PREVIEW_SKIPPED.remove(file);
        DiskLoad diskLoad = SMALL_PREVIEW_DISK_LOADS.remove(file);

        if (diskLoad != null)
        {
            diskLoad.future.cancel(false);
        }

        releaseEntryWork(file);
    }

    private static long computeStatInterval(Path path)
    {
        long jitter = (path.hashCode() & 0x7FFFFFFFL) % RECHECK_JITTER_NANOS;
        return BASE_RECHECK_INTERVAL_NANOS + jitter;
    }

    private static final class EntryLoad
    {
        private final CompletableFuture<LoadedSchematic> future;
        private long lastTouchedNanos;

        private EntryLoad(CompletableFuture<LoadedSchematic> future, long now)
        {
            this.future = future;
            this.lastTouchedNanos = now;
        }
    }

    private static final class EntryRenderer
    {
        private final PreviewRenderer renderer;
        private long lastTouchedNanos;

        private EntryRenderer(PreviewRenderer renderer, long now)
        {
            this.renderer = renderer;
            this.lastTouchedNanos = now;
        }
    }

    private static final class CachedSchematic
    {
        private final CompletableFuture<LoadedSchematic> future;
        private final long statIntervalNanos;
        @Nullable private final ISchematic sourceSchematic;
        private final AtomicBoolean checking = new AtomicBoolean();
        @Nullable private volatile BasicFileAttributes expectedRevision;
        private long lastStat;
        private volatile boolean stale;

        private CachedSchematic(CompletableFuture<LoadedSchematic> future, long now, Path path, @Nullable ISchematic sourceSchematic)
        {
            this.future = future;
            this.lastStat = now;
            this.statIntervalNanos = computeStatInterval(path);
            this.sourceSchematic = sourceSchematic;
        }
    }

    private static final class SmallPreview
    {
        private final long statIntervalNanos;
        private final AtomicBoolean checking = new AtomicBoolean();
        private int textureId;
        private int texWidth;
        private int texHeight;
        private long renderSignature;
        private long resourceSignature;
        @Nullable private BasicFileAttributes revision;
        private long lastStat;
        private volatile boolean stale;

        private SmallPreview(Path path, long now)
        {
            this.lastStat = now;
            this.statIntervalNanos = computeStatInterval(path);
        }

        private void close()
        {
            if (this.textureId != 0)
            {
                TextureUtil.deleteTexture(this.textureId);
                this.textureId = 0;
            }
        }
    }

    private static final class SkippedPreview
    {
        private final long statIntervalNanos;
        private final AtomicBoolean checking = new AtomicBoolean();
        private final long limitSignature;
        @Nullable private BasicFileAttributes revision;
        private long lastStat;
        private volatile boolean stale;

        private SkippedPreview(Path path, @Nullable BasicFileAttributes revision, long limitSignature, long now)
        {
            this.revision = revision;
            this.limitSignature = limitSignature;
            this.lastStat = now;
            this.statIntervalNanos = computeStatInterval(path);
        }
    }

    private static final class DiskLoad
    {
        private final CompletableFuture<SmallPreviewDiskCache.DiskLoadResult> future;
        private final long renderSignature;
        private final long resourceSignature;
        private long lastTouchedNanos;
        private boolean missed;

        private DiskLoad(CompletableFuture<SmallPreviewDiskCache.DiskLoadResult> future,
                         long renderSignature, long resourceSignature, long now)
        {
            this.future = future;
            this.renderSignature = renderSignature;
            this.resourceSignature = resourceSignature;
            this.lastTouchedNanos = now;
        }
    }

    /**
     * First regular file in {@code directory} (sorted by path) accepted by {@code filter}, or
     * {@code null}. Scans directories asynchronously off the render thread and returns the last
     * known file immediately so opening or scrolling the browser never blocks on disk I/O.
     */
    @Nullable
    public static Path getFirstSchematicIn(Path directory, Predicate<Path> filter)
    {
        long now = System.nanoTime();
        DirectoryPreview cached = FIRST_SCHEMATICS.get(directory);

        if (cached == null)
        {
            if (FIRST_SCHEMATICS.size() >= MAX_DIRECTORY_PREVIEWS)
            {
                pruneDirectoryPreviews();
            }

            cached = new DirectoryPreview(directory, filter);
            FIRST_SCHEMATICS.put(directory, cached);
        }

        boolean filterChanged = cached.filter != filter;
        boolean dueForRefresh = cached.needsRefresh || filterChanged ||
                (now - cached.checked >= cached.refreshIntervalNanos);

        if (dueForRefresh)
        {
            scheduleDirectoryScan(directory, cached, filter, now);
        }

        return filterChanged ? null : cached.file;
    }

    private static void pruneDirectoryPreviews()
    {
        Iterator<Path> iterator = FIRST_SCHEMATICS.keySet().iterator();
        int toDrop = Math.max(1, FIRST_SCHEMATICS.size() - MAX_DIRECTORY_PREVIEWS / 2);

        while (iterator.hasNext() && toDrop-- > 0)
        {
            iterator.next();
            iterator.remove();
        }
    }

    private static void scheduleDirectoryScan(Path directory, DirectoryPreview entry, Predicate<Path> filter, long now)
    {
        if (entry.scanning.compareAndSet(false, true) == false)
        {
            return;
        }

        entry.checked = now;
        entry.needsRefresh = false;

        try
        {
            IO_EXECUTOR.execute(() -> {
                try
                {
                    BasicFileAttributes revision = Files.readAttributes(directory, BasicFileAttributes.class);

                    if (revision.isDirectory() == false)
                    {
                        entry.filter = filter;
                        entry.revision = null;
                        entry.file = null;
                        return;
                    }

                    if (entry.filter == filter && SchematicFileRevision.sameRevision(entry.revision, revision))
                    {
                        return;
                    }

                    try (Stream<Path> stream = Files.list(directory))
                    {
                        Path file = stream.filter(Files::isRegularFile).filter(filter).min(Path::compareTo).orElse(null);
                        entry.filter = filter;
                        entry.revision = revision;
                        entry.file = file;
                    }
                }
                catch (IOException | java.io.UncheckedIOException e)
                {
                    entry.filter = filter;
                    entry.revision = null;
                    entry.file = null;
                }
                finally
                {
                    entry.scanning.set(false);
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            entry.needsRefresh = true;
            entry.scanning.set(false);
        }
    }

    private static final class DirectoryPreview
    {
        private final long refreshIntervalNanos;
        private final AtomicBoolean scanning = new AtomicBoolean();
        private volatile Predicate<Path> filter;
        @Nullable private volatile BasicFileAttributes revision;
        @Nullable private volatile Path file;
        private volatile long checked;
        private volatile boolean needsRefresh = true;

        private DirectoryPreview(Path directory, Predicate<Path> filter)
        {
            this.filter = filter;
            this.refreshIntervalNanos = computeStatInterval(directory);
        }
    }

    private static boolean exceedsEntryVolume(ISchematic schematic)
    {
        long remaining = Configs.Preview.PREVIEW_MAX_VOLUME.getIntegerValue();

        for (ISchematicRegion region : schematic.getRegions().values())
        {
            net.minecraft.util.math.Vec3i size = region.getBlockStateContainer().getSize();
            long layerSize = (long) size.getX() * size.getY();

            if (size.getZ() > 0 && layerSize > remaining / size.getZ())
            {
                return true;
            }

            remaining -= layerSize * size.getZ();
        }

        return false;
    }

    /** Non-air block count from the containers; the file's own {@code TotalBlocks} tag is untrusted. */
    public static long getBlockCount(ISchematic schematic)
    {
        long count = 0;

        for (ISchematicRegion region : schematic.getRegions().values())
        {
            count += region.getBlockStateContainer().getTotalBlockCount();
        }

        return count;
    }

    public static void tickClose()
    {
        Minecraft mc = Minecraft.getMinecraft();
        long now = System.nanoTime();
        boolean inWorld = mc.world != null;

        if (hadWorld && inWorld == false)
        {
            closeHeavyResources();
        }

        hadWorld = inWorld;

        if (isPreviewScreen(mc.currentScreen))
        {
            lastScreenOpenNanos = now;
            return;
        }

        if (hasHeavyResources() && now - lastScreenOpenNanos >= IDLE_CLOSE_DELAY_NANOS)
        {
            closeHeavyResources();
        }
    }

    private static boolean isPreviewScreen(@Nullable GuiScreen screen)
    {
        GuiScreen cur = screen;

        for (int depth = 0; cur != null && depth < 4; ++depth)
        {
            if (cur instanceof BaseSchematicBrowserScreen || cur instanceof PreviewFullscreenScreen)
            {
                return true;
            }

            if (cur instanceof BaseScreen)
            {
                cur = ((BaseScreen) cur).getParent();
            }
            else
            {
                return false;
            }
        }

        return false;
    }

    private static boolean hasHeavyResources()
    {
        return SCHEMATICS.isEmpty() == false || RENDERERS.isEmpty() == false ||
               ENTRY_SCHEMATICS.isEmpty() == false || ENTRY_RENDERERS.isEmpty() == false ||
               SMALL_PREVIEW_DISK_LOADS.isEmpty() == false ||
               smallPreviewScratchFbo != null || smallPreviewPixels != null;
    }

    /**
     * Cancels in-flight browser entry loads and closes in-progress entry renderers when the
     * browser screen closes, while keeping cached 2D entry textures and priority previews intact.
     */
    public static void cancelEntryWork()
    {
        for (EntryRenderer entry : ENTRY_RENDERERS.values())
        {
            entry.renderer.close();
        }
        ENTRY_RENDERERS.clear();

        ENTRY_SCHEMATICS.values().forEach(entry -> entry.future.cancel(false));
        ENTRY_SCHEMATICS.clear();

        SMALL_PREVIEW_DISK_LOADS.values().forEach(load -> load.future.cancel(false));
        SMALL_PREVIEW_DISK_LOADS.clear();
    }

    /** Frees heavy 3D VBOs, full schematics, and scratch FBOs while keeping lightweight 2D textures. */
    public static void closeHeavyResources()
    {
        for (PreviewRenderer renderer : RENDERERS.values())
        {
            renderer.close();
        }
        RENDERERS.clear();

        cancelEntryWork();

        SCHEMATICS.values().forEach(entry -> entry.future.cancel(false));
        SCHEMATICS.clear();

        if (smallPreviewScratchFbo != null)
        {
            smallPreviewScratchFbo.deleteFramebuffer();
            smallPreviewScratchFbo = null;
        }

        smallPreviewPixels = null;
        PreviewRenderer.releaseCapture();
    }

    /** Drops the cached schematic, renderer, and thumbnails for {@code file}; call after overwriting it on disk. */
    public static void invalidate(Path file)
    {
        removePriorityEntry(file);
        removeSmallPreview(file);
        SmallPreviewDiskCache.invalidateAsync(file);
        SchematicThumbnailCache.invalidate(file);
        invalidateDirectory(file.getParent());
    }

    public static void invalidateThumbnail(Path file)
    {
        SchematicThumbnailCache.invalidate(file);
    }

    /**
     * Updates cached file revisions after only embedded 2D {@code PreviewImageData} was saved,
     * so live 3D previews and disk-cached 3D entry thumbnails are not falsely invalidated.
     */
    public static void onThumbnailUpdated(Path file, @Nullable BasicFileAttributes newRevision)
    {
        SchematicThumbnailCache.invalidate(file);

        if (newRevision == null)
        {
            return;
        }

        CachedSchematic cached = SCHEMATICS.get(file);

        if (cached != null)
        {
            cached.expectedRevision = newRevision;
            cached.stale = false;
        }

        SmallPreview preview = SMALL_PREVIEWS.get(file);

        if (preview != null)
        {
            preview.revision = newRevision;
            preview.stale = false;
        }

        SkippedPreview skipped = SMALL_PREVIEW_SKIPPED.get(file);

        if (skipped != null)
        {
            skipped.revision = newRevision;
            skipped.stale = false;
        }

        SmallPreviewDiskCache.updateRevisionAsync(file, newRevision);
    }

    /** Marks {@code directory}'s first-file cache for async refresh, e.g. after a new file was written into it. */
    public static void invalidateDirectory(@Nullable Path directory)
    {
        if (directory != null)
        {
            DirectoryPreview preview = FIRST_SCHEMATICS.get(directory);

            if (preview != null)
            {
                preview.revision = null;
                preview.needsRefresh = true;
            }
        }
    }

    /**
     * Marks cached directories for background re-validation without discarding known first files,
     * so reopening the browser shows cached folder previews immediately with zero UI hitch.
     */
    public static void invalidateDirectories()
    {
        for (DirectoryPreview preview : FIRST_SCHEMATICS.values())
        {
            preview.needsRefresh = true;
        }

        SmallPreviewDiskCache.schedulePrune(false);
    }

    /**
     * Drops cached 3D VBOs and baked 3D entry textures after a resource pack reload so block
     * atlas UV and texture changes take effect immediately. Embedded 2D thumbnails are kept.
     */
    public static void onResourceReload()
    {
        resourceSignatureValid = false;
        closeHeavyResources();

        for (SmallPreview preview : SMALL_PREVIEWS.values())
        {
            preview.close();
        }
        SMALL_PREVIEWS.clear();
    }

    public static void close()
    {
        closeHeavyResources();

        for (SmallPreview preview : SMALL_PREVIEWS.values())
        {
            preview.close();
        }
        SMALL_PREVIEWS.clear();
        SMALL_PREVIEW_SKIPPED.clear();
        FIRST_SCHEMATICS.clear();
        SchematicThumbnailCache.close();
    }
}
