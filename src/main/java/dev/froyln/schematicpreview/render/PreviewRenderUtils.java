package dev.froyln.schematicpreview.render;

import org.lwjgl.opengl.GL11;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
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
        int width = mc.displayWidth;
        int height = mc.displayHeight;
        int guiScale = mc.gameSettings.guiScale;
        boolean unicode = mc.isUnicode();

        if (width != cachedDisplayWidth || height != cachedDisplayHeight ||
            guiScale != cachedGuiScaleSetting || unicode != cachedUnicode)
        {
            cachedScaleFactor = Math.max(1, new ScaledResolution(mc).getScaleFactor());
            cachedDisplayWidth = width;
            cachedDisplayHeight = height;
            cachedGuiScaleSetting = guiScale;
            cachedUnicode = unicode;
        }

        return cachedScaleFactor;
    }

    /** Blits the full extent of {@code fbo}'s color texture at {@code (x, y, width, height)}. */
    public static void blitFramebuffer(Framebuffer fbo, int x, int y, int width, int height, float z)
    {
        blitFramebuffer(fbo, x, y, width, height, fbo.framebufferWidth, fbo.framebufferHeight, z);
    }

    /**
     * Blits only the {@code (usedWidth, usedHeight)} sub-rectangle of {@code fbo} that was
     * rendered into - for a shared grow-only FBO, which can be larger than the viewport.
     */
    public static void blitFramebuffer(Framebuffer fbo, int x, int y, int width, int height, int usedWidth, int usedHeight, float z)
    {
        double maxU = usedWidth / (double) fbo.framebufferWidth;
        double maxV = usedHeight / (double) fbo.framebufferHeight;
        blitTexture(fbo.framebufferTexture, x, y, width, height, maxU, maxV, z);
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

        GlStateManager.enableTexture2D();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.bindTexture(textureId);

        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buffer.pos(drawX, drawY + drawHeight, z).tex(0.0, 1.0).endVertex();
        buffer.pos(drawX + drawWidth, drawY + drawHeight, z).tex(1.0, 1.0).endVertex();
        buffer.pos(drawX + drawWidth, drawY, z).tex(1.0, 0.0).endVertex();
        buffer.pos(drawX, drawY, z).tex(0.0, 0.0).endVertex();
        tessellator.draw();

        GlStateManager.disableBlend();
        GlStateManager.resetColor();
    }

    private static void blitTexture(int textureId, int x, int y, int width, int height, double maxU, double maxV, float z)
    {
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.enableTexture2D();
        GlStateManager.bindTexture(textureId);

        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buffer.pos(x, y + height, z).tex(0.0, 0.0).endVertex();
        buffer.pos(x + width, y + height, z).tex(maxU, 0.0).endVertex();
        buffer.pos(x + width, y, z).tex(maxU, maxV).endVertex();
        buffer.pos(x, y, z).tex(0.0, maxV).endVertex();
        tessellator.draw();

        GlStateManager.disableBlend();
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
