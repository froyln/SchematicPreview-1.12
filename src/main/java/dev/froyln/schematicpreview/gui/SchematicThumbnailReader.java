package dev.froyln.schematicpreview.gui;

import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

/**
 * Streams Litematica NBT files to extract embedded thumbnails or check total region volume
 * without allocating block-state containers or tile-entity trees.
 */
public final class SchematicThumbnailReader
{
    private static final int MAX_IMAGE_PIXELS = 256 * 256;
    private static final long MAX_NBT_BYTES = 512L * 1024L * 1024L;

    private SchematicThumbnailReader() {}

    public static BufferedImage read(Path path)
    {
        return read(path, () -> false);
    }

    public static BufferedImage read(Path path, BooleanSupplier cancelled)
    {
        try (InputStream file = Files.newInputStream(path);
             DataInputStream in = new DataInputStream(new BufferedInputStream(new LimitedInputStream(
                     new GZIPInputStream(file), MAX_NBT_BYTES, cancelled))))
        {
            if (in.readUnsignedByte() != 10) return null;
            in.readUTF();
            return readRoot(in);
        }
        catch (Exception ignored)
        {
            return null;
        }
    }

    /**
     * Streams a {@code .litematic} file's {@code Regions} compound and returns {@code true} as
     * soon as the summed region dimensions exceed {@code maxVolume}, without allocating block
     * containers. Returns {@code false} if within bounds or if the format is unrecognized.
     */
    public static boolean exceedsLitematicVolume(Path path, long maxVolume, BooleanSupplier cancelled)
    {
        if (maxVolume < 0L)
        {
            return true;
        }

        try (InputStream file = Files.newInputStream(path);
             DataInputStream in = new DataInputStream(new BufferedInputStream(new LimitedInputStream(
                     new GZIPInputStream(file), MAX_NBT_BYTES, cancelled))))
        {
            if (in.readUnsignedByte() != 10) return false;
            in.readUTF();
            return readRootVolumeExceeds(in, maxVolume);
        }
        catch (Exception ignored)
        {
            return false;
        }
    }

    private static boolean readRootVolumeExceeds(DataInputStream in, long maxVolume) throws IOException
    {
        while (true)
        {
            int type = in.readUnsignedByte();
            if (type == 0) return false;
            String name = in.readUTF();
            if (type == 10 && "Regions".equals(name))
            {
                return readRegionsVolumeExceeds(in, maxVolume);
            }
            skipPayload(in, type, 0);
        }
    }

    private static boolean readRegionsVolumeExceeds(DataInputStream in, long maxVolume) throws IOException
    {
        long remaining = maxVolume;

        while (true)
        {
            int type = in.readUnsignedByte();
            if (type == 0) return false;
            in.readUTF();

            if (type == 10)
            {
                long volume = readRegionVolume(in, remaining);
                if (volume < 0L || volume > remaining)
                {
                    return true;
                }
                remaining -= volume;
            }
            else
            {
                skipPayload(in, type, 1);
            }
        }
    }

    /** Returns region volume, or {@code -1} if it already exceeds {@code remaining}. */
    private static long readRegionVolume(DataInputStream in, long remaining) throws IOException
    {
        long volume = 0L;

        while (true)
        {
            int type = in.readUnsignedByte();
            if (type == 0) return volume;
            String name = in.readUTF();

            if (type == 10 && "Size".equals(name))
            {
                volume = readSizeVolume(in, remaining);
                if (volume < 0L)
                {
                    return -1L;
                }
            }
            else
            {
                skipPayload(in, type, 2);
            }
        }
    }

    private static long readSizeVolume(DataInputStream in, long remaining) throws IOException
    {
        long sx = 0L;
        long sy = 0L;
        long sz = 0L;

        while (true)
        {
            int type = in.readUnsignedByte();
            if (type == 0) break;
            String name = in.readUTF();

            if (type == 3)
            {
                long val = Math.abs((long) in.readInt());
                if ("x".equals(name)) sx = val;
                else if ("y".equals(name)) sy = val;
                else if ("z".equals(name)) sz = val;
            }
            else
            {
                skipPayload(in, type, 3);
            }
        }

        if (sx == 0L || sy == 0L || sz == 0L)
        {
            return 0L;
        }

        if (sx > remaining || sy > remaining / sx)
        {
            return -1L;
        }

        long xy = sx * sy;
        if (sz > remaining / xy)
        {
            return -1L;
        }

        return xy * sz;
    }

