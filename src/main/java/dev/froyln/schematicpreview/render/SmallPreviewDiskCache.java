package dev.froyln.schematicpreview.render;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import javax.imageio.ImageIO;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.client.Minecraft;

import dev.froyln.schematicpreview.Reference;
import dev.froyln.schematicpreview.materials.SchematicFileRevision;

/**
 * Persistent on-disk PNG cache for rendered 3D entry thumbnails.
 *
 * <ul>
 *   <li>Stored under {@code <gameDir>/cache/schematicpreview/entry_previews/}.</li>
 *   <li>Each schematic path hashes to one stable {@code <hash>.png}, tracked in {@code index.json}
 *       with its source path, file size, mtime, render signature, and resource-pack signature.</li>
 *   <li>Background pruning automatically deletes cached PNGs whose source schematic was deleted
 *       or modified offline, removes orphaned files, and caps total entries via LRU.</li>
 * </ul>
 */
public final class SmallPreviewDiskCache
{
    private static final int CACHE_FORMAT_VERSION = 1;
    private static final int MAX_DISK_ENTRIES = 512;
    private static final long PRUNE_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(5);
    private static final Gson GSON = new GsonBuilder().create();

    private static final AtomicInteger READER_ID = new AtomicInteger(1);
    private static final ThreadPoolExecutor READER_POOL = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(128), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-DiskCacheReader-" + READER_ID.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    private static final ThreadPoolExecutor WRITER_POOL = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(128), runnable -> {
        Thread thread = new Thread(runnable, "SchematicPreview-DiskCacheWriter");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    private static final Object INDEX_LOCK = new Object();
    private static final Map<String, IndexEntry> INDEX = new HashMap<>();
    private static boolean indexLoaded;
    private static boolean indexDirty;
    private static final AtomicBoolean PRUNE_RUNNING = new AtomicBoolean();
    private static final AtomicBoolean FLUSH_SCHEDULED = new AtomicBoolean();
    private static volatile long lastPruneNanos;

    private SmallPreviewDiskCache()
    {
    }

    public static final class DiskLoadResult
    {
        public static final DiskLoadResult MISS = new DiskLoadResult(null, null);

        @Nullable public final BufferedImage image;
        @Nullable public final BasicFileAttributes revision;

        private DiskLoadResult(@Nullable BufferedImage image, @Nullable BasicFileAttributes revision)
        {
            this.image = image;
            this.revision = revision;
        }
    }

    /**
     * Attempts to load a valid cached 3D entry PNG from disk off-thread. Returns {@code null}
     * if the reader pool is saturated (caller retries on a later frame).
     */
    @Nullable
    public static CompletableFuture<DiskLoadResult> loadAsync(Path schematicFile, long renderSig, long resourceSig)
    {
        CompletableFuture<DiskLoadResult> future = new CompletableFuture<>();
        Runnable task = () -> {
            if (future.isCancelled())
            {
                return;
            }

            try
            {
                future.complete(loadBlocking(schematicFile, renderSig, resourceSig));
            }
            catch (Throwable t)
            {
                future.complete(DiskLoadResult.MISS);
            }
        };
        future.whenComplete((res, err) -> READER_POOL.remove(task));

        try
        {
            READER_POOL.execute(task);
            return future;
        }
        catch (RejectedExecutionException e)
        {
            return null;
        }
    }

