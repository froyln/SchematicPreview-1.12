package dev.froyln.schematicpreview.render;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;
import javax.annotation.Nullable;
import net.minecraft.nbt.NbtByte;
import net.minecraft.nbt.NbtByteArray;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtDouble;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtFloat;
import net.minecraft.nbt.NbtInt;
import net.minecraft.nbt.NbtIntArray;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtLong;
import net.minecraft.nbt.NbtLongArray;
import net.minecraft.nbt.NbtShort;
import net.minecraft.nbt.NbtString;

/**
 * Single-pass cancellable NBT reader that enforces schematic volume limits while streaming,
 * avoiding both double GZIP decompression (volume pre-check + full parse) and huge array
 * allocations on oversized {@code .litematic}, {@code .schem}, or {@code .schematic} files.
 */
public final class CheckedNbtReader
{
    private static final long MAX_NBT_BYTES = 512L * 1024L * 1024L;
    private static final int MAX_DEPTH = 64;

    private CheckedNbtReader()
    {
    }

    public static final class ReadResult
    {
        public static final ReadResult INVALID = new ReadResult(null, false);
        public static final ReadResult TOO_LARGE = new ReadResult(null, true);

        @Nullable public final NbtCompound root;
        public final boolean tooLarge;

        private ReadResult(@Nullable NbtCompound root, boolean tooLarge)
        {
            this.root = root;
            this.tooLarge = tooLarge;
        }
    }

