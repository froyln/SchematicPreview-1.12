package dev.froyln.schematicpreview.gui;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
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

/** Java's built-in GIF sequence encoder with a looping animation header. */
public final class GifSequenceWriter implements Closeable
{
    private final ImageWriter writer;
    private final FileImageOutputStream output;
    private final int delayCentiseconds;
    private boolean firstFrame = true;
    private static final Color BACKGROUND = new Color(13, 13, 13);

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
        BufferedImage opaqueImage = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = opaqueImage.createGraphics();
        graphics.setColor(BACKGROUND);
        graphics.fillRect(0, 0, opaqueImage.getWidth(), opaqueImage.getHeight());
        graphics.setComposite(AlphaComposite.SrcOver);
        graphics.drawImage(image, 0, 0, null);
        graphics.dispose();

        IIOMetadata metadata = this.writer.getDefaultImageMetadata(new ImageTypeSpecifier(opaqueImage), (ImageWriteParam) null);
        String format = metadata.getNativeMetadataFormatName();
        Node root = metadata.getAsTree(format);
        Node control = getNode(root, "GraphicControlExtension");
        setAttribute(control, "disposalMethod", "none");
        setAttribute(control, "userInputFlag", "FALSE");
        setAttribute(control, "transparentColorFlag", "FALSE");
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
        this.writer.writeToSequence(new IIOImage(opaqueImage, null, metadata), this.writer.getDefaultWriteParam());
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
