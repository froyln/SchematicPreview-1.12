package dev.froyln.schematicpreview.gui;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileAlreadyExistsException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;

import fi.dy.masa.malilib.util.FileNameUtils;

/** Incremental GIF writer. Captured frames are queued with a fixed memory bound. */
public final class GifExportJob
{
    private static final BufferedImage END = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
    private final BlockingQueue<BufferedImage> frames = new ArrayBlockingQueue<>(2);
    private final AtomicInteger writtenFrames = new AtomicInteger();
    private final File output;
    private final File temporary;
    private final int frameCount;
    private final int fps;
    private volatile boolean finished;
    private volatile boolean cancelled;
    @Nullable private volatile Throwable error;

    public GifExportJob(Path schematicPath, int width, int height, int fps, double durationSeconds)
    {
        if (GifCaptureMath.isValid(width, height, fps, durationSeconds) == false)
        {
            throw new IllegalArgumentException("GIF settings exceed supported limits");
        }

        this.frameCount = GifCaptureMath.getFrameCount(fps, durationSeconds);
        this.fps = fps;
        String name = FileNameUtils.getFileNameWithoutExtension(schematicPath.getFileName().toString())
                .replaceAll("[^A-Za-z0-9_-]", "_") + "_" + FileNameUtils.getDateTimeString();
        Path dir = Minecraft.getMinecraft().gameDir.toPath().resolve("screenshots").resolve("schematicpreview");
        Path candidate = dir.resolve(name + ".gif");
        Path reserved;
        int suffix = 1;

        try
        {
            Files.createDirectories(dir);

            while (true)
            {
                reserved = dir.resolve(candidate.getFileName().toString() + ".tmp");

                if (Files.exists(candidate) == false)
                {
                    try
                    {
                        Files.createFile(reserved);
                        break;
                    }
                    catch (FileAlreadyExistsException ignored)
                    {
                    }
                }

                candidate = dir.resolve(name + "_" + suffix++ + ".gif");
            }
        }
        catch (IOException e)
        {
            throw new IllegalStateException("Unable to reserve GIF output", e);
        }

        this.output = candidate.toFile();
        this.temporary = reserved.toFile();
        Thread worker = new Thread(this::write, "SchematicPreview-GIF");
        worker.setDaemon(true);
        worker.start();
    }

    public int getFrameCount()
    {
        return this.frameCount;
    }

    public int getFramesWritten()
    {
        return this.writtenFrames.get();
    }

    public boolean isFinished()
    {
        return this.finished;
    }

    public boolean isCancelled()
    {
        return this.cancelled;
    }

    @Nullable
    public Throwable getError()
    {
        return this.error;
    }

    public File getOutput()
    {
        return this.output;
    }

    public boolean hasFrameCapacity()
    {
        return this.frames.remainingCapacity() > 0;
    }

    public synchronized boolean offer(BufferedImage image)
    {
        return this.cancelled == false && this.finished == false && this.error == null && this.frames.offer(image);
    }

    public synchronized boolean finish()
    {
        return this.frames.offer(END);
    }

    public synchronized void cancel()
    {
        if (this.finished == false)
        {
            this.cancelled = true;
            this.frames.clear();
            this.frames.offer(END);
        }
    }

    public synchronized void fail(Throwable failure)
    {
        if (this.finished == false)
        {
            this.error = failure;
            this.frames.clear();
            this.frames.offer(END);
        }
    }

    private void write()
    {
        try
        {
            Files.createDirectories(this.output.toPath().getParent());

            try (GifSequenceWriter writer = new GifSequenceWriter(this.temporary, GifCaptureMath.delayCentiseconds(this.fps)))
            {
                BufferedImage image;

                while ((image = this.frames.take()) != END)
                {
                    writer.write(image, GifCaptureMath.frameDelayCentiseconds(this.fps, this.writtenFrames.get()));
                    this.writtenFrames.incrementAndGet();
                }
            }

            synchronized (this)
            {
                if (this.cancelled == false && this.error == null && this.writtenFrames.get() == this.frameCount)
                {
                    // The reserved temporary name prevents concurrent jobs sharing an output.
                    // Never replace a file created by another application in the meantime.
                    Files.move(this.temporary.toPath(), this.output.toPath());
                }
                else
                {
                    Files.deleteIfExists(this.temporary.toPath());
                }

                this.finished = true;
            }
        }
        catch (Throwable t)
        {
            org.apache.logging.log4j.LogManager.getLogger("SchematicPreview").error("GIF writing failed", t);
            this.error = t;
            try
            {
                Files.deleteIfExists(this.temporary.toPath());
            }
            catch (IOException ignored)
            {
            }
        }
        finally
        {
            this.frames.clear();
            this.finished = true;
        }
    }
}