    private static DiskLoadResult loadBlocking(Path schematicFile, long renderSig, long resourceSig)
    {
        ensureIndexLoaded();
        BasicFileAttributes current = SchematicFileRevision.read(schematicFile);

        if (current == null)
        {
            return DiskLoadResult.MISS;
        }

        String normalized = normalizePath(schematicFile);
        String key = hashPath(normalized);
        long size = current.size();
        long mtime = current.lastModifiedTime().toMillis();

        synchronized (INDEX_LOCK)
        {
            IndexEntry entry = INDEX.get(key);

            if (entry == null ||
                entry.size != size ||
                entry.mtimeMillis != mtime ||
                entry.renderSig != renderSig ||
                entry.resourceSig != resourceSig ||
                normalized.equals(entry.path) == false)
            {
                return DiskLoadResult.MISS;
            }

            entry.lastUsedMillis = System.currentTimeMillis();
            indexDirty = true;
        }

        Path png = getCacheDir().resolve(key + ".png");

        if (Files.isRegularFile(png) == false)
        {
            removeKey(key);
            return DiskLoadResult.MISS;
        }

        try
        {
            BufferedImage image = ImageIO.read(png.toFile());

            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0)
            {
                deleteQuietly(png);
                removeKey(key);
                return DiskLoadResult.MISS;
            }

            scheduleIndexFlush();
            return new DiskLoadResult(image, current);
        }
        catch (IOException | RuntimeException e)
        {
            deleteQuietly(png);
            removeKey(key);
            return DiskLoadResult.MISS;
        }
    }

    /** Writes a newly captured 3D entry thumbnail PNG to disk off-thread. */
    public static void saveAsync(Path schematicFile, BufferedImage image, @Nullable BasicFileAttributes revision,
                                 long renderSig, long resourceSig)
    {
        if (revision == null)
        {
            return;
        }

        String normalized = normalizePath(schematicFile);
        String key = hashPath(normalized);
        long size = revision.size();
        long mtime = revision.lastModifiedTime().toMillis();

        try
        {
            WRITER_POOL.execute(() -> {
                ensureIndexLoaded();
                Path dir = getCacheDir();

                try
                {
                    Files.createDirectories(dir);
                    Path target = dir.resolve(key + ".png");
                    Path tmp = dir.resolve(key + ".png.tmp");

                    try
                    {
                        if (ImageIO.write(image, "png", tmp.toFile()) == false)
                        {
                            deleteQuietly(tmp);
                            return;
                        }

                        moveReplacing(tmp, target);
                    }
                    finally
                    {
                        deleteQuietly(tmp);
                    }

                    synchronized (INDEX_LOCK)
                    {
                        INDEX.put(key, new IndexEntry(normalized, size, mtime, renderSig, resourceSig,
                                System.currentTimeMillis()));
                        evictOverflowLocked(dir);
                        indexDirty = true;
                    }

                    flushIndexLockedIfDirty();
                }
                catch (IOException | RuntimeException e)
                {
                    org.apache.logging.log4j.LogManager.getLogger(Reference.MOD_ID)
                            .debug("Could not write entry preview disk cache for {}", schematicFile, e);
                }
            });
        }
        catch (RejectedExecutionException ignored)
        {
        }
    }

    /** Updates stored revision metadata without regenerating the PNG (e.g. after saving a 2D thumbnail). */
    public static void updateRevisionAsync(Path schematicFile, @Nullable BasicFileAttributes newRevision)
    {
        if (newRevision == null)
        {
            return;
        }

        String normalized = normalizePath(schematicFile);
        String key = hashPath(normalized);
        long size = newRevision.size();
        long mtime = newRevision.lastModifiedTime().toMillis();

        try
        {
            WRITER_POOL.execute(() -> {
                ensureIndexLoaded();
                boolean changed = false;

                synchronized (INDEX_LOCK)
                {
                    IndexEntry entry = INDEX.get(key);

                    if (entry != null && normalized.equals(entry.path))
                    {
                        entry.size = size;
                        entry.mtimeMillis = mtime;
                        entry.lastUsedMillis = System.currentTimeMillis();
                        indexDirty = true;
                        changed = true;
                    }
                }

                if (changed)
                {
                    flushIndexLockedIfDirty();
                }
            });
        }
        catch (RejectedExecutionException ignored)
        {
        }
    }

    /** Removes a schematic's cached disk PNG immediately (e.g. after overwriting the schematic blocks). */
    public static void invalidateAsync(Path schematicFile)
    {
        String key = hashPath(normalizePath(schematicFile));

        try
        {
            WRITER_POOL.execute(() -> {
                ensureIndexLoaded();
                deleteQuietly(getCacheDir().resolve(key + ".png"));
                removeKey(key);
                flushIndexLockedIfDirty();
            });
        }
        catch (RejectedExecutionException ignored)
        {
        }
    }

    /**
     * Schedules an asynchronous cleanup pass (at most once per {@link #PRUNE_INTERVAL_NANOS})
     * that removes cached PNGs for schematics deleted or modified offline, deletes orphaned
     * cache files, and enforces the LRU entry limit.
     */
    public static void schedulePrune(boolean force)
    {
        long now = System.nanoTime();

        if (force == false && lastPruneNanos != 0L && now - lastPruneNanos < PRUNE_INTERVAL_NANOS)
        {
            return;
        }

        if (PRUNE_RUNNING.compareAndSet(false, true) == false)
        {
            return;
        }

        lastPruneNanos = now;

        try
        {
            WRITER_POOL.execute(() -> {
                try
                {
                    pruneBlocking();
                }
                finally
                {
                    PRUNE_RUNNING.set(false);
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            PRUNE_RUNNING.set(false);
        }
    }

    private static void pruneBlocking()
    {
        ensureIndexLoaded();
        Path dir = getCacheDir();

        if (Files.isDirectory(dir) == false)
        {
            return;
        }

        List<Map.Entry<String, IndexEntry>> snapshot;

        synchronized (INDEX_LOCK)
        {
            snapshot = new ArrayList<>(INDEX.entrySet());
        }

        List<String> keysToRemove = new ArrayList<>();

        for (Map.Entry<String, IndexEntry> pair : snapshot)
        {
            String key = pair.getKey();
            IndexEntry entry = pair.getValue();
            Path png = dir.resolve(key + ".png");

            if (Files.isRegularFile(png) == false)
            {
                keysToRemove.add(key);
                continue;
            }

            boolean sourceValid = false;

            try
            {
                Path source = Paths.get(entry.path);
                BasicFileAttributes attrs = SchematicFileRevision.read(source);
                sourceValid = attrs != null &&
                              attrs.size() == entry.size &&
                              attrs.lastModifiedTime().toMillis() == entry.mtimeMillis;
            }
            catch (Exception ignored)
            {
                sourceValid = false;
            }

            if (sourceValid == false)
            {
                deleteQuietly(png);
                keysToRemove.add(key);
            }
        }

        synchronized (INDEX_LOCK)
        {
            for (String key : keysToRemove)
            {
                if (INDEX.remove(key) != null)
                {
                    indexDirty = true;
                }
            }

            evictOverflowLocked(dir);
        }

        // Remove any orphaned .png / .tmp files left behind from crashes or older versions.
        try (Stream<Path> files = Files.list(dir))
        {
            Iterator<Path> it = files.iterator();

            while (it.hasNext())
            {
                Path child = it.next();
                String name = child.getFileName().toString();

                if ("index.json".equals(name))
                {
                    continue;
                }

                if (name.endsWith(".tmp"))
                {
                    deleteQuietly(child);
                    continue;
                }

                if (name.endsWith(".png"))
                {
                    String key = name.substring(0, name.length() - 4);
                    boolean known;

                    synchronized (INDEX_LOCK)
                    {
                        known = INDEX.containsKey(key);
                    }

                    if (known == false)
                    {
                        deleteQuietly(child);
                    }
                }
            }
        }
        catch (IOException ignored)
        {
        }

        flushIndexLockedIfDirty();
    }

    private static void evictOverflowLocked(Path dir)
    {
        if (INDEX.size() <= MAX_DISK_ENTRIES)
        {
            return;
        }

        List<Map.Entry<String, IndexEntry>> entries = new ArrayList<>(INDEX.entrySet());
        entries.sort(Comparator.comparingLong(e -> e.getValue().lastUsedMillis));
        int toRemove = entries.size() - MAX_DISK_ENTRIES;

        for (int i = 0; i < toRemove; ++i)
        {
            String key = entries.get(i).getKey();
            INDEX.remove(key);
            deleteQuietly(dir.resolve(key + ".png"));
            indexDirty = true;
        }
    }

    private static void removeKey(String key)
    {
        synchronized (INDEX_LOCK)
        {
            if (INDEX.remove(key) != null)
            {
                indexDirty = true;
            }
        }

        scheduleIndexFlush();
    }

    private static void scheduleIndexFlush()
    {
        if (FLUSH_SCHEDULED.compareAndSet(false, true) == false)
        {
            return;
        }

        try
        {
            WRITER_POOL.execute(() -> {
                try
                {
                    flushIndexLockedIfDirty();
                }
                finally
                {
                    FLUSH_SCHEDULED.set(false);
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            FLUSH_SCHEDULED.set(false);
        }
    }

    private static void ensureIndexLoaded()
    {
        synchronized (INDEX_LOCK)
        {
            if (indexLoaded)
            {
                return;
            }

            indexLoaded = true;
            Path indexFile = getCacheDir().resolve("index.json");

            if (Files.isRegularFile(indexFile) == false)
            {
                return;
            }

            try (Reader reader = Files.newBufferedReader(indexFile, StandardCharsets.UTF_8))
            {
                JsonElement parsed = new JsonParser().parse(reader);

                if (parsed == null || parsed.isJsonObject() == false)
                {
                    return;
                }

                JsonObject root = parsed.getAsJsonObject();

                if (root.has("version") == false || root.get("version").getAsInt() != CACHE_FORMAT_VERSION)
                {
                    return;
                }

                JsonElement entriesEl = root.get("entries");

                if (entriesEl == null || entriesEl.isJsonObject() == false)
                {
                    return;
                }

                for (Map.Entry<String, JsonElement> pair : entriesEl.getAsJsonObject().entrySet())
                {
                    if (pair.getValue().isJsonObject() == false)
                    {
                        continue;
                    }

                    JsonObject obj = pair.getValue().getAsJsonObject();

                    if (obj.has("path") == false || obj.has("size") == false || obj.has("mtime") == false ||
                        obj.has("renderSig") == false || obj.has("resourceSig") == false)
                    {
                        continue;
                    }

                    INDEX.put(pair.getKey(), new IndexEntry(
                            obj.get("path").getAsString(),
                            obj.get("size").getAsLong(),
                            obj.get("mtime").getAsLong(),
                            obj.get("renderSig").getAsLong(),
                            obj.get("resourceSig").getAsLong(),
                            obj.has("lastUsed") ? obj.get("lastUsed").getAsLong() : 0L));
                }
            }
            catch (Exception ignored)
            {
                INDEX.clear();
            }
        }
    }

    private static void flushIndexLockedIfDirty()
    {
        String json;

        synchronized (INDEX_LOCK)
        {
            if (indexDirty == false)
            {
                return;
            }

            JsonObject root = new JsonObject();
            root.addProperty("version", CACHE_FORMAT_VERSION);
            JsonObject entries = new JsonObject();

            for (Map.Entry<String, IndexEntry> pair : INDEX.entrySet())
            {
                IndexEntry e = pair.getValue();
                JsonObject obj = new JsonObject();
                obj.addProperty("path", e.path);
                obj.addProperty("size", e.size);
                obj.addProperty("mtime", e.mtimeMillis);
                obj.addProperty("renderSig", e.renderSig);
                obj.addProperty("resourceSig", e.resourceSig);
                obj.addProperty("lastUsed", e.lastUsedMillis);
                entries.add(pair.getKey(), obj);
            }

            root.add("entries", entries);
            json = GSON.toJson(root);
            indexDirty = false;
        }

        Path dir = getCacheDir();

        try
        {
            Files.createDirectories(dir);
            Path target = dir.resolve("index.json");
            Path tmp = dir.resolve("index.json.tmp");

            try
            {
                Files.write(tmp, json.getBytes(StandardCharsets.UTF_8));
                moveReplacing(tmp, target);
            }
            finally
            {
                deleteQuietly(tmp);
            }
        }
        catch (IOException ignored)
        {
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException
    {
        try
        {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
        catch (IOException e)
        {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path)
    {
        try
        {
            Files.deleteIfExists(path);
        }
        catch (IOException ignored)
        {
        }
    }

    private static Path getCacheDir()
    {
        return Minecraft.getMinecraft().gameDir.toPath()
                .resolve("cache")
                .resolve(Reference.MOD_ID)
                .resolve("entry_previews");
    }

    private static String normalizePath(Path file)
    {
        return file.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    private static String hashPath(String normalizedPath)
    {
        try
        {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(normalizedPath.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);

            for (int i = 0; i < 16; ++i)
            {
                int b = digest[i] & 0xFF;
                sb.append(Character.forDigit(b >>> 4, 16));
                sb.append(Character.forDigit(b & 0x0F, 16));
            }

            return sb.toString();
        }
        catch (NoSuchAlgorithmException e)
        {
            return Integer.toHexString(normalizedPath.hashCode());
        }
    }

    private static final class IndexEntry
    {
        private final String path;
        private long size;
        private long mtimeMillis;
        private final long renderSig;
        private final long resourceSig;
        private long lastUsedMillis;

        private IndexEntry(String path, long size, long mtimeMillis, long renderSig, long resourceSig, long lastUsedMillis)
        {
            this.path = path;
            this.size = size;
            this.mtimeMillis = mtimeMillis;
            this.renderSig = renderSig;
            this.resourceSig = resourceSig;
            this.lastUsedMillis = lastUsedMillis;
        }
    }
}
