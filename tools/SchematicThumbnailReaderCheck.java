package dev.froyln.schematicpreview.gui;

import java.awt.image.BufferedImage;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

public class SchematicThumbnailReaderCheck
{
    public static void main(String[] args) throws Exception
    {
        if (args.length > 0)
        {
            BufferedImage image = SchematicThumbnailReader.read(java.nio.file.Paths.get(args[0]));
            assert image != null;
            assert image.getWidth() == 140 && image.getHeight() == 140;
            return;
        }

        Path file = Files.createTempFile("schematic-thumbnail-check", ".litematic");

        try
        {
            writeFixture(file, true, 4);
            BufferedImage image = SchematicThumbnailReader.read(file);
            assert image != null;
            assert image.getWidth() == 2 && image.getHeight() == 2;
            assert image.getRGB(0, 0) == 0xFFFF0000;
            assert image.getRGB(1, 1) == 0xFFFFFFFF;

            writeFixture(file, true, 140 * 140);
            image = SchematicThumbnailReader.read(file);
            assert image != null;
            assert image.getWidth() == 140 && image.getHeight() == 140;

            java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
            assert SchematicThumbnailReader.read(file, () -> reads.incrementAndGet() >= 2) == null;
            assert reads.get() == 2;

            writeFixture(file, false, 0);
            assert SchematicThumbnailReader.read(file) == null;

            writeFixture(file, true, 3);
            assert SchematicThumbnailReader.read(file) == null;

            writeVolumeFixture(file, new int[][] { { 10, 20, -30 }, { 5, 5, 5 } });
            assert SchematicThumbnailReader.exceedsLitematicVolume(file, 6125L, () -> false) == false;
            assert SchematicThumbnailReader.exceedsLitematicVolume(file, 6124L, () -> false) == true;
            assert SchematicThumbnailReader.exceedsLitematicVolume(file, 100L, () -> false) == true;

            writeVolumeFixture(file, new int[][] { { 2000, 2000, 2000 } });
            assert SchematicThumbnailReader.exceedsLitematicVolume(file, 125000L, () -> false) == true;
        }
        finally
        {
            Files.deleteIfExists(file);
        }
    }

    private static void writeVolumeFixture(Path file, int[][] regionSizes) throws Exception
    {
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))
        {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(10);
            out.writeUTF("Regions");
            for (int i = 0; i < regionSizes.length; ++i)
            {
                out.writeByte(10);
                out.writeUTF("Region" + i);
                out.writeByte(10);
                out.writeUTF("Size");
                out.writeByte(3); out.writeUTF("x"); out.writeInt(regionSizes[i][0]);
                out.writeByte(3); out.writeUTF("y"); out.writeInt(regionSizes[i][1]);
                out.writeByte(3); out.writeUTF("z"); out.writeInt(regionSizes[i][2]);
                out.writeByte(0);
                out.writeByte(12); out.writeUTF("BlockStates"); out.writeInt(2); out.writeLong(1L); out.writeLong(2L);
                out.writeByte(0);
            }
            out.writeByte(0);
            out.writeByte(0);
        }
    }

    private static void writeFixture(Path file, boolean hasImage, int imageLength) throws Exception
    {
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))
        {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(10);
            out.writeUTF("Regions");
            out.writeByte(11);
            out.writeUTF("BlockStates");
            out.writeInt(3);
            out.writeInt(1);
            out.writeInt(2);
            out.writeInt(3);
            out.writeByte(12);
            out.writeUTF("LongArray");
            out.writeInt(2);
            out.writeLong(1L);
            out.writeLong(2L);
            out.writeByte(9);
            out.writeUTF("PrimitiveList");
            out.writeByte(5);
            out.writeInt(16384);
            for (int i = 0; i < 16384; ++i) out.writeFloat(i);
            out.writeByte(0);

            out.writeByte(10);
            out.writeUTF("Metadata");
            if (hasImage)
            {
                out.writeByte(11);
                out.writeUTF("PreviewImageData");
                out.writeInt(imageLength);
                for (int i = 0; i < imageLength; ++i)
                {
                    out.writeInt(new int[] { 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFFFF }[i % 4]);
                }
            }
            out.writeByte(0);
            out.writeByte(0);
        }
    }
}
