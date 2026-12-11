import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.File;
import java.nio.file.Files;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;

import dev.froyln.schematicpreview.gui.GifSequenceWriter;

public final class GifSequenceCheck
{
    public static void main(String[] args) throws Exception
    {
        File gif = args.length == 0
                ? Files.createTempFile("schematicpreview-gif-check", ".gif").toFile()
                : new File(args[0]);

        if (args.length == 0)
        {
            gif.deleteOnExit();
        }

        try (GifSequenceWriter writer = new GifSequenceWriter(gif, 10))
        {
            writer.write(frameWithAlphaCases());
            writer.write(transparentBlueFrame());
        }

        ImageReader reader = ImageIO.getImageReadersBySuffix("gif").next();

        try (ImageInputStream input = ImageIO.createImageInputStream(gif))
        {
            reader.setInput(input);
            assert reader.getNumImages(true) == 2;
            BufferedImage first = reader.read(0);
            assert (first.getRGB(0, 0) >>> 24) == 0;
            assert first.getRGB(1, 0) == Color.RED.getRGB();
            // Alpha 10 is below the 26 cutoff: transparent, not a solid fringe pixel.
            assert (first.getRGB(0, 1) >>> 24) == 0;
            // Java 8's GIF reader misapplies transparency to this palette slot when
            // decoding the frame, so verify the encoded slot's actual palette color.
            IndexColorModel firstPalette = (IndexColorModel) first.getColorModel();
            assert firstPalette.getRGB(227) == 0xFFFF00FF;
            BufferedImage second = reader.read(1);
            assert (second.getRGB(0, 0) >>> 24) == 0;
            assert second.getRGB(1, 0) == Color.BLUE.getRGB();

            IIOMetadata firstMetadata = reader.getImageMetadata(0);
            org.w3c.dom.Node root = firstMetadata.getAsTree(firstMetadata.getNativeMetadataFormatName());
            org.w3c.dom.Node control = find(root, "GraphicControlExtension");
            assert "10".equals(attr(control, "delayTime"));
            assert "TRUE".equals(attr(control, "transparentColorFlag"));
            int transparentIndex = Integer.parseInt(attr(control, "transparentColorIndex"));
            assert first.getColorModel() instanceof IndexColorModel;
            assert ((IndexColorModel) first.getColorModel()).getTransparentPixel() == transparentIndex;
            // Restore-to-background is what keeps rotation frames from leaving trails.
            assert "restoreToBackgroundColor".equals(attr(control, "disposalMethod"));
            org.w3c.dom.Node extension = find(root, "ApplicationExtension");
            assert "NETSCAPE".equals(attr(extension, "applicationID"));
            assert "2.0".equals(attr(extension, "authenticationCode"));
            byte[] loop = (byte[]) ((javax.imageio.metadata.IIOMetadataNode) extension).getUserObject();
            assert loop.length == 3 && loop[0] == 1 && loop[1] == 0 && loop[2] == 0;

            IIOMetadata secondMetadata = reader.getImageMetadata(1);
            org.w3c.dom.Node secondRoot = secondMetadata.getAsTree(secondMetadata.getNativeMetadataFormatName());
            org.w3c.dom.Node secondControl = find(secondRoot, "GraphicControlExtension");
            assert "restoreToBackgroundColor".equals(attr(secondControl, "disposalMethod"));
            assert "TRUE".equals(attr(secondControl, "transparentColorFlag"));
            assert "0".equals(attr(secondControl, "transparentColorIndex"));
        }
        finally
        {
            reader.dispose();
        }

        if (args.length > 1)
        {
            try (GifSequenceWriter writer = new GifSequenceWriter(new File(args[1]), 10))
            {
                BufferedImage opaque = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
                writer.write(opaque);
                writer.write(transparentBlueFrame());
            }
        }
    }

    private static String attr(org.w3c.dom.Node node, String name)
    {
        return node.getAttributes().getNamedItem(name).getNodeValue();
    }

    private static BufferedImage transparentBlueFrame()
    {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1, 0, Color.BLUE.getRGB());
        return image;
    }

    private static BufferedImage frameWithAlphaCases()
    {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x00000000);
        image.setRGB(1, 0, 0xFFFF0000);
        image.setRGB(0, 1, 0x0A0000FF);
        image.setRGB(1, 1, 0x20FF00FF);
        return image;
    }

    private static org.w3c.dom.Node find(org.w3c.dom.Node root, String name)
    {
        if (name.equals(root.getNodeName()))
        {
            return root;
        }

        org.w3c.dom.NodeList children = root.getChildNodes();

        for (int i = 0; i < children.getLength(); i++)
        {
            org.w3c.dom.Node found = find(children.item(i), name);

            if (found != null)
            {
                return found;
            }
        }

        return null;
    }
}
