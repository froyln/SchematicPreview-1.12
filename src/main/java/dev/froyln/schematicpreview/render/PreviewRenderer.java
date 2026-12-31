package dev.froyln.schematicpreview.render;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.lwjgl.opengl.GL11;

import net.minecraft.block.BlockChest;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelLargeChest;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.VertexBufferUploader;
import net.minecraft.client.renderer.WorldVertexBufferUploader;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexBuffer;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;

import fi.dy.masa.litematica.schematic.ISchematic;

/**
 * Owns the tessellated VBOs for one schematic and knows how to draw them into whatever
 * framebuffer the caller has already bound. Interactive instances are shared by every
 * {@code PreviewWidget} showing the same schematic path (see {@code PreviewCache}) so
 * switching between the side panel and fullscreen never re-tessellates.
 */
public class PreviewRenderer
{
    private static final long DEFAULT_BUDGET_NANOS = 3_000_000L;
    private static final int INITIAL_LAYER_BUFFER_INTS = 0x8000; // 128 KiB initial direct buffer per layer
    private static final float TRANSLUCENT_SORT_EPSILON_SQ = 0.01f;

    private static Framebuffer captureFramebuffer;
    private static java.nio.IntBuffer capturePixels;
    private static final java.nio.FloatBuffer OLD_LIGHTMAP_COORDS = org.lwjgl.BufferUtils.createFloatBuffer(16);
    private static final java.nio.IntBuffer CAPTURE_VIEWPORT = org.lwjgl.BufferUtils.createIntBuffer(16);
    private static final java.nio.IntBuffer CAPTURE_SCISSOR = org.lwjgl.BufferUtils.createIntBuffer(16);
    private static final BufferBuilder CHEST_BUFFER = new BufferBuilder(512);
    private static final Map<String, Boolean> HAS_TESR_BY_ID = new HashMap<>();

    private SchematicBlockAccess access;
    private List<BlockPos> tileEntityPositions;
    // Suppress repeated failures or non-rendered tile entities at the affected position.
    private final Set<BlockPos> failedTileEntities = new HashSet<>();

    private int regionIndex;
    private long cursor;
    private boolean tessellationDone;
    private boolean keepTranslucentBuffer = true;

    private final EnumMap<BlockRenderLayer, BufferBuilder> buildingBuffers = new EnumMap<>(BlockRenderLayer.class);
    private final EnumMap<BlockRenderLayer, VertexBuffer> vbos = new EnumMap<>(BlockRenderLayer.class);
    private static final VertexBufferUploader VERTEX_UPLOADER = new VertexBufferUploader();
    private BufferBuilder translucentBuffer;
    private float sortedCameraX = Float.NaN;
    private float sortedCameraY = Float.NaN;
    private float sortedCameraZ = Float.NaN;
    private final ModelChest singleChestModel = new ModelChest();
    private final ModelChest doubleChestModel = new ModelLargeChest();
    private static final ResourceLocation CHEST_TEXTURE = new ResourceLocation("textures/entity/chest/normal.png");
    private static final ResourceLocation DOUBLE_CHEST_TEXTURE = new ResourceLocation("textures/entity/chest/normal_double.png");
    private static final ResourceLocation TRAPPED_CHEST_TEXTURE = new ResourceLocation("textures/entity/chest/trapped.png");
    private static final ResourceLocation DOUBLE_TRAPPED_CHEST_TEXTURE = new ResourceLocation("textures/entity/chest/trapped_double.png");

    public void setup(ISchematic schematic)
    {
        this.setup(schematic, true);
    }

    public void setup(ISchematic schematic, boolean keepTranslucentBuffer)
    {
        this.access = new SchematicBlockAccess(schematic);
        this.failedTileEntities.clear();
        this.tileEntityPositions = this.access.getTileEntityPositions();
        this.regionIndex = 0;
        this.cursor = 0;
        this.keepTranslucentBuffer = keepTranslucentBuffer;
        this.tessellationDone = this.access.getRegionCount() == 0;
    }

    public boolean isTessellationDone()
    {
        return this.tessellationDone;
    }

    public net.minecraft.util.math.Vec3d getCenter()
    {
        Vec3i size = this.access.getBoxSize();
        BlockPos boxMin = this.access.getBoxMin();

        return new net.minecraft.util.math.Vec3d(boxMin.getX() + size.getX() / 2.0,
                                                  boxMin.getY() + size.getY() / 2.0,
                                                  boxMin.getZ() + size.getZ() / 2.0);
    }

