import java.awt.Color;
import java.awt.image.BufferedImage;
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
        File gif = Files.createTempFile("schematicpreview-gif-check", ".gif").toFile();
        gif.deleteOnExit();

        try (GifSequenceWriter writer = new GifSequenceWriter(gif, 10))
        {
            writer.write(withTransparentPixel(Color.RED));
            writer.write(solid(Color.BLUE));
        }

        ImageReader reader = ImageIO.getImageReadersBySuffix("gif").next();

        try (ImageInputStream input = ImageIO.createImageInputStream(gif))
        {
            reader.setInput(input);
            assert reader.getNumImages(true) == 2;
            BufferedImage first = reader.read(0);
            assert first.getRGB(0, 0) == new Color(13, 13, 13).getRGB();
            assert first.getRGB(1, 0) == Color.RED.getRGB();
            assert (first.getRGB(0, 0) >>> 24) == 255;
            assert reader.read(1).getRGB(0, 0) == Color.BLUE.getRGB();

            IIOMetadata metadata = reader.getImageMetadata(0);
            org.w3c.dom.Node root = metadata.getAsTree(metadata.getNativeMetadataFormatName());
            assert "10".equals(find(root, "GraphicControlExtension").getAttributes().getNamedItem("delayTime").getNodeValue());
            org.w3c.dom.Node extension = find(root, "ApplicationExtension");
            assert "NETSCAPE".equals(extension.getAttributes().getNamedItem("applicationID").getNodeValue());
            assert "2.0".equals(extension.getAttributes().getNamedItem("authenticationCode").getNodeValue());
            byte[] loop = (byte[]) ((javax.imageio.metadata.IIOMetadataNode) extension).getUserObject();
            assert loop.length == 3 && loop[0] == 1 && loop[1] == 0 && loop[2] == 0;
        }
        finally
        {
            reader.dispose();
        }
    }

    private static BufferedImage solid(Color color)
    {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, color.getRGB());
        return image;
    }

    private static BufferedImage withTransparentPixel(Color color)
    {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x00000000);
        image.setRGB(1, 0, color.getRGB());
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