    /**
     * Reads a schematic NBT file in one pass. When {@code maxVolume >= 0}, aborts before
     * allocating oversized block arrays and returns {@link ReadResult#TOO_LARGE}.
     */
    public static ReadResult read(Path path, long maxVolume, BooleanSupplier cancelled)
    {
        try (InputStream raw = Files.newInputStream(path))
        {
            PushbackInputStream pb = new PushbackInputStream(raw, 2);
            byte[] magic = new byte[2];
            int n = pb.read(magic);

            if (n > 0)
            {
                pb.unread(magic, 0, n);
            }

            boolean gzip = n == 2 && (magic[0] & 0xFF) == 0x1F && (magic[1] & 0xFF) == 0x8B;
            InputStream stream = gzip ? new GZIPInputStream(pb) : pb;

            try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                    new LimitedInputStream(stream, MAX_NBT_BYTES, cancelled))))
            {
                int rootType = in.readUnsignedByte();

                if (rootType != 10)
                {
                    return ReadResult.INVALID;
                }

                in.readUTF();
                VolumeGuard guard = maxVolume >= 0L ? new VolumeGuard(maxVolume) : null;
                NbtCompound root = readRootCompound(in, guard);
                return new ReadResult(root, false);
            }
        }
        catch (VolumeExceededException e)
        {
            return ReadResult.TOO_LARGE;
        }
        catch (Exception e)
        {
            return ReadResult.INVALID;
        }
    }

    private static NbtCompound readRootCompound(DataInputStream in, @Nullable VolumeGuard guard) throws IOException
    {
        NbtCompound root = new NbtCompound();
        int schemWidth = -1;
        int schemHeight = -1;
        int schemLength = -1;

        while (true)
        {
            int type = in.readUnsignedByte();

            if (type == 0)
            {
                return root;
            }

            String name = in.readUTF();

            if (guard != null)
            {
                if (type == 10 && "Regions".equals(name))
                {
                    root.put(name, readLitematicRegions(in, guard));
                    continue;
                }

                if (type == 7 && ("Blocks".equals(name) || "BlockData".equals(name)))
                {
                    long maxBytes = "BlockData".equals(name)
                            ? (guard.maxVolume > Long.MAX_VALUE / 4L ? Long.MAX_VALUE : guard.maxVolume * 4L + 16L)
                            : guard.maxVolume + 16L;
                    root.put(name, readCheckedByteArray(in, maxBytes));
                    continue;
                }
            }

            NbtElement tag = readPayload(in, type, 1);
            root.put(name, tag);

            if (guard != null && type == 2)
            {
                int val = ((NbtShort) tag).getShort() & 0xFFFF;

                if ("Width".equals(name))
                {
                    schemWidth = val;
                }
                else if ("Height".equals(name))
                {
                    schemHeight = val;
                }
                else if ("Length".equals(name))
                {
                    schemLength = val;
                }

                if (schemWidth > 0 && schemHeight > 0 && schemLength > 0)
                {
                    guard.checkSingleVolume(schemWidth, schemHeight, schemLength);
                }
            }
        }
    }

    private static NbtCompound readLitematicRegions(DataInputStream in, VolumeGuard guard) throws IOException
    {
        NbtCompound regions = new NbtCompound();

        while (true)
        {
            int type = in.readUnsignedByte();

            if (type == 0)
            {
                return regions;
            }

            String regionName = in.readUTF();

            if (type == 10)
            {
                regions.put(regionName, readLitematicRegion(in, guard));
            }
            else
            {
                regions.put(regionName, readPayload(in, type, 2));
            }
        }
    }

    private static NbtCompound readLitematicRegion(DataInputStream in, VolumeGuard guard) throws IOException
    {
        NbtCompound region = new NbtCompound();

        while (true)
        {
            int type = in.readUnsignedByte();

            if (type == 0)
            {
                return region;
            }

            String name = in.readUTF();

            if (type == 10 && "Size".equals(name))
            {
                NbtCompound sizeTag = (NbtCompound) readPayload(in, 10, 3);
                long sx = Math.abs((long) sizeTag.getInt("x"));
                long sy = Math.abs((long) sizeTag.getInt("y"));
                long sz = Math.abs((long) sizeTag.getInt("z"));
                guard.consumeRegionVolume(sx, sy, sz);
                region.put(name, sizeTag);
            }
            else if (type == 12 && "BlockStates".equals(name))
            {
                // Even at worst-case 64 bits/block, a region within maxVolume needs at most maxVolume longs.
                region.put(name, readCheckedLongArray(in, guard.maxVolume + 16L));
            }
            else
            {
                region.put(name, readPayload(in, type, 3));
            }
        }
    }

    private static NbtByteArray readCheckedByteArray(DataInputStream in, long maxLen) throws IOException
    {
        int length = in.readInt();

        if (length < 0 || length > MAX_NBT_BYTES)
        {
            throw new IOException("Invalid NBT byte array length: " + length);
        }

        if (length > maxLen)
        {
            throw new VolumeExceededException();
        }

        byte[] data = new byte[length];
        in.readFully(data);
        return new NbtByteArray(data);
    }

    private static NbtLongArray readCheckedLongArray(DataInputStream in, long maxLen) throws IOException
    {
        int length = in.readInt();

        if (length < 0 || length > MAX_NBT_BYTES / 8L)
        {
            throw new IOException("Invalid NBT long array length: " + length);
        }

        if (length > maxLen)
        {
            throw new VolumeExceededException();
        }

        long[] data = new long[length];

        for (int i = 0; i < length; ++i)
        {
            data[i] = in.readLong();
        }

        return new NbtLongArray(data);
    }

    private static NbtElement readPayload(DataInputStream in, int type, int depth) throws IOException
    {
        if (depth > MAX_DEPTH)
        {
            throw new IOException("NBT nesting limit exceeded");
        }

        switch (type)
        {
            case 1: return new NbtByte(in.readByte());
            case 2: return new NbtShort(in.readShort());
            case 3: return new NbtInt(in.readInt());
            case 4: return new NbtLong(in.readLong());
            case 5: return new NbtFloat(in.readFloat());
            case 6: return new NbtDouble(in.readDouble());
            case 7:
            {
                int len = in.readInt();
                if (len < 0 || len > MAX_NBT_BYTES) throw new IOException("Invalid byte array size");
                byte[] bytes = new byte[len];
                in.readFully(bytes);
                return new NbtByteArray(bytes);
            }
            case 8: return new NbtString(in.readUTF());
            case 9:
            {
                int childType = in.readUnsignedByte();
                int count = in.readInt();
                if (count < 0 || count > MAX_NBT_BYTES) throw new IOException("Invalid list size");
                if (childType == 0 && count > 0) throw new IOException("TAG_End list with non-zero count");
                NbtList list = new NbtList();
                for (int i = 0; i < count; ++i)
                {
                    list.addElement(readPayload(in, childType, depth + 1));
                }
                return list;
            }
            case 10:
            {
                NbtCompound compound = new NbtCompound();
                while (true)
                {
                    int childType = in.readUnsignedByte();
                    if (childType == 0) break;
                    String childName = in.readUTF();
                    compound.put(childName, readPayload(in, childType, depth + 1));
                }
                return compound;
            }
            case 11:
            {
                int len = in.readInt();
                if (len < 0 || len > MAX_NBT_BYTES / 4L) throw new IOException("Invalid int array size");
                int[] ints = new int[len];
                for (int i = 0; i < len; ++i) ints[i] = in.readInt();
                return new NbtIntArray(ints);
            }
            case 12:
            {
                int len = in.readInt();
                if (len < 0 || len > MAX_NBT_BYTES / 8L) throw new IOException("Invalid long array size");
                long[] longs = new long[len];
                for (int i = 0; i < len; ++i) longs[i] = in.readLong();
                return new NbtLongArray(longs);
            }
            default:
                throw new IOException("Unknown NBT tag type: " + type);
        }
    }

    private static final class VolumeGuard
    {
        private final long maxVolume;
        private long remaining;

        private VolumeGuard(long maxVolume)
        {
            this.maxVolume = maxVolume;
            this.remaining = maxVolume;
        }

        private void consumeRegionVolume(long sx, long sy, long sz) throws VolumeExceededException
        {
            if (sx == 0L || sy == 0L || sz == 0L)
            {
                return;
            }

            if (sx > this.remaining || sy > this.remaining / sx)
            {
                throw new VolumeExceededException();
            }

            long xy = sx * sy;

            if (sz > this.remaining / xy)
            {
                throw new VolumeExceededException();
            }

            this.remaining -= xy * sz;
        }

        private void checkSingleVolume(long w, long h, long l) throws VolumeExceededException
        {
            if (w > this.maxVolume || h > this.maxVolume / w)
            {
                throw new VolumeExceededException();
            }

            long wh = w * h;

            if (l > this.maxVolume / wh)
            {
                throw new VolumeExceededException();
            }
        }
    }

    private static final class VolumeExceededException extends IOException
    {
        private static final long serialVersionUID = 1L;
    }

    private static final class LimitedInputStream extends FilterInputStream
    {
        private final long limit;
        private final BooleanSupplier cancelled;
        private long count;

        LimitedInputStream(InputStream in, long limit, BooleanSupplier cancelled)
        {
            super(in);
            this.limit = limit;
            this.cancelled = cancelled;
        }

        @Override
        public int read() throws IOException
        {
            if (this.cancelled.getAsBoolean())
            {
                throw new IOException("NBT read cancelled");
            }

            int value = super.read();

            if (value >= 0 && ++this.count > this.limit)
            {
                throw new IOException("NBT size limit exceeded");
            }

            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException
        {
            if (this.cancelled.getAsBoolean())
            {
                throw new IOException("NBT read cancelled");
            }

            int read = super.read(bytes, offset, length);

            if (read > 0 && (this.count += read) > this.limit)
            {
                throw new IOException("NBT size limit exceeded");
            }

            return read;
        }
    }
}