    /**
     * Distance at which the bounding diagonal fits inside both the vertical and the
     * aspect-derived horizontal FOV (the narrower one clips corners on tall widgets otherwise).
     */
    public double getDefaultDistance(double fovYDegrees, double aspect)
    {
        Vec3i size = this.access.getBoxSize();
        double diagonal = Math.sqrt(size.getX() * (double) size.getX() + size.getY() * (double) size.getY() + size.getZ() * (double) size.getZ());
        double halfDiagonal = diagonal / 2.0;

        double halfFovY = Math.toRadians(fovYDegrees) / 2.0;
        double halfFovX = Math.atan(Math.tan(halfFovY) * aspect);

        double distanceForY = halfDiagonal / Math.sin(halfFovY);
        double distanceForX = halfDiagonal / Math.sin(halfFovX);

        return Math.max(3.0, Math.max(distanceForY, distanceForX) * 1.1);
    }

    public void tick()
    {
        this.tick(DEFAULT_BUDGET_NANOS);
    }

    /**
     * Advances tessellation within a wall-clock nanosecond budget. Returns {@code true} once
     * tessellation and VBO upload have finished.
     */
    public boolean tick(long budgetNanos)
    {
        if (this.tessellationDone)
        {
            return true;
        }

        Minecraft mc = Minecraft.getMinecraft();
        BlockRendererDispatcher dispatcher = mc.getBlockRendererDispatcher();
        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
        long deadline = System.nanoTime() + Math.max(1L, budgetNanos);
        int nonAirSinceCheck = 0;
        int airSinceCheck = 0;
        int regionCount = this.access.getRegionCount();

        while (this.regionIndex < regionCount)
        {
            Vec3i size = this.access.getRegionSize(this.regionIndex);
            int sizeX = size.getX();
            int sizeY = size.getY();
            long volume = (long) sizeX * sizeY * size.getZ();

            if (this.cursor >= volume)
            {
                ++this.regionIndex;
                this.cursor = 0;
                continue;
            }

            BlockPos regionMin = this.access.getRegionMin(this.regionIndex);
            int minX = regionMin.getX();
            int minY = regionMin.getY();
            int minZ = regionMin.getZ();

            while (this.cursor < volume)
            {
                long index = this.cursor++;
                int x = (int) (index % sizeX);
                index /= sizeX;
                int y = (int) (index % sizeY);
                int z = (int) (index / sizeY);

                int wx = minX + x;
                int wy = minY + y;
                int wz = minZ + z;
                IBlockState state = this.access.getRenderState(this.regionIndex, wx, wy, wz, x, y, z);

                if (state == null || state.getBlock() == net.minecraft.init.Blocks.AIR)
                {
                    if (++airSinceCheck >= 4096)
                    {
                        airSinceCheck = 0;
                        if (System.nanoTime() >= deadline)
                        {
                            return false;
                        }
                    }

                    continue;
                }

                mutablePos.setPos(wx, wy, wz);
                BlockRenderLayer layer = state.getBlock().getRenderLayer();
                BufferBuilder buffer = this.buildingBuffers.get(layer);

                if (buffer == null)
                {
                    buffer = new BufferBuilder(INITIAL_LAYER_BUFFER_INTS);
                    buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
                    this.buildingBuffers.put(layer, buffer);
                }

                dispatcher.renderBlock(state, mutablePos, this.access, buffer);

                if (++nonAirSinceCheck >= 32)
                {
                    nonAirSinceCheck = 0;
                    if (System.nanoTime() >= deadline)
                    {
                        return false;
                    }
                }
            }

            ++this.regionIndex;
            this.cursor = 0;
        }

        if (this.regionIndex >= regionCount)
        {
            this.upload();
            this.tessellationDone = true;
        }

        return this.tessellationDone;
    }

    private void upload()
    {
        for (Map.Entry<BlockRenderLayer, BufferBuilder> entry : this.buildingBuffers.entrySet())
        {
            BufferBuilder buffer = entry.getValue();
            buffer.finishDrawing();

            if (buffer.getVertexCount() <= 0)
            {
                buffer.reset();
                continue;
            }

            VertexBuffer vbo = new VertexBuffer(DefaultVertexFormats.BLOCK);

            if (entry.getKey() == BlockRenderLayer.TRANSLUCENT && this.keepTranslucentBuffer && buffer.getVertexCount() > 4)
            {
                // Keep the original quad data so the translucent layer can be sorted
                // again from each camera position. VertexBufferUploader resets its builder.
                this.translucentBuffer = buffer;
                vbo.bufferData(buffer.getByteBuffer());
            }
            else
            {
                VERTEX_UPLOADER.setVertexBuffer(vbo);
                VERTEX_UPLOADER.draw(buffer);
            }

            this.vbos.put(entry.getKey(), vbo);
        }

        this.buildingBuffers.clear();
    }

