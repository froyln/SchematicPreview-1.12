package dev.froyln.schematicpreview.gui;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.FileImageOutputStream;

import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Java's built-in GIF sequence encoder with a looping animation header. Frames keep a
 * transparent palette entry, so the exported GIF composites over whatever page shows it.
 */
public final class GifSequenceWriter implements Closeable
{
    /**
     * GIF alpha is binary, so partial alpha collapses at the preview's own visibility
     * threshold: its alpha test is {@code GL_GREATER 0.1}, i.e. alpha above 25/255 survives
     * rendering. Fragments above that keep their colour at full opacity (water and glass stay
     * visible, they just cannot be see-through in a GIF); below it they become the transparent
     * entry instead of a fringe of mip-averaged colour.
     */
    private static final int ALPHA_CUTOFF = 26;
    private final ImageWriter writer;
    private final FileImageOutputStream output;
    private final int delayCentiseconds;
    private boolean firstFrame = true;

    public GifSequenceWriter(File file, int delayCentiseconds) throws IOException
    {
        this.writer = ImageIO.getImageWritersBySuffix("gif").next();
        FileImageOutputStream stream = null;

        try
        {
            stream = new FileImageOutputStream(file);
            this.writer.setOutput(stream);
            this.writer.prepareWriteSequence(null);
        }
        catch (IOException | RuntimeException e)
        {
            this.writer.dispose();

            if (stream != null)
            {
                stream.close();
            }

            throw e;
        }

        this.output = stream;
        this.delayCentiseconds = delayCentiseconds;
    }

    public void write(BufferedImage image) throws IOException
    {
        this.write(image, this.delayCentiseconds);
    }

    public void write(BufferedImage image, int delayCentiseconds) throws IOException
    {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
        boolean hasTransparency = false;

        for (int i = 0; i < pixels.length; i++)
        {
            if (((pixels[i] >>> 24) & 0xFF) >= ALPHA_CUTOFF)
            {
                pixels[i] = 0xFF000000 | (pixels[i] & 0x00FFFFFF);
            }
            else
            {
                pixels[i] = 0x00000000;
                hasTransparency = true;
            }
        }

        byte[] red = new byte[256];
        byte[] green = new byte[256];
        byte[] blue = new byte[256];
        byte[] alpha = new byte[256];
        alpha[0] = 0;

        for (int i = 1; i < 256; i++)
        {
            red[i] = (byte) (((i >> 5) & 7) * 255 / 7);
            green[i] = (byte) (((i >> 2) & 7) * 255 / 7);
            blue[i] = (byte) ((i & 3) * 255 / 3);
            alpha[i] = (byte) 255;
        }

        // Index zero is reserved for transparency, so keep index one as opaque black.
        blue[1] = 0;

        IndexColorModel palette = new IndexColorModel(8, 256, red, green, blue, alpha);
        BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_INDEXED, palette);

        for (int i = 0; i < pixels.length; i++)
        {
            if ((pixels[i] >>> 24) == 0)
            {
                frame.getRaster().setSample(i % width, i / width, 0, 0);
            }
            else
            {
                int color = pixels[i];
                int index = ((color >>> 16) & 0xE0)
                        | ((((color >>> 8) & 0xFF) >>> 5) << 2)
                        | ((color & 0xFF) >>> 6);
                frame.getRaster().setSample(i % width, i / width, 0, Math.max(1, index));
            }
        }

        IIOMetadata metadata = this.writer.getDefaultImageMetadata(new ImageTypeSpecifier(frame), (ImageWriteParam) null);
        String format = metadata.getNativeMetadataFormatName();
        Node root = metadata.getAsTree(format);
        Node control = getNode(root, "GraphicControlExtension");
        // Index zero is reserved for transparent pixels; opaque colors use a 3-3-2 palette.
        // Restore-to-background clears the previous frame's pixels between rotation frames.
        setAttribute(control, "disposalMethod", "restoreToBackgroundColor");
        setAttribute(control, "userInputFlag", "FALSE");
        setAttribute(control, "transparentColorFlag", hasTransparency ? "TRUE" : "FALSE");
        setAttribute(control, "delayTime", Integer.toString(delayCentiseconds));
        setAttribute(control, "transparentColorIndex", "0");

        if (this.firstFrame)
        {
            Node extensions = getNode(root, "ApplicationExtensions");
            javax.imageio.metadata.IIOMetadataNode app = new javax.imageio.metadata.IIOMetadataNode("ApplicationExtension");
            app.setAttribute("applicationID", "NETSCAPE");
            app.setAttribute("authenticationCode", "2.0");
            app.setUserObject(new byte[] { 1, 0, 0 });
            extensions.appendChild(app);
        }

        metadata.setFromTree(format, root);
        this.writer.writeToSequence(new IIOImage(frame, null, metadata), this.writer.getDefaultWriteParam());
        this.firstFrame = false;
    }

    @Override
    public void close() throws IOException
    {
        try
        {
            this.writer.endWriteSequence();
        }
        finally
        {
            this.writer.dispose();
            this.output.close();
        }
    }

    private static Node getNode(Node root, String name)
    {
        NodeList children = root.getChildNodes();

        for (int i = 0; i < children.getLength(); i++)
        {
            if (name.equals(children.item(i).getNodeName()))
            {
                return children.item(i);
            }
        }

        javax.imageio.metadata.IIOMetadataNode node = new javax.imageio.metadata.IIOMetadataNode(name);
        root.appendChild(node);
        return node;
    }

    private static void setAttribute(Node node, String name, String value)
    {
        ((javax.imageio.metadata.IIOMetadataNode) node).setAttribute(name, value);
    }
}