    private static BufferedImage readRoot(DataInputStream in) throws IOException
    {
        while (true)
        {
            int type = in.readUnsignedByte();
            if (type == 0) return null;
            String name = in.readUTF();
            if (type == 10 && "Metadata".equals(name)) return readMetadata(in);
            skipPayload(in, type, 0);
        }
    }

    private static BufferedImage readMetadata(DataInputStream in) throws IOException
    {
        while (true)
        {
            int type = in.readUnsignedByte();
            if (type == 0) return null;
            String name = in.readUTF();
            if (type == 11 && "PreviewImageData".equals(name))
            {
                int length = in.readInt();
                if (length <= 0 || length > MAX_IMAGE_PIXELS) return null;
                int side = (int) Math.sqrt(length);
                if (side * side != length) return null;
                int[] pixels = new int[length];
                for (int i = 0; i < length; ++i) pixels[i] = in.readInt();
                BufferedImage image = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
                image.setRGB(0, 0, side, side, pixels, 0, side);
                return image;
            }
            skipPayload(in, type, 0);
        }
    }

    private static void skipPayload(DataInputStream in, int type, int depth) throws IOException
    {
        if (depth > 64) throw new IOException("NBT nesting limit");
        switch (type)
        {
            case 1: skipBytes(in, 1); break;
            case 2: skipBytes(in, 2); break;
            case 3: case 5: skipBytes(in, 4); break;
            case 4: case 6: skipBytes(in, 8); break;
            case 7: skipBytes(in, in.readInt()); break;
            case 8: in.readUTF(); break;
            case 9:
            {
                int childType = in.readUnsignedByte();
                int count = in.readInt();
                if (count < 0 || count > MAX_NBT_BYTES) throw new IOException("Invalid NBT list size");
                if (childType >= 1 && childType <= 6)
                {
                    int bytes = childType <= 4 ? 1 << (childType - 1) : (childType == 5 ? 4 : 8);
                    skipBytes(in, (long) count * bytes);
                    break;
                }
                for (int i = 0; i < count; ++i) skipPayload(in, childType, depth + 1);
                break;
            }
            case 10:
                while (true)
                {
                    int childType = in.readUnsignedByte();
                    if (childType == 0) break;
                    in.readUTF();
                    skipPayload(in, childType, depth + 1);
                }
                break;
            case 11: case 12:
            {
                int count = in.readInt();
                int bytesPerValue = type == 11 ? 4 : 8;
                if (count < 0 || count > MAX_NBT_BYTES / bytesPerValue) throw new IOException("Invalid NBT array size");
                skipBytes(in, (long) count * bytesPerValue);
                break;
            }
            default: throw new IOException("Unknown NBT tag: " + type);
        }
    }

    private static void skipBytes(DataInputStream in, long count) throws IOException
    {
        if (count < 0 || count > MAX_NBT_BYTES) throw new IOException("Invalid NBT byte count");
        while (count > 0)
        {
            int skipped = in.skipBytes((int) Math.min(Integer.MAX_VALUE, count));
            if (skipped == 0)
            {
                if (in.read() == -1) throw new EOFException();
                --count;
            }
            else count -= skipped;
        }
    }

    private static final class LimitedInputStream extends FilterInputStream
    {
        private final long limit;
        private final BooleanSupplier cancelled;
        private long count;
        private byte[] skipBuffer;

        LimitedInputStream(InputStream in, long limit, BooleanSupplier cancelled)
        {
            super(in);
            this.limit = limit;
            this.cancelled = cancelled;
        }

        @Override
        public int read() throws IOException
        {
            if (this.cancelled.getAsBoolean()) throw new IOException("Thumbnail read cancelled");
            int value = super.read();
            if (value >= 0 && ++this.count > this.limit) throw new IOException("NBT size limit");
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException
        {
            if (this.cancelled.getAsBoolean()) throw new IOException("Thumbnail read cancelled");
            int read = super.read(bytes, offset, length);
            if (read > 0 && (this.count += read) > this.limit) throw new IOException("NBT size limit");
            return read;
        }

        @Override
        public long skip(long amount) throws IOException
        {
            if (this.skipBuffer == null)
            {
                this.skipBuffer = new byte[8192];
            }

            long skipped = 0;
            while (skipped < amount)
            {
                int read = this.read(this.skipBuffer, 0, (int) Math.min(this.skipBuffer.length, amount - skipped));
                if (read < 0) break;
                skipped += read;
            }
            return skipped;
        }
    }
}
