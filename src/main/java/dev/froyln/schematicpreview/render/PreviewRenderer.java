package dev.froyln.schematicpreview.render;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import litematica.schematic.ISchematic;
import org.lwjgl.opengl.GL11;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.block.BlockLayer;
import net.minecraft.client.render.block.BlockRenderDispatcher;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.render.model.Box;
import net.minecraft.client.render.model.ModelPart;
import net.minecraft.client.render.model.block.entity.ChestModel;
import net.minecraft.client.render.model.block.entity.LargeChestModel;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.platform.Lighting;
import net.minecraft.client.render.texture.TextureAtlas;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.client.render.vertex.VertexBuffer;
import net.minecraft.client.render.vertex.VertexBufferUploader;
import net.minecraft.resource.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3i;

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
    private static final int INITIAL_CHEST_BUFFER_INTS = 0x4000; // 64 KiB initial direct buffer per chest texture
    // Flush non-translucent chunks below 2 MiB so vanilla BufferBuilder never triggers O(N^2) linear 2 MiB copies.
    private static final int MAX_CHUNK_VERTICES = 65536;
    private static final int MAX_CHEST_CHUNK_VERTICES = 65536;
    // Cap CPU-sorted translucent geometry (~3.5 MiB / 32,768 quads) so massive glass/water builds never stall.
    private static final int MAX_SORTABLE_TRANSLUCENT_VERTICES = 131072;
    private static final float TRANSLUCENT_SORT_EPSILON_SQ = 0.01f;
    private static final long INTERACTIVE_TRANSLUCENT_SORT_INTERVAL_NANOS = 120_000_000L;

    private static RenderTarget captureFramebuffer;
    private static java.nio.IntBuffer capturePixels;
    private static final java.nio.FloatBuffer OLD_LIGHTMAP_COORDS = org.lwjgl.BufferUtils.createFloatBuffer(16);
    private static final java.nio.IntBuffer CAPTURE_VIEWPORT = org.lwjgl.BufferUtils.createIntBuffer(16);
    private static final java.nio.IntBuffer CAPTURE_SCISSOR = org.lwjgl.BufferUtils.createIntBuffer(16);
    private static final Map<String, Boolean> HAS_TESR_BY_ID = new HashMap<>();
    private static final VertexBufferUploader VERTEX_UPLOADER = new VertexBufferUploader();
    private static final Identifier CHEST_TEXTURE = new Identifier("textures/entity/chest/normal.png");
    private static final Identifier DOUBLE_CHEST_TEXTURE = new Identifier("textures/entity/chest/normal_double.png");
    private static final Identifier TRAPPED_CHEST_TEXTURE = new Identifier("textures/entity/chest/trapped.png");
    private static final Identifier DOUBLE_TRAPPED_CHEST_TEXTURE = new Identifier("textures/entity/chest/trapped_double.png");
    private static final Identifier[] CHEST_TEXTURES = {
            CHEST_TEXTURE, DOUBLE_CHEST_TEXTURE, TRAPPED_CHEST_TEXTURE, DOUBLE_TRAPPED_CHEST_TEXTURE
    };
    private static float[] singleChestTemplate;
    private static float[] doubleChestTemplate;

    private SchematicBlockAccess access;
    private List<BlockPos> tileEntityPositions;
    private List<BlockPos> activeTileEntities = new ArrayList<>();
    // Suppress repeated failures or non-rendered tile entities at the affected position.
    private final Set<BlockPos> failedTileEntities = new HashSet<>();

    private int regionIndex;
    private int curX;
    private int curY;
    private int curZ;
    private boolean blockScanDone;
    private int tileEntityInitCursor;
    private boolean tessellationDone;
    private boolean translucentSortable = true;
    private boolean hasBakedChests;

    private final EnumMap<BlockLayer, BufferBuilder> buildingBuffers = new EnumMap<>(BlockLayer.class);
    private final EnumMap<BlockLayer, List<VertexBuffer>> vbos = new EnumMap<>(BlockLayer.class);
    private final BufferBuilder[] chestBuildingBuffers = new BufferBuilder[CHEST_TEXTURES.length];
    @SuppressWarnings("unchecked")
    private final List<VertexBuffer>[] chestVbos = new List[CHEST_TEXTURES.length];
    private BufferBuilder translucentBuffer;
    private float sortedCameraX = Float.NaN;
    private float sortedCameraY = Float.NaN;
    private float sortedCameraZ = Float.NaN;
    private long lastTranslucentSortNanos;

    public void setup(ISchematic schematic)
    {
        this.setup(schematic, true);
    }

    public void setup(ISchematic schematic, boolean keepTranslucentBuffer)
    {
        this.access = new SchematicBlockAccess(schematic);
        this.failedTileEntities.clear();
        this.tileEntityPositions = this.access.getTileEntityPositions();
        this.activeTileEntities = new ArrayList<>();
        this.regionIndex = 0;
        this.curX = 0;
        this.curY = 0;
        this.curZ = 0;
        this.blockScanDone = this.access.getRegionCount() == 0;
        this.tileEntityInitCursor = 0;
        this.translucentSortable = keepTranslucentBuffer;
        this.hasBakedChests = false;
        this.tessellationDone = this.blockScanDone && this.tileEntityPositions.isEmpty();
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
     * Advances block tessellation, chunked VBO uploads, and non-chest tile entity preparation
     * within a wall-clock nanosecond budget. Returns {@code true} once ready to draw.
     */
    public boolean tick(long budgetNanos)
    {
        if (this.tessellationDone)
        {
            return true;
        }

        long deadline = System.nanoTime() + Math.max(1L, budgetNanos);

        if (this.blockScanDone == false)
        {
            if (this.tickBlockScan(deadline) == false)
            {
                return false;
            }

            this.blockScanDone = true;

            if (System.nanoTime() >= deadline)
            {
                return false;
            }
        }

        if (this.tickPendingUploads(deadline) == false)
        {
            return false;
        }

        if (this.tickTileEntityInit(deadline) == false)
        {
            return false;
        }

        this.tessellationDone = true;
        return true;
    }

    private boolean tickBlockScan(long deadline)
    {
        Minecraft mc = Minecraft.getInstance();
        BlockRenderDispatcher dispatcher = mc.getBlockRenderDispatcher();
        BlockPos.Mutable mutablePos = new BlockPos.Mutable();
        int nonAirSinceCheck = 0;
        int airSinceCheck = 0;
        int regionCount = this.access.getRegionCount();

        while (this.regionIndex < regionCount)
        {
            Vec3i size = this.access.getRegionSize(this.regionIndex);
            int sizeX = size.getX();
            int sizeY = size.getY();
            int sizeZ = size.getZ();

            if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0)
            {
                ++this.regionIndex;
                this.curX = 0;
                this.curY = 0;
                this.curZ = 0;
                continue;
            }

            BlockPos regionMin = this.access.getRegionMin(this.regionIndex);
            int minX = regionMin.getX();
            int minY = regionMin.getY();
            int minZ = regionMin.getZ();

            // Iterate y -> z -> x to match LitematicaBlockStateContainerFull's linear memory layout.
            while (this.curY < sizeY)
            {
                int wy = minY + this.curY;

                while (this.curZ < sizeZ)
                {
                    int wz = minZ + this.curZ;

                    while (this.curX < sizeX)
                    {
                        int x = this.curX++;
                        int wx = minX + x;
                        BlockState state = this.access.getRenderState(this.regionIndex, wx, wy, wz, x, this.curY, this.curZ);

                        if (state == null || state.getBlock() == net.minecraft.block.Blocks.AIR)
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

                        mutablePos.set(wx, wy, wz);

                        if (state.getBlock() instanceof ChestBlock)
                        {
                            try
                            {
                                this.bakeChest(mutablePos, state, (ChestBlock) state.getBlock());
                            }
                            catch (Throwable ignored)
                            {
                            }
                        }
                        else
                        {
                            BlockLayer layer = state.getBlock().getRenderLayer();
                            BufferBuilder buffer = this.buildingBuffers.get(layer);

                            if (buffer == null)
                            {
                                buffer = new BufferBuilder(INITIAL_LAYER_BUFFER_INTS);
                                buffer.begin(GL11.GL_QUADS, DefaultVertexFormat.BLOCK);
                                this.buildingBuffers.put(layer, buffer);
                            }

                            dispatcher.render(state, mutablePos, this.access, buffer);

                            if (layer != BlockLayer.TRANSLUCENT || this.translucentSortable == false)
                            {
                                if (buffer.getVertexCount() >= MAX_CHUNK_VERTICES)
                                {
                                    this.flushLayerBuffer(layer, buffer, true);
                                }
                            }
                            else if (buffer.getVertexCount() >= MAX_SORTABLE_TRANSLUCENT_VERTICES)
                            {
                                this.translucentSortable = false;
                                this.flushLayerBuffer(layer, buffer, true);
                            }
                        }

                        if (++nonAirSinceCheck >= 32)
                        {
                            nonAirSinceCheck = 0;

                            if (System.nanoTime() >= deadline)
                            {
                                return false;
                            }
                        }
                    }

                    this.curX = 0;
                    ++this.curZ;
                }

                this.curZ = 0;
                ++this.curY;
            }

            ++this.regionIndex;
            this.curX = 0;
            this.curY = 0;
            this.curZ = 0;
        }

        return true;
    }

    /** Uploads remaining partial layer and chest buffers incrementally within the frame budget. */
    private boolean tickPendingUploads(long deadline)
    {
        boolean uploadedAny = false;
        Iterator<Map.Entry<BlockLayer, BufferBuilder>> iterator = this.buildingBuffers.entrySet().iterator();

        while (iterator.hasNext())
        {
            if (uploadedAny && System.nanoTime() >= deadline)
            {
                return false;
            }

            Map.Entry<BlockLayer, BufferBuilder> entry = iterator.next();
            // An EnumMap entry cannot be read any more once it has been removed
            BlockLayer layer = entry.getKey();
            BufferBuilder buffer = entry.getValue();
            iterator.remove();
            this.flushLayerBuffer(layer, buffer, false);
            uploadedAny = true;
        }

        for (int bucket = 0; bucket < this.chestBuildingBuffers.length; ++bucket)
        {
            BufferBuilder buffer = this.chestBuildingBuffers[bucket];

            if (buffer == null)
            {
                continue;
            }

            if (uploadedAny && System.nanoTime() >= deadline)
            {
                return false;
            }

            this.chestBuildingBuffers[bucket] = null;
            this.flushChestBuffer(bucket, buffer, false);
            uploadedAny = true;
        }

        return true;
    }

    /** Resolves non-chest TESR tile entities within the frame budget instead of stalling the first draw(). */
    private boolean tickTileEntityInit(long deadline)
    {
        int total = this.tileEntityPositions.size();

        if (this.tileEntityInitCursor >= total)
        {
            return true;
        }

        BlockEntityRenderDispatcher dispatcher = BlockEntityRenderDispatcher.INSTANCE;
        int checked = 0;

        while (this.tileEntityInitCursor < total)
        {
            BlockPos pos = this.tileEntityPositions.get(this.tileEntityInitCursor++);
            BlockState state = this.access.getBlockState(pos);

            if (state.getBlock() instanceof ChestBlock)
            {
                continue;
            }

            String teId = this.access.getTileEntityId(pos);

            if (teId != null && Boolean.FALSE.equals(HAS_TESR_BY_ID.get(teId)))
            {
                continue;
            }

            BlockEntity te = this.access.getBlockEntity(pos);

            if (te == null)
            {
                continue;
            }

            boolean hasRenderer = dispatcher.getRenderer(te) != null;

            if (teId != null && teId.isEmpty() == false)
            {
                HAS_TESR_BY_ID.put(teId, hasRenderer);
            }

            if (hasRenderer)
            {
                this.activeTileEntities.add(pos);
            }

            if (++checked >= 8)
            {
                checked = 0;

                if (System.nanoTime() >= deadline)
                {
                    return false;
                }
            }
        }

        return true;
    }

    private void flushLayerBuffer(BlockLayer layer, BufferBuilder buffer, boolean restart)
    {
        buffer.end();

        if (buffer.getVertexCount() <= 0)
        {
            buffer.clear();
        }
        else
        {
            VertexBuffer vbo = new VertexBuffer(DefaultVertexFormat.BLOCK);
            List<VertexBuffer> layerVbos = this.vbos.get(layer);

            if (layerVbos == null)
            {
                layerVbos = new ArrayList<>(2);
                this.vbos.put(layer, layerVbos);
            }

            if (restart == false && layer == BlockLayer.TRANSLUCENT &&
                this.translucentSortable && layerVbos.isEmpty() && buffer.getVertexCount() > 4)
            {
                // Keep the original quad data so the translucent layer can be sorted
                // again from each camera position. VertexBufferUploader resets its builder.
                this.translucentBuffer = buffer;
                vbo.upload(buffer.getBuffer());
            }
            else
            {
                VERTEX_UPLOADER.setBuffer(vbo);
                VERTEX_UPLOADER.end(buffer);
            }

            layerVbos.add(vbo);
        }

        if (restart)
        {
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormat.BLOCK);
        }
    }

    private void flushChestBuffer(int bucket, BufferBuilder buffer, boolean restart)
    {
        buffer.end();

        if (buffer.getVertexCount() <= 0)
        {
            buffer.clear();
        }
        else
        {
            VertexBuffer vbo = new VertexBuffer(DefaultVertexFormat.POSITION_TEX);
            VERTEX_UPLOADER.setBuffer(vbo);
            VERTEX_UPLOADER.end(buffer);

            List<VertexBuffer> list = this.chestVbos[bucket];

            if (list == null)
            {
                list = new ArrayList<>(2);
                this.chestVbos[bucket] = list;
            }

            list.add(vbo);
            this.hasBakedChests = true;
        }

        if (restart)
        {
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormat.POSITION_TEX);
        }
    }

    public void draw(int width, int height, double fov, float yRot, float xRot, double distance,
                      double targetX, double targetY, double targetZ, boolean renderTileEntities, boolean transparentBackground)
    {
        this.draw(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                  renderTileEntities, transparentBackground, 0.0, 0.0, 1.0, 15f, false, false);
    }

    public void draw(int width, int height, double fov, float yRot, float xRot, double distance,
                     double targetX, double targetY, double targetZ, boolean renderTileEntities,
                     boolean transparentBackground, float brightness, boolean gammaOverride)
    {
        this.draw(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                  renderTileEntities, transparentBackground, 0.0, 0.0, 1.0, brightness, gammaOverride, false);
    }

    public void draw(int width, int height, double fov, float yRot, float xRot, double distance,
                     double targetX, double targetY, double targetZ, boolean renderTileEntities,
                     boolean transparentBackground, float brightness, boolean gammaOverride, boolean interactiveMotion)
    {
        this.draw(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                  renderTileEntities, transparentBackground, 0.0, 0.0, 1.0, brightness, gammaOverride, interactiveMotion);
    }

    private void draw(int width, int height, double fov, float yRot, float xRot, double distance,
                      double targetX, double targetY, double targetZ, boolean renderTileEntities, boolean transparentBackground,
                      double cropCenterX, double cropCenterY, double cropHeight, float brightness, boolean gammaOverride,
                      boolean interactiveMotion)
    {
        boolean clipped = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        if (clipped) GL11.glDisable(GL11.GL_SCISSOR_TEST);

        try
        {
            this.drawScene(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                    renderTileEntities, transparentBackground, cropCenterX, cropCenterY, cropHeight,
                    brightness, gammaOverride, interactiveMotion);
        }
        finally
        {
            if (clipped) GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
    }

    private void drawScene(int width, int height, double fov, float yRot, float xRot, double distance,
                           double targetX, double targetY, double targetZ, boolean renderTileEntities, boolean transparentBackground,
                           double cropCenterX, double cropCenterY, double cropHeight, float brightness, boolean gammaOverride,
                           boolean interactiveMotion)
    {
        Vec3i size = this.access.getBoxSize();
        double diagonal = Math.sqrt(size.getX() * (double) size.getX() + size.getY() * (double) size.getY() + size.getZ() * (double) size.getZ());
        OLD_LIGHTMAP_COORDS.clear();
        GlStateManager.activeTexture(GLX.GL_TEXTURE1);
        GL11.glGetFloat(GL11.GL_CURRENT_TEXTURE_COORDS, OLD_LIGHTMAP_COORDS);
        float oldLightmapS = OLD_LIGHTMAP_COORDS.get(0);
        float oldLightmapT = OLD_LIGHTMAP_COORDS.get(1);
        int oldLightmapTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean oldLightmapTextureEnabled = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        GlStateManager.activeTexture(GLX.GL_TEXTURE0);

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
        GlStateManager.translated(0.0, 0.0, -distance);
        GlStateManager.rotatef(xRot, 1f, 0f, 0f);
        GlStateManager.rotatef(yRot, 0f, 1f, 0f);
        GlStateManager.translated(-targetX, -targetY, -targetZ);

        // Pin every GL state this depends on; callers (GUI frame, capture) leave arbitrary state.
        GlStateManager.disableFog();
        GlStateManager.disableColorMaterial();
        GlStateManager.disableRescaleNormal();
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.S);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.T);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.R);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.Q);
        GlStateManager.colorMask(true, true, true, true);
        GlStateManager.depthFunc(GL11.GL_LEQUAL);
        GlStateManager.disableBlend();
        GlStateManager.enableAlphaTest();
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1f);
        Lighting.turnOff();
        GlStateManager.enableDepthTest();
        GlStateManager.depthMask(true);
        GlStateManager.enableCull();
        GlStateManager.enableTexture();
        GlStateManager.color4f(1f, 1f, 1f, 1f);
        Minecraft.getInstance().getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);

        // Tile entity renderers sample the lightmap unit unconditionally; a 1x1 white texture
        // there is the full-bright identity. Must switch units via GlStateManager (it caches
        // per-unit state), never the raw OpenGlHelper.setActiveTexture - see docs/development.md Gotchas.
        GlStateManager.activeTexture(GLX.GL_TEXTURE1);
        GlStateManager.enableTexture();
        GlStateManager.bindTexture(getSchematicLightmapTexture(brightness, gammaOverride));
        GLX.multiTexCoord2f(GLX.GL_TEXTURE1, 240f, 240f);
        GlStateManager.activeTexture(GLX.GL_TEXTURE0);

        this.drawLayer(BlockLayer.SOLID);
        this.drawLayer(BlockLayer.CUTOUT_MIPPED);
        // CUTOUT (torches, redstone) must not sample the atlas mipmaps, like vanilla terrain.
        if (this.vbos.containsKey(BlockLayer.CUTOUT))
        {
            TextureAtlas atlas = Minecraft.getInstance().getBlocksAtlas();
            atlas.pushFilter(false, false);

            try
            {
                this.drawLayer(BlockLayer.CUTOUT);
            }
            finally
            {
                atlas.popFilter();
            }
        }

        // Opaque tile models must write depth before glass/water blend over them.
        if (renderTileEntities && (this.hasBakedChests || this.activeTileEntities.isEmpty() == false))
        {
            if (this.hasBakedChests)
            {
                GlStateManager.color4f(1f, 1f, 1f, 1f);
                this.drawBakedChests();
            }

            if (this.activeTileEntities.isEmpty() == false)
            {
                this.drawTileEntities();
                this.resetTileEntityState();
            }

            Minecraft.getInstance().getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);
        }

        if (this.vbos.containsKey(BlockLayer.TRANSLUCENT))
        {
            GlStateManager.enableBlend();
            // Alpha factors composite ("over"); (ONE, ZERO) would overwrite an opaque block's alpha
            // on a transparent capture.
            GlStateManager.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                                                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            GlStateManager.depthMask(false);
            this.sortTranslucentQuads(targetX, targetY, targetZ, distance, yRot, xRot, interactiveMotion);
            this.drawLayer(BlockLayer.TRANSLUCENT);
            GlStateManager.depthMask(true);
            GlStateManager.disableBlend();
        }

        // drawLayer() invalidated the cached current color.
        GlStateManager.color4f(1f, 1f, 1f, 1f);

        // Restore GUI state after the geometry passes.
        GlStateManager.disableLighting();
        GlStateManager.disableRescaleNormal();
        GlStateManager.disableBlend();
        GlStateManager.disableAlphaTest();
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.S);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.T);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.R);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.Q);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.enableTexture();
        Minecraft.getInstance().getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);

        GlStateManager.activeTexture(GLX.GL_TEXTURE1);
        GlStateManager.bindTexture(oldLightmapTexture);
        if (oldLightmapTextureEnabled) GlStateManager.enableTexture();
        else GlStateManager.disableTexture();
        GLX.multiTexCoord2f(GLX.GL_TEXTURE1, oldLightmapS, oldLightmapT);
        GlStateManager.activeTexture(GLX.GL_TEXTURE0);

        GlStateManager.disableCull();
        GlStateManager.disableDepthTest();
        GlStateManager.color4f(1f, 1f, 1f, 1f);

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
            schematicLightmapTexture = GlStateManager.genTextures();
            GlStateManager.bindTexture(schematicLightmapTexture);
            GlStateManager.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GlStateManager.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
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
            RenderTarget captureFbo = getCaptureFramebuffer(width, height);
            captureFbo.bindWrite(true);
            this.draw(width, height, fov, yRot, xRot, distance, targetX, targetY, targetZ,
                      renderTileEntities, transparentBackground, cropCenterX, cropCenterY, cropHeight,
                      brightness, gammaOverride, false);

            // Same read-back as ScreenShotHelper; layout matches TYPE_INT_ARGB directly.
            GlStateManager.pixelStore(GL11.GL_PACK_ALIGNMENT, 1);
            GlStateManager.pixelStore(GL11.GL_PACK_ROW_LENGTH, 0);
            GlStateManager.pixelStore(GL11.GL_PACK_SKIP_ROWS, 0);
            GlStateManager.pixelStore(GL11.GL_PACK_SKIP_PIXELS, 0);
            GlStateManager.bindTexture(captureFbo.colorTextureId);

            if (capturePixels == null || capturePixels.capacity() < width * height)
            {
                capturePixels = org.lwjgl.BufferUtils.createIntBuffer(width * height);
            }

            capturePixels.clear();
            GlStateManager.getTexImage(GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL12.GL_BGRA,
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
            GlStateManager.pixelStore(GL11.GL_PACK_ALIGNMENT, packAlignment);
            GlStateManager.pixelStore(GL11.GL_PACK_ROW_LENGTH, packRowLength);
            GlStateManager.pixelStore(GL11.GL_PACK_SKIP_ROWS, packSkipRows);
            GlStateManager.pixelStore(GL11.GL_PACK_SKIP_PIXELS, packSkipPixels);
            Minecraft.getInstance().getRenderTarget().bindWrite(true);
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

    private static RenderTarget getCaptureFramebuffer(int width, int height)
    {
        if (captureFramebuffer != null &&
            (captureFramebuffer.viewWidth != width || captureFramebuffer.viewHeight != height))
        {
            captureFramebuffer.destroyBuffers();
            captureFramebuffer = null;
        }

        if (captureFramebuffer == null)
        {
            captureFramebuffer = new RenderTarget(width, height, true);
        }

        return captureFramebuffer;
    }

    public static void releaseCapture()
    {
        if (captureFramebuffer != null)
        {
            captureFramebuffer.destroyBuffers();
            captureFramebuffer = null;
        }

        capturePixels = null;
    }

    private void drawLayer(BlockLayer layer)
    {
        List<VertexBuffer> list = this.vbos.get(layer);

        if (list == null || list.isEmpty())
        {
            return;
        }

        GlStateManager.enableClientState(GL11.GL_VERTEX_ARRAY);
        GlStateManager.enableClientState(GL11.GL_COLOR_ARRAY);
        GlStateManager.enableClientState(GL11.GL_TEXTURE_COORD_ARRAY);

        for (int i = 0, count = list.size(); i < count; ++i)
        {
            VertexBuffer vbo = list.get(i);
            // Bind before the pointer setup: the pointer calls take offsets into the bound buffer.
            vbo.bind();
            GlStateManager.vertexPointer(3, GL11.GL_FLOAT, 28, 0);
            GlStateManager.colorPointer(4, GL11.GL_UNSIGNED_BYTE, 28, 12);
            GlStateManager.texCoordPointer(2, GL11.GL_FLOAT, 28, 16);
            GLX.clientActiveTexture(GLX.GL_TEXTURE1);
            GlStateManager.texCoordPointer(2, GL11.GL_SHORT, 28, 24);
            GLX.clientActiveTexture(GLX.GL_TEXTURE0);
            vbo.draw(GL11.GL_QUADS);
        }

        GLX.bindBuffer(GLX.GL_ARRAY_BUFFER, 0);

        // Same teardown as RenderGlobal.renderBlockLayer; a color-array draw leaves the GL
        // current color undefined, so the cached color must be reset.
        GlStateManager.disableClientState(GL11.GL_VERTEX_ARRAY);
        GlStateManager.disableClientState(GL11.GL_COLOR_ARRAY);
        GlStateManager.disableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GLX.clientActiveTexture(GLX.GL_TEXTURE1);
        GlStateManager.disableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GLX.clientActiveTexture(GLX.GL_TEXTURE0);
        GlStateManager.clearColor();
    }

    private void drawBakedChests()
    {
        Minecraft mc = Minecraft.getInstance();
        GlStateManager.enableClientState(GL11.GL_VERTEX_ARRAY);
        GlStateManager.enableClientState(GL11.GL_TEXTURE_COORD_ARRAY);

        for (int bucket = 0; bucket < this.chestVbos.length; ++bucket)
        {
            List<VertexBuffer> list = this.chestVbos[bucket];

            if (list == null || list.isEmpty())
            {
                continue;
            }

            mc.getTextureManager().bind(CHEST_TEXTURES[bucket]);

            for (int i = 0, count = list.size(); i < count; ++i)
            {
                VertexBuffer vbo = list.get(i);
                vbo.bind();
                GlStateManager.vertexPointer(3, GL11.GL_FLOAT, 20, 0);
                GlStateManager.texCoordPointer(2, GL11.GL_FLOAT, 20, 12);
                vbo.draw(GL11.GL_QUADS);
            }
        }

        GLX.bindBuffer(GLX.GL_ARRAY_BUFFER, 0);
        GlStateManager.disableClientState(GL11.GL_VERTEX_ARRAY);
        GlStateManager.disableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
    }

    private void sortTranslucentQuads(double targetX, double targetY, double targetZ, double distance,
                                      float yRot, float xRot, boolean interactiveMotion)
    {
        if (this.translucentBuffer == null || this.translucentBuffer.getVertexCount() <= 4)
        {
            return;
        }

        List<VertexBuffer> list = this.vbos.get(BlockLayer.TRANSLUCENT);

        if (list == null || list.isEmpty())
        {
            return;
        }

        double yaw = Math.toRadians(yRot);
        double pitch = Math.toRadians(xRot);
        float cameraX = (float) (targetX - distance * Math.cos(pitch) * Math.sin(yaw));
        float cameraY = (float) (targetY + distance * Math.sin(pitch));
        float cameraZ = (float) (targetZ + distance * Math.cos(pitch) * Math.cos(yaw));
        long now = System.nanoTime();

        if (Float.isNaN(this.sortedCameraX) == false)
        {
            float dx = cameraX - this.sortedCameraX;
            float dy = cameraY - this.sortedCameraY;
            float dz = cameraZ - this.sortedCameraZ;
            float distSq = dx * dx + dy * dy + dz * dz;

            if (interactiveMotion)
            {
                float motionThresholdSq = Math.max(0.25f, (float) (distance * distance * 0.0025));

                if (distSq < motionThresholdSq || now - this.lastTranslucentSortNanos < INTERACTIVE_TRANSLUCENT_SORT_INTERVAL_NANOS)
                {
                    return;
                }
            }
            else if (distSq < TRANSLUCENT_SORT_EPSILON_SQ)
            {
                return;
            }
        }

        this.translucentBuffer.sortQuads(cameraX, cameraY, cameraZ);
        list.get(0).upload(this.translucentBuffer.getBuffer());
        this.sortedCameraX = cameraX;
        this.sortedCameraY = cameraY;
        this.sortedCameraZ = cameraZ;
        this.lastTranslucentSortNanos = now;
    }

    private void drawTileEntities()
    {
        BlockEntityRenderDispatcher dispatcher = BlockEntityRenderDispatcher.INSTANCE;
        int stackDepth = GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH);
        boolean cleanedTessellator = false;
        boolean prunedAny = false;

        for (int i = 0, count = this.activeTileEntities.size(); i < count; ++i)
        {
            BlockPos pos = this.activeTileEntities.get(i);

            if (this.failedTileEntities.contains(pos))
            {
                continue;
            }

            BlockEntity te = this.access.getBlockEntity(pos);

            if (te == null)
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
            List<BlockPos> remaining = new ArrayList<>(this.activeTileEntities.size());

            for (int i = 0, count = this.activeTileEntities.size(); i < count; ++i)
            {
                BlockPos pos = this.activeTileEntities.get(i);

                if (this.failedTileEntities.contains(pos) == false)
                {
                    remaining.add(pos);
                }
            }

            this.activeTileEntities = remaining;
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
            Tesselator.getInstance().getBuffer().end();
        }
        catch (IllegalStateException ignored)
        {
            // "Not building!": the normal case.
        }
    }

    private void resetTileEntityState()
    {
        GlStateManager.activeTexture(GLX.GL_TEXTURE0);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        Lighting.turnOff();
        GlStateManager.disableRescaleNormal();
        GlStateManager.disableBlend();
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.S);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.T);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.R);
        GlStateManager.disableTexGen(GlStateManager.TexGenMode.Q);
        GlStateManager.enableTexture();
        GlStateManager.enableAlphaTest();
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1f);
        GlStateManager.enableDepthTest();
        GlStateManager.depthFunc(GL11.GL_LEQUAL);
        GlStateManager.depthMask(true);
        GlStateManager.color4f(1f, 1f, 1f, 1f);
    }

    /**
     * Bakes static closed chests directly into per-texture VBOs during tessellation instead of
     * issuing immediate-mode draw calls and neighbor lookups for every chest on every frame.
     */
    private void bakeChest(BlockPos pos, BlockState state, ChestBlock block)
    {
        Direction facing = state.get(ChestBlock.FACING);
        BlockPos negativePos = facing.getAxis() == Direction.Axis.Z ? pos.west() : pos.north();
        BlockPos positivePos = facing.getAxis() == Direction.Axis.Z ? pos.east() : pos.south();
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
            BlockPos beyond = facing.getAxis() == Direction.Axis.Z ? negativePos.west() : negativePos.north();
            negativeChest = this.isSameChest(beyond, block, facing) == false;
        }

        if (positiveChest)
        {
            BlockPos beyond = facing.getAxis() == Direction.Axis.Z ? positivePos.east() : positivePos.south();
            positiveChest = this.isSameChest(beyond, block, facing) == false;
        }

        if (negativeChest)
        {
            return;
        }

        int bucket = (block.type == ChestBlock.Type.TRAP ? 2 : 0) + (positiveChest ? 1 : 0);
        BufferBuilder buffer = this.chestBuildingBuffers[bucket];

        if (buffer == null)
        {
            buffer = new BufferBuilder(INITIAL_CHEST_BUFFER_INTS);
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormat.POSITION_TEX);
            this.chestBuildingBuffers[bucket] = buffer;
        }

        float[] template = positiveChest ? getDoubleChestTemplate() : getSingleChestTemplate();
        int metadata = block.getMetadataFromState(state);
        float posX = pos.getX();
        float posY = pos.getY();
        float posZ = pos.getZ();

        for (int i = 0; i < template.length; i += 5)
        {
            float cx = template[i];
            float cy = template[i + 1];
            float cz = template[i + 2];
            float u = template[i + 3];
            float v = template[i + 4];
            float rx;
            float rz;

            if (metadata == 2)
            {
                rx = -cx;
                rz = -cz;
            }
            else if (metadata == 4)
            {
                rx = cz;
                rz = -cx;
            }
            else if (metadata == 5)
            {
                rx = -cz;
                rz = cx;
            }
            else
            {
                rx = cx;
                rz = cz;
            }

            if (metadata == 2 && positiveChest)
            {
                rx += 1.0f;
            }
            else if (metadata == 5 && positiveChest)
            {
                rz -= 1.0f;
            }

            float wx = posX + rx + 0.5f;
            float wy = posY + 0.5f - cy;
            float wz = posZ + 0.5f - rz;
            buffer.vertex(wx, wy, wz).texture(u, v).nextVertex();
        }

        if (buffer.getVertexCount() >= MAX_CHEST_CHUNK_VERTICES)
        {
            this.flushChestBuffer(bucket, buffer, true);
        }
    }

    private static float[] getSingleChestTemplate()
    {
        if (singleChestTemplate == null)
        {
            singleChestTemplate = extractChestTemplate(new ChestModel());
        }

        return singleChestTemplate;
    }

    private static float[] getDoubleChestTemplate()
    {
        if (doubleChestTemplate == null)
        {
            doubleChestTemplate = extractChestTemplate(new LargeChestModel());
        }

        return doubleChestTemplate;
    }

    /**
     * Extracts the static closed chest vertices once into a compact {@code [cx, cy, cz, u, v, ...]}
     * template centered around {@code (0.5, 0.5, 0.5)} in chest-local space.
     */
    private static float[] extractChestTemplate(ChestModel model)
    {
        model.lid.rotationX = 0f;
        model.lock.rotationX = 0f;
        ModelPart[] parts = { model.lid, model.lock, model.base };
        BufferBuilder temp = new BufferBuilder(512);
        List<Float> coords = new ArrayList<>(72 * 5);
        float scale = 0.0625f;

        for (ModelPart part : parts)
        {
            if (part.invisible || part.visible == false)
            {
                continue;
            }

            float ox = part.translateX + part.x * scale - 0.5f;
            float oy = part.translateY + part.y * scale - 0.5f;
            float oz = part.translateZ + part.z * scale - 0.5f;
            temp.begin(GL11.GL_QUADS, DefaultVertexFormat.ENTITY);

            for (Box box : part.boxes)
            {
                box.compile(temp, scale);
            }

            temp.end();
            int vertexCount = temp.getVertexCount();
            int stride = temp.getFormat().getVertexSize();
            ByteBuffer bytes = temp.getBuffer();

            for (int v = 0; v < vertexCount; ++v)
            {
                int base = v * stride;
                coords.add(bytes.getFloat(base) + ox);
                coords.add(bytes.getFloat(base + 4) + oy);
                coords.add(bytes.getFloat(base + 8) + oz);
                coords.add(bytes.getFloat(base + 12));
                coords.add(bytes.getFloat(base + 16));
            }

            temp.clear();
        }

        float[] result = new float[coords.size()];

        for (int i = 0; i < result.length; ++i)
        {
            result[i] = coords.get(i);
        }

        return result;
    }

    private boolean isSameChest(BlockPos pos, ChestBlock chest, Direction facing)
    {
        BlockState neighbor = this.access.getBlockState(pos);
        return neighbor.getBlock() instanceof ChestBlock &&
               ((ChestBlock) neighbor.getBlock()).type == chest.type &&
               neighbor.get(ChestBlock.FACING) == facing;
    }

    public void close()
    {
        for (BufferBuilder buffer : this.buildingBuffers.values())
        {
            buffer.end();
            buffer.clear();
        }

        this.buildingBuffers.clear();

        for (int i = 0; i < this.chestBuildingBuffers.length; ++i)
        {
            BufferBuilder buffer = this.chestBuildingBuffers[i];

            if (buffer != null)
            {
                buffer.end();
                buffer.clear();
                this.chestBuildingBuffers[i] = null;
            }
        }

        for (List<VertexBuffer> list : this.vbos.values())
        {
            for (int i = 0, count = list.size(); i < count; ++i)
            {
                list.get(i).delete();
            }
        }

        this.vbos.clear();

        for (int i = 0; i < this.chestVbos.length; ++i)
        {
            List<VertexBuffer> list = this.chestVbos[i];

            if (list != null)
            {
                for (int j = 0, count = list.size(); j < count; ++j)
                {
                    list.get(j).delete();
                }

                this.chestVbos[i] = null;
            }
        }

        this.hasBakedChests = false;
        this.activeTileEntities.clear();
        this.failedTileEntities.clear();
        this.translucentBuffer = null;
        this.sortedCameraX = Float.NaN;
        this.sortedCameraY = Float.NaN;
        this.sortedCameraZ = Float.NaN;
        this.lastTranslucentSortNanos = 0L;
    }
}
