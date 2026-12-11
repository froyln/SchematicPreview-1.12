package dev.froyln.schematicpreview.render;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.opengl.GL11;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.gui.SchematicThumbnailCache;
import dev.froyln.schematicpreview.materials.SchematicFileRevision;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.litematica.schematic.ISchematicRegion;
import fi.dy.masa.litematica.schematic.SchematicType;

/**
 * Single owner of the off-thread schematic loads and the tessellated {@link PreviewRenderer}s
 * for whatever schematic path(s) are currently on screen. Freed entirely once no screen is
 * open (see {@link #tickClose()}), so GL resources never outlive the GUI that requested them.
 */
public final class PreviewCache
{
    private static final int MAX_SMALL_PREVIEWS = 32;
    private static final int MAX_CACHED_SCHEMATICS = 128;
    private static final ThreadPoolExecutor LOADER = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(MAX_CACHED_SCHEMATICS + 1), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-Loader");
        thread.setDaemon(true);
        return thread;
    });

    private static final Map<Path, CompletableFuture<ISchematic>> SCHEMATICS = new java.util.LinkedHashMap<>(16, 0.75f, true);
    private static final Map<Path, PreviewRenderer> RENDERERS = new HashMap<>();
    private static final Map<Path, EntryRevision> ENTRY_REVISION_CHECKS = new HashMap<>();
    private static final Map<Path, SmallPreview> SMALL_PREVIEWS = new LinkedHashMap<>(16, 0.75f, true);
    // Directory -> its first schematic file; malilib rebuilds entry widgets on every scroll.
    private static final Map<Path, DirectoryPreview> FIRST_SCHEMATICS = new HashMap<>();

    private PreviewCache()
    {
    }

    public static CompletableFuture<ISchematic> getSchematic(Path file)
    {
        return cacheSchematic(file, PreviewCache::load);
    }

    /** Litematica's information widget has already parsed this file. */
    public static void useLoadedSchematic(Path file, ISchematic schematic)
    {
        CompletableFuture<ISchematic> previous = SCHEMATICS.get(file);
        ISchematic cached = previous != null ? previous.getNow(null) : null;
        boolean fresh = SchematicFileRevision.matches(file, SchematicFileRevision.get(schematic));

        if (cached != null && SchematicFileRevision.matches(file, SchematicFileRevision.get(cached)))
        {
            return;
        }

        if (previous != null && previous.isDone())
        {
            invalidate(file);
        }

        if (fresh)
        {
            cacheSchematic(file, ignored -> CompletableFuture.completedFuture(schematic)).complete(schematic);
        }
        else
        {
            getSchematic(file);
        }
    }

    private static CompletableFuture<ISchematic> cacheSchematic(Path file, Function<Path, CompletableFuture<ISchematic>> loader)
    {
        CompletableFuture<ISchematic> schematic = SCHEMATICS.computeIfAbsent(file, path -> {
            ENTRY_REVISION_CHECKS.put(path, new EntryRevision(SchematicFileRevision.read(path)));
            return loader.apply(path);
        });

        if (SCHEMATICS.size() > MAX_CACHED_SCHEMATICS)
        {
            Path oldest = SCHEMATICS.keySet().iterator().next();
            SCHEMATICS.remove(oldest).cancel(false);
            ENTRY_REVISION_CHECKS.remove(oldest);
            closeRenderer(oldest);
        }

        return schematic;
    }

    private static CompletableFuture<ISchematic> load(Path file)
    {
        CompletableFuture<ISchematic> future = new CompletableFuture<>();
        Runnable task = () -> {
            try
            {
                ISchematic schematic = SchematicType.tryCreateSchematicFrom(file);

                if (schematic != null)
                {
                    // Warms Litematica's cached per-container block counts off-thread.
                    getBlockCount(schematic);
                }

                future.complete(schematic);
            }
            catch (Throwable t)
            {
                future.complete(null);
            }
        };
        future.whenComplete((schematic, error) -> LOADER.remove(task));
        LOADER.execute(task);
        return future;
    }

    public static PreviewRenderer getRenderer(Path file, ISchematic schematic)
    {
        return RENDERERS.computeIfAbsent(file, p -> {
            PreviewRenderer renderer = new PreviewRenderer();
            renderer.setup(schematic);
            return renderer;
        });
    }

    /** Draws a cached fixed-angle browser preview, progressing tessellation while it builds. */
    public static boolean renderSmallPreview(Path file, int x, int y, int width, int height, float z)
    {
        if (width <= 0 || height <= 0 || net.minecraft.client.renderer.OpenGlHelper.isFramebufferEnabled() == false)
        {
            return false;
        }

        CompletableFuture<ISchematic> future = getSchematic(file);

        if (future.isDone() == false)
        {
            return false;
        }

        ISchematic schematic = future.getNow(null);

        EntryRevision entry = ENTRY_REVISION_CHECKS.get(file);
        long now = System.nanoTime();

        if (now - entry.checked >= TimeUnit.SECONDS.toNanos(1))
        {
            BasicFileAttributes expected = schematic != null ? SchematicFileRevision.get(schematic) : entry.initial;

            if (SchematicFileRevision.sameRevision(expected, SchematicFileRevision.read(file)) == false)
            {
                invalidate(file);
                getSchematic(file);
                return false;
            }

            entry.checked = now;
        }

        if (schematic == null || exceedsEntryVolume(schematic) ||
            getBlockCount(schematic) > Configs.Preview.PREVIEW_MAX_BLOCKS.getIntegerValue())
        {
            return false;
        }

        PreviewRenderer renderer = getRenderer(file, schematic);
        renderer.tick();

        int scale = new ScaledResolution(Minecraft.getMinecraft()).getScaleFactor();
        int pixelWidth = width * scale;
        int pixelHeight = height * scale;
        SmallPreview preview = SMALL_PREVIEWS.computeIfAbsent(file, p -> new SmallPreview());

        if (preview.fbo == null || preview.fbo.framebufferWidth != pixelWidth || preview.fbo.framebufferHeight != pixelHeight)
        {
            if (preview.fbo != null)
            {
                preview.fbo.deleteFramebuffer();
                preview.fbo = null;
            }

            preview.fbo = new Framebuffer(pixelWidth, pixelHeight, true);
            preview.fbo.setFramebufferFilter(GL11.GL_NEAREST);
            preview.rendered = false;
        }

        long signature = smallPreviewSignature(pixelWidth, pixelHeight);

        if (preview.rendered == false || preview.signature != signature || renderer.isTessellationDone() == false)
        {
            preview.fbo.bindFramebuffer(true);
            try
            {
                Vec3d center = renderer.getCenter();
                double fov = Configs.Preview.PREVIEW_FOV.getDoubleValue();
                renderer.draw(pixelWidth, pixelHeight, fov, (float) Configs.Preview.PREVIEW_ROTATION_Y.getDoubleValue(),
                        (float) Configs.Preview.PREVIEW_ROTATION_X.getDoubleValue(),
                        renderer.getDefaultDistance(fov, (double) width / height), center.x, center.y, center.z,
                        Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue(), false);
            }
            finally
            {
                Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(true);
            }
            preview.rendered = renderer.isTessellationDone();
            preview.signature = signature;
        }

        PreviewRenderUtils.blitFramebuffer(preview.fbo, x, y, width, height, pixelWidth, pixelHeight, z);
        evictSmallPreviewOverflow();
        return true;
    }

    private static long smallPreviewSignature(int width, int height)
    {
        long hash = 31L * width + height;
        hash = 31L * hash + Double.doubleToLongBits(Configs.Preview.PREVIEW_FOV.getDoubleValue());
        hash = 31L * hash + Double.doubleToLongBits(Configs.Preview.PREVIEW_ROTATION_Y.getDoubleValue());
        hash = 31L * hash + Double.doubleToLongBits(Configs.Preview.PREVIEW_ROTATION_X.getDoubleValue());
        return 31L * hash + (Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue() ? 1 : 0);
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

    private static final class EntryRevision
    {
        @Nullable private final BasicFileAttributes initial;
        private long checked = System.nanoTime() - TimeUnit.SECONDS.toNanos(1);

        private EntryRevision(@Nullable BasicFileAttributes initial)
        {
            this.initial = initial;
        }
    }

    private static final class SmallPreview
    {
        @Nullable private Framebuffer fbo;
        private long signature;
        private boolean rendered;

        private void close()
        {
            if (this.fbo != null)
            {
                this.fbo.deleteFramebuffer();
                this.fbo = null;
            }
        }
    }

    /**
     * First regular file in {@code directory} (sorted by path) accepted by {@code filter}, or
     * {@code null}; rechecked periodically while the directory is visible.
     */
    @Nullable
    public static Path getFirstSchematicIn(Path directory, Predicate<Path> filter)
    {
        long now = System.nanoTime();
        DirectoryPreview cached = FIRST_SCHEMATICS.get(directory);

        if (cached != null && cached.filter == filter && now - cached.checked < TimeUnit.SECONDS.toNanos(1))
        {
            return cached.file;
        }

        try
        {
            BasicFileAttributes revision = Files.readAttributes(directory, BasicFileAttributes.class);

            if (revision.isDirectory() == false)
            {
                FIRST_SCHEMATICS.put(directory, new DirectoryPreview(filter, null, now, null));
                return null;
            }

            if (cached != null && cached.filter == filter && SchematicFileRevision.sameRevision(cached.revision, revision))
            {
                cached.checked = now;
                return cached.file;
            }

            try (Stream<Path> stream = Files.list(directory))
            {
                Path file = stream.filter(Files::isRegularFile).filter(filter).min(Path::compareTo).orElse(null);
                FIRST_SCHEMATICS.put(directory, new DirectoryPreview(filter, revision, now, file));
                return file;
            }
        }
        catch (IOException | java.io.UncheckedIOException e)
        {
            FIRST_SCHEMATICS.put(directory, new DirectoryPreview(filter, null, now, null));
            return null;
        }
    }

    private static final class DirectoryPreview
    {
        private final Predicate<Path> filter;
        @Nullable private final BasicFileAttributes revision;
        @Nullable private final Path file;
        private long checked;

        private DirectoryPreview(Predicate<Path> filter, @Nullable BasicFileAttributes revision, long checked, @Nullable Path file)
        {
            this.filter = filter;
            this.revision = revision;
            this.checked = checked;
            this.file = file;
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
        boolean hasState = SCHEMATICS.isEmpty() == false || RENDERERS.isEmpty() == false ||
                           SMALL_PREVIEWS.isEmpty() == false || FIRST_SCHEMATICS.isEmpty() == false || SchematicThumbnailCache.hasEntries();

        if (Minecraft.getMinecraft().currentScreen == null && hasState)
        {
            close();
        }
    }

    /** Drops the cached schematic and renderer for {@code file}; call after overwriting it on disk. */
    public static void invalidate(Path file)
    {
        ENTRY_REVISION_CHECKS.remove(file);
        CompletableFuture<ISchematic> removed = SCHEMATICS.remove(file);

        if (removed != null)
        {
            removed.cancel(false);
        }
        SchematicThumbnailCache.invalidate(file);
        invalidateDirectory(file.getParent());

        closeRenderer(file);
    }

    private static void closeRenderer(Path file)
    {
        SmallPreview preview = SMALL_PREVIEWS.remove(file);
        if (preview != null) preview.close();

        PreviewRenderer renderer = RENDERERS.remove(file);

        if (renderer != null)
        {
            renderer.close();
        }
    }

    public static void invalidateThumbnail(Path file)
    {
        SchematicThumbnailCache.invalidate(file);
    }

    /** Forgets which file is first in {@code directory}, e.g. after a new file was written into it. */
    public static void invalidateDirectory(@Nullable Path directory)
    {
        FIRST_SCHEMATICS.remove(directory);
    }

    /** Forgets every directory's first file; called whenever a browser list is (re)built. */
    public static void invalidateDirectories()
    {
        FIRST_SCHEMATICS.clear();
    }

    public static void close()
    {
        for (PreviewRenderer renderer : RENDERERS.values())
        {
            renderer.close();
        }

        RENDERERS.clear();
        for (SmallPreview preview : SMALL_PREVIEWS.values()) preview.close();
        SMALL_PREVIEWS.clear();
        SCHEMATICS.values().forEach(future -> future.cancel(false));
        SCHEMATICS.clear();
        ENTRY_REVISION_CHECKS.clear();
        FIRST_SCHEMATICS.clear();

        SchematicThumbnailCache.close();
    }
}