    public void draw(int width, int height, double fov, float yRot, float xRot, double distance,
                      double targetX, double targetY, double targetZ, boolean renderTileEntities, boolean transparentBackground)
    {
        this.draw(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                  renderTileEntities, transparentBackground, 0.0, 0.0, 1.0, 15f, false);
    }

    public void draw(int width, int height, double fov, float yRot, float xRot, double distance,
                     double targetX, double targetY, double targetZ, boolean renderTileEntities,
                     boolean transparentBackground, float brightness, boolean gammaOverride)
    {
        this.draw(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                  renderTileEntities, transparentBackground, 0.0, 0.0, 1.0, brightness, gammaOverride);
    }

    private void draw(int width, int height, double fov, float yRot, float xRot, double distance,
                      double targetX, double targetY, double targetZ, boolean renderTileEntities, boolean transparentBackground,
                      double cropCenterX, double cropCenterY, double cropHeight, float brightness, boolean gammaOverride)
    {
        boolean clipped = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        if (clipped) GL11.glDisable(GL11.GL_SCISSOR_TEST);

        try
        {
            this.drawScene(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                    renderTileEntities, transparentBackground, cropCenterX, cropCenterY, cropHeight, brightness, gammaOverride);
        }
        finally
        {
            if (clipped) GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
    }

    private void drawScene(int width, int height, double fov, float yRot, float xRot, double distance,
                           double targetX, double targetY, double targetZ, boolean renderTileEntities, boolean transparentBackground,
                           double cropCenterX, double cropCenterY, double cropHeight, float brightness, boolean gammaOverride)
    {
        Vec3i size = this.access.getBoxSize();
        double diagonal = Math.sqrt(size.getX() * (double) size.getX() + size.getY() * (double) size.getY() + size.getZ() * (double) size.getZ());
        OLD_LIGHTMAP_COORDS.clear();
        GlStateManager.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GL11.glGetFloat(GL11.GL_CURRENT_TEXTURE_COORDS, OLD_LIGHTMAP_COORDS);
        float oldLightmapS = OLD_LIGHTMAP_COORDS.get(0);
        float oldLightmapT = OLD_LIGHTMAP_COORDS.get(1);
        int oldLightmapTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean oldLightmapTextureEnabled = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);

        // Opaque clear: the FBO is blitted with blending on, alpha 0 would let the world behind
        // the GUI show through. Only captureImage() wants the transparent clear.
        GlStateManager.viewport(0, 0, width, height);
        GlStateManager.colorMask(true, true, true, true);
        GlStateManager.depthMask(true);
        GlStateManager.clearColor(transparentBackground ? 0f : 0.05f, transparentBackground ? 0f : 0.05f, transparentBackground ? 0f : 0.05f, transparentBackground ? 0f : 1f);
        GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.pushMatrix();
        GlStateManager.loadIdentity();
        // Crop fractions are measured in source-view heights. An off-axis frustum
        // preserves the original view at every depth, unlike shifting/dollying the camera.
        double near = 0.05;
        double fullHeight = 2.0 * near * Math.tan(Math.toRadians(fov) / 2.0);
        double halfHeight = fullHeight * cropHeight / 2.0;
        double halfWidth = halfHeight * width / height;
        double centerX = fullHeight * cropCenterX;
        double centerY = fullHeight * cropCenterY;
        GL11.glFrustum(centerX - halfWidth, centerX + halfWidth, centerY - halfHeight, centerY + halfHeight,
                       near, Math.max(16.0, distance + diagonal + this.getCenter().distanceTo(
                               new net.minecraft.util.math.Vec3d(targetX, targetY, targetZ))));

        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.pushMatrix();
        GlStateManager.loadIdentity();
        GlStateManager.translate(0.0, 0.0, -distance);
        GlStateManager.rotate(xRot, 1f, 0f, 0f);
        GlStateManager.rotate(yRot, 0f, 1f, 0f);
        GlStateManager.translate(-targetX, -targetY, -targetZ);

        // Pin every GL state this depends on; callers (GUI frame, capture) leave arbitrary state.
        GlStateManager.disableFog();
        GlStateManager.disableColorMaterial();
        GlStateManager.disableRescaleNormal();
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.S);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.T);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.R);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.Q);
        GlStateManager.colorMask(true, true, true, true);
        GlStateManager.depthFunc(GL11.GL_LEQUAL);
        GlStateManager.disableBlend();
        GlStateManager.enableAlpha();
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1f);
        RenderHelper.disableStandardItemLighting();
        GlStateManager.enableDepth();
        GlStateManager.depthMask(true);
        GlStateManager.enableCull();
        GlStateManager.enableTexture2D();
        GlStateManager.color(1f, 1f, 1f, 1f);
        Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);

        // Tile entity renderers sample the lightmap unit unconditionally; a 1x1 white texture
        // there is the full-bright identity. Must switch units via GlStateManager (it caches
        // per-unit state), never the raw OpenGlHelper.setActiveTexture - see docs/development.md Gotchas.
        GlStateManager.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GlStateManager.enableTexture2D();
        GlStateManager.bindTexture(getSchematicLightmapTexture(brightness, gammaOverride));
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240f, 240f);
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);

        this.drawLayer(BlockRenderLayer.SOLID);
        this.drawLayer(BlockRenderLayer.CUTOUT_MIPPED);
        // CUTOUT (torches, redstone) must not sample the atlas mipmaps, like vanilla terrain.
        if (this.vbos.containsKey(BlockRenderLayer.CUTOUT))
        {
            TextureMap atlas = Minecraft.getMinecraft().getTextureMapBlocks();
            atlas.setBlurMipmap(false, false);

            try
            {
                this.drawLayer(BlockRenderLayer.CUTOUT);
            }
            finally
            {
                atlas.restoreLastBlurMipmap();
            }
        }

        // Opaque tile models must write depth before glass/water blend over them.
        if (renderTileEntities && this.tileEntityPositions.isEmpty() == false)
        {
            this.drawTileEntities();
            this.resetTileEntityState();
            Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
        }

        if (this.vbos.containsKey(BlockRenderLayer.TRANSLUCENT))
        {
            GlStateManager.enableBlend();
            // Alpha factors composite ("over"); (ONE, ZERO) would overwrite an opaque block's alpha
            // on a transparent capture.
            GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            GlStateManager.depthMask(false);
            this.sortTranslucentQuads(targetX, targetY, targetZ, distance, yRot, xRot);
            this.drawLayer(BlockRenderLayer.TRANSLUCENT);
            GlStateManager.depthMask(true);
            GlStateManager.disableBlend();
        }

        // drawLayer() invalidated the cached current color.
        GlStateManager.color(1f, 1f, 1f, 1f);

        // Restore GUI state after the geometry passes.
        GlStateManager.disableLighting();
        GlStateManager.disableRescaleNormal();
        GlStateManager.disableBlend();
        GlStateManager.disableAlpha();
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.S);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.T);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.R);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.Q);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.enableTexture2D();
        Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);

        GlStateManager.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GlStateManager.bindTexture(oldLightmapTexture);
        if (oldLightmapTextureEnabled) GlStateManager.enableTexture2D();
        else GlStateManager.disableTexture2D();
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, oldLightmapS, oldLightmapT);
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);

        GlStateManager.disableCull();
        GlStateManager.disableDepth();
        GlStateManager.color(1f, 1f, 1f, 1f);

        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.popMatrix();
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.popMatrix();
    }

    // One lightmap texel is sampled because schematic vertices use the full-bright
    // light coordinate; brightness and gamma therefore act in Minecraft's lightmap stage.
    private static int schematicLightmapTexture = -1;
    private static int lastLightmapValue = -1;
    private static final java.nio.ByteBuffer LIGHTMAP_PIXEL = org.lwjgl.BufferUtils.createByteBuffer(4);

    private static int getSchematicLightmapTexture(float brightness, boolean gammaOverride)
    {
        if (schematicLightmapTexture < 0)
        {
            schematicLightmapTexture = GlStateManager.generateTexture();
            GlStateManager.bindTexture(schematicLightmapTexture);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 1, 1, 0, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
            lastLightmapValue = -1;
        }

        GlStateManager.bindTexture(schematicLightmapTexture);
        float level = Math.max(0f, Math.min(15f, brightness)) / 15f;

        if (gammaOverride)
        {
            // Vanilla's lightmap gamma blend (EntityRenderer.updateLightmap, gamma=1).
            level = 1f - (float) Math.pow(1f - level, 4.0);
        }

        int value = Math.max(0, Math.min(255, Math.round(level * 255f)));

        if (value != lastLightmapValue)
        {
            LIGHTMAP_PIXEL.clear();
            LIGHTMAP_PIXEL.put((byte) value).put((byte) value).put((byte) value).put((byte) 255).flip();
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, LIGHTMAP_PIXEL);
            lastLightmapValue = value;
        }

        return schematicLightmapTexture;
    }

    /**
     * Renders one frame into a throwaway FBO with a transparent clear and reads it back as a
     * background-free image. Caller must have called {@link #tick()} this frame.
     */
    public java.awt.image.BufferedImage captureImage(int width, int height, double fov, float yRot, float xRot, double distance,
                                                       double targetX, double targetY, double targetZ, boolean renderTileEntities)
    {
        return this.captureImage(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ, renderTileEntities, true);
    }

    public java.awt.image.BufferedImage captureImage(int width, int height, double fov, float yRot, float xRot, double distance,
                                                       double targetX, double targetY, double targetZ, boolean renderTileEntities,
                                                       boolean transparentBackground)
    {
        return this.captureImage(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                                 renderTileEntities, transparentBackground, 0.0, 0.0, 1.0);
    }

    /** Crop center and height are normalized by the full source-view height. */
    public java.awt.image.BufferedImage captureImage(int width, int height, double fov, float yRot, float xRot, double distance,
                                                       double targetX, double targetY, double targetZ, boolean renderTileEntities,
                                                       boolean transparentBackground, double cropCenterX, double cropCenterY, double cropHeight)
    {
        return this.captureImage(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                renderTileEntities, transparentBackground, cropCenterX, cropCenterY, cropHeight, 15f, false);
    }

    public java.awt.image.BufferedImage captureImage(int width, int height, double fov, float yRot, float xRot, double distance,
                                                       double targetX, double targetY, double targetZ, boolean renderTileEntities,
                                                       boolean transparentBackground, double cropCenterX, double cropCenterY, double cropHeight,
                                                       float brightness, boolean gammaOverride)
    {
        CAPTURE_VIEWPORT.clear();
        CAPTURE_SCISSOR.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, CAPTURE_VIEWPORT);
        GL11.glGetInteger(GL11.GL_SCISSOR_BOX, CAPTURE_SCISSOR);
        int vpX = CAPTURE_VIEWPORT.get(0);
        int vpY = CAPTURE_VIEWPORT.get(1);
        int vpW = CAPTURE_VIEWPORT.get(2);
        int vpH = CAPTURE_VIEWPORT.get(3);
        int scX = CAPTURE_SCISSOR.get(0);
        int scY = CAPTURE_SCISSOR.get(1);
        int scW = CAPTURE_SCISSOR.get(2);
        int scH = CAPTURE_SCISSOR.get(3);
        boolean scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int packAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int packRowLength = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int packSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int packSkipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);

        try
        {
            // A GUI widget may call capture while its own scissor clip is active. Do not
            // apply screen-space clip coordinates to the independent capture framebuffer.
            Framebuffer captureFbo = getCaptureFramebuffer(width, height);
            captureFbo.bindFramebuffer(true);
            this.draw(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                      renderTileEntities, transparentBackground, cropCenterX, cropCenterY, cropHeight, brightness, gammaOverride);

            // Same read-back as ScreenShotHelper; layout matches TYPE_INT_ARGB directly.
            GlStateManager.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GlStateManager.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GlStateManager.bindTexture(captureFbo.framebufferTexture);

            if (capturePixels == null || capturePixels.capacity() < width * height)
            {
                capturePixels = org.lwjgl.BufferUtils.createIntBuffer(width * height);
            }

            capturePixels.clear();
            GlStateManager.glGetTexImage(GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL12.GL_BGRA,
                                          org.lwjgl.opengl.GL12.GL_UNSIGNED_INT_8_8_8_8_REV, capturePixels);

            // GL rows are bottom-to-top, and blending into transparent black stores premultiplied RGB.
            int imageType = transparentBackground ? java.awt.image.BufferedImage.TYPE_INT_ARGB_PRE : java.awt.image.BufferedImage.TYPE_INT_ARGB;
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height, imageType);
            int[] imagePixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();

            for (int row = 0; row < height; row++)
            {
                capturePixels.position((height - 1 - row) * width);
                capturePixels.get(imagePixels, row * width, width);
            }

            return image;
        }
        finally
        {
            GlStateManager.glPixelStorei(GL11.GL_PACK_ALIGNMENT, packAlignment);
            GlStateManager.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, packRowLength);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, packSkipRows);
            GlStateManager.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, packSkipPixels);
            Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(true);
            GL11.glViewport(vpX, vpY, vpW, vpH);
            GL11.glScissor(scX, scY, scW, scH);

            if (scissorEnabled)
            {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
            else
            {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
        }
    }

    private static Framebuffer getCaptureFramebuffer(int width, int height)
    {
        if (captureFramebuffer != null &&
            (captureFramebuffer.framebufferWidth != width || captureFramebuffer.framebufferHeight != height))
        {
            captureFramebuffer.deleteFramebuffer();
            captureFramebuffer = null;
        }

        if (captureFramebuffer == null)
        {
            captureFramebuffer = new Framebuffer(width, height, true);
        }

        return captureFramebuffer;
    }

    public static void releaseCapture()
    {
        if (captureFramebuffer != null)
        {
            captureFramebuffer.deleteFramebuffer();
            captureFramebuffer = null;
        }

        capturePixels = null;
    }

    private void drawLayer(BlockRenderLayer layer)
    {
        VertexBuffer vbo = this.vbos.get(layer);

        if (vbo == null)
        {
            return;
        }

        // Bind before the pointer setup: the pointer calls take offsets into the bound buffer.
        vbo.bindBuffer();

        GlStateManager.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GlStateManager.glVertexPointer(3, GL11.GL_FLOAT, 28, 0);
        GlStateManager.glEnableClientState(GL11.GL_COLOR_ARRAY);
        GlStateManager.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 28, 12);
        GlStateManager.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GlStateManager.glTexCoordPointer(2, GL11.GL_FLOAT, 28, 16);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.lightmapTexUnit);
        GlStateManager.glTexCoordPointer(2, GL11.GL_SHORT, 28, 24);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.defaultTexUnit);

        vbo.drawArrays(GL11.GL_QUADS);
        OpenGlHelper.glBindBuffer(OpenGlHelper.GL_ARRAY_BUFFER, 0);

        // Same teardown as RenderGlobal.renderBlockLayer; a color-array draw leaves the GL
        // current color undefined, so the cached color must be reset.
        GlStateManager.glDisableClientState(GL11.GL_VERTEX_ARRAY);
        GlStateManager.glDisableClientState(GL11.GL_COLOR_ARRAY);
        GlStateManager.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.lightmapTexUnit);
        GlStateManager.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.resetColor();
    }

    private void sortTranslucentQuads(double targetX, double targetY, double targetZ, double distance, float yRot, float xRot)
    {
        if (this.translucentBuffer == null || this.translucentBuffer.getVertexCount() <= 4)
        {
            return;
        }

        double yaw = Math.toRadians(yRot);
        double pitch = Math.toRadians(xRot);
        float cameraX = (float) (targetX - distance * Math.cos(pitch) * Math.sin(yaw));
        float cameraY = (float) (targetY + distance * Math.sin(pitch));
        float cameraZ = (float) (targetZ + distance * Math.cos(pitch) * Math.cos(yaw));

        if (Float.isNaN(this.sortedCameraX) == false)
        {
            float dx = cameraX - this.sortedCameraX;
            float dy = cameraY - this.sortedCameraY;
            float dz = cameraZ - this.sortedCameraZ;

            if (dx * dx + dy * dy + dz * dz < TRANSLUCENT_SORT_EPSILON_SQ)
            {
                return;
            }
        }

        this.translucentBuffer.sortVertexData(cameraX, cameraY, cameraZ);
        this.vbos.get(BlockRenderLayer.TRANSLUCENT).bufferData(this.translucentBuffer.getByteBuffer());
        this.sortedCameraX = cameraX;
        this.sortedCameraY = cameraY;
        this.sortedCameraZ = cameraZ;
    }

    private void drawTileEntities()
    {
        TileEntityRendererDispatcher dispatcher = TileEntityRendererDispatcher.instance;
        int stackDepth = GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH);
        boolean cleanedTessellator = false;
        boolean teStateDirty = true;
        boolean prunedAny = false;

        for (int i = 0, count = this.tileEntityPositions.size(); i < count; ++i)
        {
            BlockPos pos = this.tileEntityPositions.get(i);

            if (this.failedTileEntities.contains(pos))
            {
                continue;
            }

            IBlockState state = this.access.getBlockState(pos);

            if (state.getBlock() instanceof BlockChest)
            {
                // Consecutive chests leave GL state clean; only reset initially or after a TESR.
                if (teStateDirty)
                {
                    this.resetTileEntityState();
                    teStateDirty = false;
                }

                try
                {
                    this.drawChest(pos, state, (BlockChest) state.getBlock());
                }
                catch (Throwable t)
                {
                    this.failedTileEntities.add(pos);
                    prunedAny = true;
                    teStateDirty = true;
                    this.recoverFromTileEntityFailure(stackDepth);
                }

                continue;
            }

            String teId = this.access.getTileEntityId(pos);

            if (teId != null && Boolean.FALSE.equals(HAS_TESR_BY_ID.get(teId)))
            {
                this.failedTileEntities.add(pos);
                prunedAny = true;
                continue;
            }

            TileEntity te = this.access.getTileEntity(pos);

            if (te == null)
            {
                this.failedTileEntities.add(pos);
                prunedAny = true;
                continue;
            }

            boolean hasRenderer = dispatcher.getRenderer(te) != null;

            if (teId != null && teId.isEmpty() == false)
            {
                HAS_TESR_BY_ID.put(teId, hasRenderer);
            }

            if (hasRenderer == false)
            {
                this.failedTileEntities.add(pos);
                prunedAny = true;
                continue;
            }

            if (cleanedTessellator == false)
            {
                finishStrayTessellatorDraw();
                cleanedTessellator = true;
            }

            this.resetTileEntityState();
            teStateDirty = true;

            try
            {
                dispatcher.render(te, pos.getX(), pos.getY(), pos.getZ(), 0f);
            }
            catch (Throwable t)
            {
                this.failedTileEntities.add(pos);
                prunedAny = true;
                this.recoverFromTileEntityFailure(stackDepth);
            }
        }

        if (prunedAny)
        {
            List<BlockPos> remaining = new ArrayList<>(this.tileEntityPositions.size());

            for (int i = 0, count = this.tileEntityPositions.size(); i < count; ++i)
            {
                BlockPos pos = this.tileEntityPositions.get(i);

                if (this.failedTileEntities.contains(pos) == false)
                {
                    remaining.add(pos);
                }
            }

            this.tileEntityPositions = remaining;
            this.failedTileEntities.clear();
        }
    }

    /**
     * A renderer that throws mid-way leaves matrix pushes on the stack, may have left the
     * shared Tessellator started (which would make every later draw throw "Already
     * building!"), and may have left a model display list open for compilation.
     */
    private void recoverFromTileEntityFailure(int stackDepth)
    {
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);

        while (GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH) > stackDepth)
        {
            GlStateManager.popMatrix();
        }

        finishStrayTessellatorDraw();
    }

    private static void finishStrayTessellatorDraw()
    {
        try
        {
            Tessellator.getInstance().getBuffer().finishDrawing();
        }
        catch (IllegalStateException ignored)
        {
            // "Not building!": the normal case.
        }
    }

    private void resetTileEntityState()
    {
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        RenderHelper.disableStandardItemLighting();
        GlStateManager.disableRescaleNormal();
        GlStateManager.disableBlend();
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.S);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.T);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.R);
        GlStateManager.disableTexGenCoord(GlStateManager.TexGen.Q);
        GlStateManager.enableTexture2D();
        GlStateManager.enableAlpha();
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1f);
        GlStateManager.enableDepth();
        GlStateManager.depthFunc(GL11.GL_LEQUAL);
        GlStateManager.depthMask(true);
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    private void drawChest(BlockPos pos, IBlockState state, BlockChest block)
    {
        EnumFacing facing = state.getValue(BlockChest.FACING);
        BlockPos negativePos = facing.getAxis() == EnumFacing.Axis.Z ? pos.west() : pos.north();
        BlockPos positivePos = facing.getAxis() == EnumFacing.Axis.Z ? pos.east() : pos.south();
        boolean negativeChest = this.isSameChest(negativePos, block, facing);
        boolean positiveChest = this.isSameChest(positivePos, block, facing);

        // Vanilla chest placement only permits a pair. Do not invent a double chest
        // when a malformed schematic places chests on both sides.
        if (negativeChest && positiveChest)
        {
            negativeChest = false;
            positiveChest = false;
        }

        // Both halves must agree on the pair: endpoints of a triple remain single too.
        if (negativeChest)
        {
            BlockPos beyond = facing.getAxis() == EnumFacing.Axis.Z ? negativePos.west() : negativePos.north();
            negativeChest = this.isSameChest(beyond, block, facing) == false;
        }

        if (positiveChest)
        {
            BlockPos beyond = facing.getAxis() == EnumFacing.Axis.Z ? positivePos.east() : positivePos.south();
            positiveChest = this.isSameChest(beyond, block, facing) == false;
        }

        if (negativeChest)
        {
            return;
        }

        ModelChest model = positiveChest ? this.doubleChestModel : this.singleChestModel;
        model.chestLid.rotateAngleX = 0f;
        Minecraft mc = Minecraft.getMinecraft();
        mc.getTextureManager().bindTexture(block.chestType == BlockChest.Type.TRAP
                ? (positiveChest ? DOUBLE_TRAPPED_CHEST_TEXTURE : TRAPPED_CHEST_TEXTURE)
                : (positiveChest ? DOUBLE_CHEST_TEXTURE : CHEST_TEXTURE));

        int metadata = block.getMetaFromState(state);
        float rotation = metadata == 2 ? 180f : metadata == 4 ? 90f : metadata == 5 ? -90f : 0f;

        GlStateManager.pushMatrix();
        GlStateManager.enableRescaleNormal();
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.translate(pos.getX(), pos.getY() + 1.0f, pos.getZ() + 1.0f);
        GlStateManager.scale(1.0f, -1.0f, -1.0f);
        GlStateManager.translate(0.5f, 0.5f, 0.5f);

        if (metadata == 2 && positiveChest)
        {
            GlStateManager.translate(1f, 0f, 0f);
        }
        else if (metadata == 5 && positiveChest)
        {
            GlStateManager.translate(0f, 0f, -1f);
        }

        GlStateManager.rotate(rotation, 0f, 1f, 0f);
        GlStateManager.translate(-0.5f, -0.5f, -0.5f);
        this.renderChestModel(model);
        GlStateManager.disableRescaleNormal();
        GlStateManager.popMatrix();
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    private static final WorldVertexBufferUploader WORLD_UPLOADER = new WorldVertexBufferUploader();

    /**
     * Draws the chest parts straight from their boxes into a single reused private buffer.
     * ModelRenderer.render compiles a display list through the shared Tessellator, which other
     * mods hook and which breaks inside this off-screen pass.
     */
    private void renderChestModel(ModelChest model)
    {
        model.chestKnob.rotateAngleX = 0f;
        this.renderChestPart(model.chestLid);
        this.renderChestPart(model.chestKnob);
        this.renderChestPart(model.chestBelow);
    }

    private void renderChestPart(ModelRenderer part)
    {
        if (part.isHidden || part.showModel == false)
        {
            return;
        }

        float scale = 0.0625f;
        GlStateManager.pushMatrix();
        GlStateManager.translate(part.offsetX, part.offsetY, part.offsetZ);
        GlStateManager.translate(part.rotationPointX * scale, part.rotationPointY * scale, part.rotationPointZ * scale);

        if (part.rotateAngleZ != 0f) GlStateManager.rotate(part.rotateAngleZ * 57.295776f, 0f, 0f, 1f);
        if (part.rotateAngleY != 0f) GlStateManager.rotate(part.rotateAngleY * 57.295776f, 0f, 1f, 0f);
        if (part.rotateAngleX != 0f) GlStateManager.rotate(part.rotateAngleX * 57.295776f, 1f, 0f, 0f);

        CHEST_BUFFER.begin(GL11.GL_QUADS, DefaultVertexFormats.OLDMODEL_POSITION_TEX_NORMAL);

        try
        {
            for (ModelBox box : part.cubeList)
            {
                box.render(CHEST_BUFFER, scale);
            }

            CHEST_BUFFER.finishDrawing();
            WORLD_UPLOADER.draw(CHEST_BUFFER);
        }
        catch (Throwable t)
        {
            try
            {
                CHEST_BUFFER.finishDrawing();
            }
            catch (IllegalStateException ignored)
            {
            }
            CHEST_BUFFER.reset();
            throw t;
        }
        finally
        {
            GlStateManager.popMatrix();
        }
    }

    private boolean isSameChest(BlockPos pos, BlockChest chest, EnumFacing facing)
    {
        IBlockState neighbor = this.access.getBlockState(pos);
        return neighbor.getBlock() instanceof BlockChest &&
               ((BlockChest) neighbor.getBlock()).chestType == chest.chestType &&
               neighbor.getValue(BlockChest.FACING) == facing;
    }

    public void close()
    {
        for (BufferBuilder buffer : this.buildingBuffers.values())
        {
            buffer.finishDrawing();
            buffer.reset();
        }

        this.buildingBuffers.clear();

        for (VertexBuffer vbo : this.vbos.values())
        {
            vbo.deleteGlBuffers();
        }

        this.vbos.clear();
        this.translucentBuffer = null;
        this.sortedCameraX = Float.NaN;
        this.sortedCameraY = Float.NaN;
        this.sortedCameraZ = Float.NaN;
    }
}
