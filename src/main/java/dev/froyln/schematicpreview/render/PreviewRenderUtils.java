package dev.froyln.schematicpreview.render;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.shader.Framebuffer;

import fi.dy.masa.malilib.gui.util.ScreenContext;
import fi.dy.masa.malilib.render.ShapeRenderUtils;
import fi.dy.masa.malilib.render.text.StyledTextLine;
import fi.dy.masa.malilib.render.text.TextRenderer;
import fi.dy.masa.malilib.util.StringUtils;

/** FBO-blit and placeholder helpers shared by {@code PreviewWidget} and {@code PreviewCache}. */
public final class PreviewRenderUtils
{
    private static int adjustmentProgram = -1;

    private PreviewRenderUtils()
    {
    }

    /** Blits the full extent of {@code fbo}'s color texture at {@code (x, y, width, height)}. */
    public static void blitFramebuffer(Framebuffer fbo, int x, int y, int width, int height, float z)
    {
        blitFramebuffer(fbo, x, y, width, height, fbo.framebufferWidth, fbo.framebufferHeight, z);
    }

    public static void blitFramebuffer(Framebuffer fbo, int x, int y, int width, int height, float z, float brightness, float gamma)
    {
        blitFramebuffer(fbo, x, y, width, height, fbo.framebufferWidth, fbo.framebufferHeight, z, brightness, gamma);
    }

    /**
     * Blits only the {@code (usedWidth, usedHeight)} sub-rectangle of {@code fbo} that was
     * rendered into - for the shared grow-only FBO, which can be larger than the viewport.
     */
    public static void blitFramebuffer(Framebuffer fbo, int x, int y, int width, int height, int usedWidth, int usedHeight, float z)
    {
        blitFramebuffer(fbo, x, y, width, height, usedWidth, usedHeight, z, 1f, 1f);
    }

    public static void blitFramebuffer(Framebuffer fbo, int x, int y, int width, int height, int usedWidth, int usedHeight, float z,
                                       float brightness, float gamma)
    {
        int oldProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int program = brightness == 1f && gamma == 1f ? 0 : getAdjustmentProgram();

        if (program != 0)
        {
            GL20.glUseProgram(program);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "image"), 0);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "brightness"), brightness);
            GL20.glUniform1f(GL20.glGetUniformLocation(program, "gamma"), gamma);
        }

        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.enableTexture2D();
        GlStateManager.bindTexture(fbo.framebufferTexture);

        double maxU = usedWidth / (double) fbo.framebufferWidth;
        double maxV = usedHeight / (double) fbo.framebufferHeight;

        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buffer.pos(x, y + height, z).tex(0.0, 0.0).endVertex();
        buffer.pos(x + width, y + height, z).tex(maxU, 0.0).endVertex();
        buffer.pos(x + width, y, z).tex(maxU, maxV).endVertex();
        buffer.pos(x, y, z).tex(0.0, maxV).endVertex();
        tessellator.draw();

        GlStateManager.disableBlend();
        GL20.glUseProgram(oldProgram);
    }

    /** Must be called on the client GL thread; exports use the same readiness gate as the live view. */
    public static boolean isImageAdjustmentAvailable()
    {
        return getAdjustmentProgram() != 0;
    }

    private static int getAdjustmentProgram()
    {
        if (adjustmentProgram >= 0)
        {
            return adjustmentProgram;
        }

        String vertexSource = "#version 120\n" +
                "void main() { gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex; gl_TexCoord[0] = gl_MultiTexCoord0; gl_FrontColor = gl_Color; }";
        String fragmentSource = "#version 120\n" +
                "uniform sampler2D image; uniform float brightness; uniform float gamma;\n" +
                "void main() { vec4 c = texture2D(image, gl_TexCoord[0].st); c.rgb = pow(max(c.rgb, vec3(0.0)), vec3(1.0 / gamma)) * brightness; gl_FragColor = c; }";
        int vertex = compileShader(GL20.GL_VERTEX_SHADER, vertexSource);
        int fragment = compileShader(GL20.GL_FRAGMENT_SHADER, fragmentSource);

        if (vertex == 0 || fragment == 0)
        {
            if (vertex != 0)
            {
                GL20.glDeleteShader(vertex);
            }

            if (fragment != 0)
            {
                GL20.glDeleteShader(fragment);
            }

            adjustmentProgram = 0;
            return 0;
        }

        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vertex);
        GL20.glAttachShader(program, fragment);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(vertex);
        GL20.glDeleteShader(fragment);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE)
        {
            GL20.glDeleteProgram(program);
            program = 0;
        }

        adjustmentProgram = program;
        return adjustmentProgram;
    }

    private static int compileShader(int type, String source)
    {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);

        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE)
        {
            GL20.glDeleteShader(shader);
            return 0;
        }

        return shader;
    }

    public static java.awt.image.BufferedImage adjustImage(java.awt.image.BufferedImage image, float brightness, float gamma)
    {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
        double exponent = 1.0 / gamma;

        for (int i = 0; i < pixels.length; i++)
        {
            int pixel = pixels[i];
            int red = adjustChannel((pixel >>> 16) & 0xFF, exponent, brightness);
            int green = adjustChannel((pixel >>> 8) & 0xFF, exponent, brightness);
            int blue = adjustChannel(pixel & 0xFF, exponent, brightness);
            pixels[i] = (pixel & 0xFF000000) | (red << 16) | (green << 8) | blue;
        }

        image.setRGB(0, 0, width, height, pixels, 0, width);
        return image;
    }

    private static int adjustChannel(int channel, double exponent, float brightness)
    {
        return (int) Math.min(255, Math.round(Math.pow(channel / 255.0, exponent) * brightness * 255.0));
    }

    public static void renderPlaceholder(int x, int y, int width, int height, float z, String translationKey, ScreenContext ctx)
    {
        ShapeRenderUtils.renderRectangle(x, y, z, width, height, 0x80000000);
        String text = StringUtils.translate(translationKey);
        TextRenderer textRenderer = TextRenderer.INSTANCE;
        int textX = x + Math.max(0, (width - textRenderer.getRenderWidth(text)) / 2);
        int textY = y + Math.max(0, (height - textRenderer.getFontHeight()) / 2);
        textRenderer.renderLine(textX, textY, z + 1f, 0xFFFFFFFF, true, StyledTextLine.of(text), ctx);
    }
}
