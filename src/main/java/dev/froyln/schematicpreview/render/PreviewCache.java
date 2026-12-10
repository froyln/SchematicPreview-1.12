package dev.froyln.schematicpreview.render;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;

import org.lwjgl.opengl.GL11;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.math.Vec3d;

import dev.froyln.schematicpreview.config.Configs;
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
    private static final int MAX_CACHED_SCHEMATICS = 128;
    private static final ThreadPoolExecutor LOADER = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(MAX_CACHED_SCHEMATICS + 1), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-Loader");
        thread.setDaemon(true);
        return thread;
    });

    private static final Map<Path, CompletableFuture<ISchematic>> SCHEMATICS = new java.util.LinkedHashMap<>(16, 0.75f, true);
    private static final Map<Path, PreviewRenderer> RENDERERS = new HashMap<>();
    // Directory -> its first schematic file; malilib rebuilds entry widgets on every scroll.
    private static final Map<Path, Optional<Path>> FIRST_SCHEMATICS = new HashMap<>();

    // Shared by every list/tile row preview - never one Framebuffer per row.
    @Nullable private static Framebuffer smallFbo;

    private PreviewCache()
    {
    }

    public static CompletableFuture<ISchematic> getSchematic(Path file)
    {
        CompletableFuture<ISchematic> schematic = SCHEMATICS.computeIfAbsent(file, PreviewCache::load);

        if (SCHEMATICS.size() > MAX_CACHED_SCHEMATICS)
        {
            Path oldest = SCHEMATICS.keySet().iterator().next();
            SCHEMATICS.remove(oldest).cancel(false);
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
        future.whenComplete((schematic, error) -> {
            if (future.isCancelled())
            {
                LOADER.remove(task);
            }
        });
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

    /**
     * First regular file in {@code directory} (sorted by path) accepted by {@code filter}, or
     * {@code null}; cached until {@link #close()}.
     */
    @Nullable
    public static Path getFirstSchematicIn(Path directory, Predicate<Path> filter)
    {
        return FIRST_SCHEMATICS.computeIfAbsent(directory, dir -> {
            try (Stream<Path> stream = Files.list(dir))
            {
                return stream.filter(Files::isRegularFile).filter(filter).sorted().findFirst();
            }
            catch (IOException ignore)
            {
                return Optional.empty();
            }
        }).orElse(null);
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

    /**
     * Renders a small fixed-angle preview of {@code file} into the given rectangle, gated by
     * {@code PREVIEW_MAX_VOLUME}. Returns {@code false} (draws nothing) while loading, on parse
     * failure, or over the cap - callers keep their own fallback icon underneath.
     */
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

        if (schematic == null || schematic.getMetadata().getTotalVolume() > Configs.Preview.PREVIEW_MAX_VOLUME.getIntegerValue())
        {
            return false;
        }

        PreviewRenderer renderer = getRenderer(file, schematic);

        renderer.tick();

        int scale = new ScaledResolution(Minecraft.getMinecraft()).getScaleFactor();
        int pixelWidth = width * scale;
        int pixelHeight = height * scale;

        if (smallFbo == null || smallFbo.framebufferWidth < pixelWidth || smallFbo.framebufferHeight < pixelHeight)
        {
            int newWidth = Math.max(pixelWidth, smallFbo == null ? 0 : smallFbo.framebufferWidth);
            int newHeight = Math.max(pixelHeight, smallFbo == null ? 0 : smallFbo.framebufferHeight);

            if (smallFbo != null)
            {
                smallFbo.deleteFramebuffer();
            }

            smallFbo = new Framebuffer(newWidth, newHeight, true);
            smallFbo.setFramebufferFilter(GL11.GL_NEAREST);
        }

        smallFbo.bindFramebuffer(true);

        Vec3d center = renderer.getCenter();
        float yRot = (float) Configs.Preview.PREVIEW_ROTATION_Y.getDoubleValue();
        float xRot = (float) Configs.Preview.PREVIEW_ROTATION_X.getDoubleValue();
        double fov = Configs.Preview.PREVIEW_FOV.getDoubleValue();
        renderer.draw(pixelWidth, pixelHeight, fov, yRot, xRot, renderer.getDefaultDistance(fov, (double) width / height),
                      center.x, center.y, center.z, Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue(), false);

        Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(true);

        PreviewRenderUtils.blitFramebuffer(smallFbo, x, y, width, height, pixelWidth, pixelHeight, z);

        return true;
    }

    public static void tickClose()
    {
        boolean hasState = SCHEMATICS.isEmpty() == false || RENDERERS.isEmpty() == false ||
                           FIRST_SCHEMATICS.isEmpty() == false || smallFbo != null;

        if (Minecraft.getMinecraft().currentScreen == null && hasState)
        {
            close();
        }
    }

    /** Drops the cached schematic and renderer for {@code file}; call after overwriting it on disk. */
    public static void invalidate(Path file)
    {
        CompletableFuture<ISchematic> removed = SCHEMATICS.remove(file);

        if (removed != null)
        {
            removed.cancel(false);
        }
        invalidateDirectory(file.getParent());

        closeRenderer(file);
    }

    private static void closeRenderer(Path file)
    {
        PreviewRenderer renderer = RENDERERS.remove(file);

        if (renderer != null)
        {
            renderer.close();
        }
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
        SCHEMATICS.values().forEach(future -> future.cancel(false));
        SCHEMATICS.clear();
        FIRST_SCHEMATICS.clear();

        if (smallFbo != null)
        {
            smallFbo.deleteFramebuffer();
            smallFbo = null;
        }
    }
}
