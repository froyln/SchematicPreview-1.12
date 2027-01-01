package dev.froyln.schematicpreview.render;

import malilib.render.RenderContext;
import org.lwjgl.opengl.GL11;
import malilib.gui.util.ScreenContext;
import malilib.render.ShapeRenderUtils;
import malilib.render.text.StyledTextLine;
import malilib.render.text.TextRenderer;
import malilib.util.StringUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import net.minecraft.client.render.vertex.Tesselator;

/** FBO-blit, 2D texture-blit, GUI-scale cache, and placeholder helpers shared by preview widgets and caches. */
public final class PreviewRenderUtils
{
    private static int cachedDisplayWidth = -1;
    private static int cachedDisplayHeight = -1;
    private static int cachedGuiScaleSetting = -1;
    private static boolean cachedUnicode;
    private static int cachedScaleFactor = 1;

    private PreviewRenderUtils()
    {
    }

    /** Cached equivalent of {@code new ScaledResolution(mc).getScaleFactor()} without per-call allocation. */
    public static int getGuiScaleFactor(Minecraft mc)
    {
        int width = mc.width;
        int height = mc.height;
        int guiScale = mc.options.guiScale;
        boolean unicode = mc.isUnicode();

        if (width != cachedDisplayWidth || height != cachedDisplayHeight ||
            guiScale != cachedGuiScaleSetting || unicode != cachedUnicode)
        {
            cachedScaleFactor = Math.max(1, new Window(mc).getScale());
            cachedDisplayWidth = width;
            cachedDisplayHeight = height;
            cachedGuiScaleSetting = guiScale;
            cachedUnicode = unicode;
        }

        return cachedScaleFactor;
    }

    /** Blits the full extent of {@code fbo}'s color texture at {@code (x, y, width, height)}. */
    public static void blitFramebuffer(RenderTarget fbo, int x, int y, int width, int height, float z)
    {
        blitFramebuffer(fbo, x, y, width, height, fbo.viewWidth, fbo.viewHeight, z);
    }

    /**
     * Blits only the {@code (usedWidth, usedHeight)} sub-rectangle of {@code fbo} that was
     * rendered into - for a shared grow-only FBO, which can be larger than the viewport.
     */
    public static void blitFramebuffer(RenderTarget fbo, int x, int y, int width, int height, int usedWidth, int usedHeight, float z)
    {
        double maxU = usedWidth / (double) fbo.viewWidth;
        double maxV = usedHeight / (double) fbo.viewHeight;
        blitTexture(fbo.colorTextureId, x, y, width, height, maxU, maxV, z);
    }

    /** Blits a bottom-left-origin GL color texture (e.g., copied from an FBO) at {@code (x, y, width, height)}. */
    public static void blitTexture(int textureId, int x, int y, int width, int height, float z)
    {
        blitTexture(textureId, x, y, width, height, 1.0, 1.0, z);
    }

    /**
     * Blits a top-left-origin RGBA texture (uploaded from a {@link java.awt.image.BufferedImage})
     * centered inside {@code (x, y, width, height)} while preserving its aspect ratio.
     */
    public static void blitTopOriginFitted(int textureId, int texWidth, int texHeight,
                                           int x, int y, int width, int height, float z)
    {
        if (texWidth <= 0 || texHeight <= 0 || width <= 0 || height <= 0)
        {
            return;
        }

        float scale = Math.min((float) width / texWidth, (float) height / texHeight);
        int drawWidth = Math.max(1, Math.round(texWidth * scale));
        int drawHeight = Math.max(1, Math.round(texHeight * scale));
        int drawX = x + (width - drawWidth) / 2;
        int drawY = y + (height - drawHeight) / 2;

        GlStateManager.enableTexture();
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color4f(1f, 1f, 1f, 1f);
        GlStateManager.bindTexture(textureId);

        Tesselator tessellator = Tesselator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormat.POSITION_TEX);
        buffer.vertex(drawX, drawY + drawHeight, z).texture(0.0, 1.0).nextVertex();
        buffer.vertex(drawX + drawWidth, drawY + drawHeight, z).texture(1.0, 1.0).nextVertex();
        buffer.vertex(drawX + drawWidth, drawY, z).texture(1.0, 0.0).nextVertex();
        buffer.vertex(drawX, drawY, z).texture(0.0, 0.0).nextVertex();
        tessellator.end();

        GlStateManager.disableBlend();
        GlStateManager.clearColor();
    }

    private static void blitTexture(int textureId, int x, int y, int width, int height, double maxU, double maxV, float z)
    {
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color4f(1f, 1f, 1f, 1f);
        GlStateManager.enableTexture();
        GlStateManager.bindTexture(textureId);

        Tesselator tessellator = Tesselator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormat.POSITION_TEX);
        buffer.vertex(x, y + height, z).texture(0.0, 0.0).nextVertex();
        buffer.vertex(x + width, y + height, z).texture(maxU, 0.0).nextVertex();
        buffer.vertex(x + width, y, z).texture(maxU, maxV).nextVertex();
        buffer.vertex(x, y, z).texture(0.0, maxV).nextVertex();
        tessellator.end();

        GlStateManager.disableBlend();
    }

    public static void renderPlaceholder(int x, int y, int width, int height, float z, String translationKey, ScreenContext ctx)
    {
        ShapeRenderUtils.renderRectangle(x, y, z, width, height, 0x80000000, RenderContext.DUMMY);
        String text = StringUtils.translate(translationKey);
        TextRenderer textRenderer = TextRenderer.INSTANCE;
        int textX = x + Math.max(0, (width - textRenderer.getRenderWidth(text)) / 2);
        int textY = y + Math.max(0, (height - textRenderer.getFontHeight()) / 2);
        textRenderer.renderLine(textX, textY, z + 1f, 0xFFFFFFFF, true, StyledTextLine.unParsed(text), ctx);
    }
}
