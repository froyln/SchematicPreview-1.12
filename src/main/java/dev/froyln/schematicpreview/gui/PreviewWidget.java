package dev.froyln.schematicpreview.gui;

import malilib.gui.widget.IconWidget;
import malilib.render.RenderContext;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import litematica.schematic.ISchematic;
import malilib.gui.BaseScreen;
import malilib.gui.util.ScreenContext;
import malilib.gui.widget.InteractableWidget;
import malilib.render.ShapeRenderUtils;
import malilib.render.text.StyledTextLine;
import org.lwjgl.opengl.GL11;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import com.google.common.collect.ImmutableList;
import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.gui.GifExportJob;
import dev.froyln.schematicpreview.render.PreviewCache;
import dev.froyln.schematicpreview.render.PreviewRenderer;
import dev.froyln.schematicpreview.render.PreviewRenderUtils;

/**
 * Live 3D render of a schematic, tessellated and cached by {@link PreviewCache}. Each instance
 * (side panel, fullscreen) owns its own {@link RenderTarget} sized to its own pixel dimensions,
 * and its own camera state; the tessellated geometry itself is shared via the cache.
 */
public class PreviewWidget extends InteractableWidget
{
    private static final int BUTTON_SIZE = 12;
    private static final int CROP_HANDLE_SIZE = 6;
    private static final int CROP_DRAG_NONE = 0;
    private static final int CROP_DRAG_NEW = 1;
    private static final int CROP_DRAG_MOVE = 2;
    private static final int CROP_DRAG_RESIZE = 3;
    private static final double MIN_DISTANCE = 1.5;

    private final Path path;
    private final boolean sidePanelWidget;
    private final boolean fullscreenButtonOnly;
    @Nullable private RenderTarget fbo;

    private boolean cameraInitialized;
    private float yRot;
    private float xRot;
    private double distance;
    private double targetX;
    private double targetY;
    private double targetZ;
    private double centerX;
    private double centerY;
    private double centerZ;
    private double defaultDistance;
    private boolean usingPreset = true;
    private boolean hasSelectedPreset;
    private float presetYRot = 45f;
    private float presetXRot = 30f;
    private int lastFitWidth;
    private int lastFitHeight;
    @Nullable private PreviewRenderer previewRenderer;
    private boolean fboRendered;
    private long lastRenderSignature;
    private int lastRendererIdentity;
    private boolean autoRotate;
    private double rotationSpeed = 30.0;
    private int rotationDirection = 1;
    private long lastRenderNanos;
    private float brightness = 15f;
    private boolean gammaOverride;
    private double maxDistance = 64.0;

    @Nullable private Consumer<BufferedImage> pendingCapture;
    private int captureWidth;
    private int captureHeight;
    private boolean captureFit;
    private boolean captureCrop;
    @Nullable private GifExportJob gifExport;
    private int gifFramesQueued;
    private float gifStartYRot;
    private float gifStartXRot;
    private double gifStartDistance;
    private int gifWidth;
    private int gifHeight;
    private boolean gifFit;
    private boolean gifCrop;
    private double gifFov;
    private double gifTargetX;
    private double gifTargetY;
    private double gifTargetZ;
    private float gifBrightness;
    private boolean gifGammaOverride;
    private boolean gifRenderTileEntities;
    private boolean gifFinishSent;
    private int gifRotationDirection;
    private double gifCropCenterX;
    private double gifCropCenterY;
    private double gifCropHeight;
    private double gifCropWidth;
    private boolean cropSelecting;
    private int cropStartX;
    private int cropStartY;
    private int cropX;
    private int cropY;
    private int cropWidth;
    private int cropHeight;
    private double[] cropFraming;
    private int cropDragMode;
    private int cropDragMouseX;
    private int cropDragMouseY;
    private int cropDragOriginX;
    private int cropDragOriginY;
    private int cropAnchorX;
    private int cropAnchorY;
    private boolean cropDragFromLeft;
    private boolean cropDragFromTop;
    private boolean cropResizeX;
    private boolean cropResizeY;
    private double outputAspect;
    private boolean showFitCapture;
    @Nullable private Runnable manualViewListener;

    private boolean freecam;
    private int hoveredOverlayButton;
    private boolean dragging;
    private int dragButton;
    private int dragStartMouseX;
    private int dragStartMouseY;
    private float dragStartYRot;
    private float dragStartXRot;
    private double dragStartTargetX;
    private double dragStartTargetY;
    private double dragStartTargetZ;

    public PreviewWidget(int x, int y, int width, int height, Path path)
    {
        this(x, y, width, height, path, false, false);
    }

    public PreviewWidget(int x, int y, int width, int height, Path path, boolean sidePanelWidget)
    {
        this(x, y, width, height, path, sidePanelWidget, false);
    }

    public PreviewWidget(int x, int y, int width, int height, Path path, boolean sidePanelWidget, boolean fullscreenButtonOnly)
    {
        super(x, y, width, height);

        this.path = path;
        this.sidePanelWidget = sidePanelWidget;
        this.fullscreenButtonOnly = fullscreenButtonOnly;
        // MaLiLib only sends mouse events to the widgets that ask for them
        this.canReceiveMouseClicks = true;
        this.canReceiveMouseScrolls = true;
        this.canReceiveMouseMoves = true;
        // So that a drag also ends when the button is released outside the preview
        this.setShouldReceiveOutsideClicks(true);
    }

    public Path getPath()
    {
        return this.path;
    }

    public boolean isFullscreenButtonOnly()
    {
        return this.fullscreenButtonOnly;
    }

    private boolean isButtonOnlyMode()
    {
        return this.fullscreenButtonOnly ||
               (this.sidePanelWidget && Configs.Menu.SHOW_SIDE_PANEL_PREVIEW.getBooleanValue() == false);
    }

    private void openFullscreen()
    {
        BaseScreen.openScreenWithParent(new PreviewFullscreenScreen(this.path));
    }

    public void resetView(float yRot, float xRot)
    {
        this.presetYRot = yRot;
        this.presetXRot = xRot;
        this.hasSelectedPreset = true;

        if (this.cameraInitialized)
        {
            this.targetX = this.centerX;
            this.targetY = this.centerY;
            this.targetZ = this.centerZ;
            this.distance = this.defaultDistance;
            this.maxDistance = this.defaultDistance * 8.0;
            this.yRot = yRot;
            this.xRot = MathHelper.clamp(xRot, -90f, 90f);
            this.freecam = false;
            this.usingPreset = true;
        }
    }

    public void resetSelectedView()
    {
        this.resetView(this.presetYRot, this.presetXRot);
    }

    public void setManualViewListener(Runnable listener)
    {
        this.manualViewListener = listener;
    }

    private void markManualView()
    {
        this.usingPreset = false;

        if (this.manualViewListener != null)
        {
            this.manualViewListener.run();
        }
    }

    public void toggleAutoRotate()
    {
        this.autoRotate = !this.autoRotate;
        this.lastRenderNanos = System.nanoTime();
    }

    public void toggleRotationDirection()
    {
        this.rotationDirection = -this.rotationDirection;
    }

    public boolean isAutoRotate()
    {
        return this.autoRotate;
    }

    public double getRotationSpeed()
    {
        return this.rotationSpeed;
    }

    public void setRotationSpeed(double speed)
    {
        if (Double.isFinite(speed))
        {
            this.rotationSpeed = Math.max(0.0, Math.min(180.0, speed));
        }
    }

    public boolean isRotationClockwise()
    {
        return this.rotationDirection > 0;
    }

    public float getBrightness()
    {
        return this.brightness;
    }

    public boolean isGammaOverride()
    {
        return this.gammaOverride;
    }

    public void setBrightness(float value)
    {
        this.brightness = Math.max(0f, Math.min(15f, value));
    }

    public void toggleGammaOverride()
    {
        this.gammaOverride = !this.gammaOverride;
    }

    public void resetLighting()
    {
        this.brightness = 15f;
        this.gammaOverride = false;
    }

    private boolean isOverFullscreenButton(int mouseX, int mouseY)
    {
        if (this.sidePanelWidget == false)
        {
            return false;
        }

        int x = this.getFullscreenButtonX();
        int y = this.getY() + 2;
        return mouseX >= x && mouseX < x + BUTTON_SIZE && mouseY >= y && mouseY < y + BUTTON_SIZE;
    }

    private boolean isOverFreecamButton(int mouseX, int mouseY)
    {
        if (this.isButtonOnlyMode())
        {
            return false;
        }

        int x = this.getFreecamButtonX();
        int y = this.getY() + 2;
        return mouseX >= x && mouseX < x + BUTTON_SIZE && mouseY >= y && mouseY < y + BUTTON_SIZE;
    }

    private int getFullscreenButtonX()
    {
        return this.getRight() - 2 - BUTTON_SIZE;
    }

    private int getFreecamButtonX()
    {
        return this.sidePanelWidget ? this.getFullscreenButtonX() - 2 - BUTTON_SIZE : this.getRight() - 2 - BUTTON_SIZE;
    }

    private void updateHoveredOverlayButton(int mouseX, int mouseY)
    {
        if (this.isOverFullscreenButton(mouseX, mouseY))
        {
            this.hoveredOverlayButton = 1;
        }
        else if (this.isOverFreecamButton(mouseX, mouseY))
        {
            this.hoveredOverlayButton = 2;
        }
        else
        {
            this.hoveredOverlayButton = 0;
        }
    }

    @Override
    public boolean hasHoverText()
    {
        return this.hoveredOverlayButton != 0 || super.hasHoverText();
    }

    @Override
    public ImmutableList<StyledTextLine> getHoverText()
    {
        if (this.hoveredOverlayButton == 1)
        {
            return ImmutableList.of(StyledTextLine.translateFirstLine("schematicpreview.button.fullscreen"));
        }

        if (this.hoveredOverlayButton == 2)
        {
            return ImmutableList.of(StyledTextLine.translateFirstLine("schematicpreview.button.freecam"));
        }

        return super.getHoverText();
    }

    @Override
    protected boolean onMouseClicked(int mouseX, int mouseY, int mouseButton)
    {
        if (mouseButton == 0 && this.isOverFullscreenButton(mouseX, mouseY))
        {
            this.openFullscreen();
            return true;
        }

        if (this.gifExport != null && this.gifExport.isFinished() == false)
        {
            return true;
        }

        if (this.isButtonOnlyMode())
        {
            return false;
        }

        if (mouseButton == 0 && this.isOverFreecamButton(mouseX, mouseY))
        {
            this.freecam = !this.freecam;
            return true;
        }

        if (mouseButton == 0 || mouseButton == 1)
        {
            if (this.cropSelecting && mouseButton == 0)
            {
                int localX = MathHelper.clamp(mouseX - this.getX(), 0, this.getWidth());
                int localY = MathHelper.clamp(mouseY - this.getY(), 0, this.getHeight());
                int corner = this.getCropCorner(localX, localY);

                if (corner >= 0)
                {
                    this.cropDragMode = CROP_DRAG_RESIZE;
                    this.cropDragFromLeft = corner == 0 || corner == 2 || corner == 7;
                    this.cropDragFromTop = corner == 0 || corner == 1 || corner == 4;
                    this.cropResizeX = corner < 4 || corner == 5 || corner == 7;
                    this.cropResizeY = corner < 4 || corner == 4 || corner == 6;
                    this.cropAnchorX = this.cropDragFromLeft ? this.cropX + this.cropWidth : this.cropX;
                    this.cropAnchorY = this.cropDragFromTop ? this.cropY + this.cropHeight : this.cropY;
                }
                else if (this.hasCropSelection() && localX >= this.cropX && localX <= this.cropX + this.cropWidth &&
                         localY >= this.cropY && localY <= this.cropY + this.cropHeight)
                {
                    this.cropDragMode = CROP_DRAG_MOVE;
                    this.cropDragMouseX = localX;
                    this.cropDragMouseY = localY;
                    this.cropDragOriginX = this.cropX;
                    this.cropDragOriginY = this.cropY;
                }
                else
                {
                    this.cropDragMode = CROP_DRAG_NEW;
                    this.cropStartX = localX;
                    this.cropStartY = localY;
                    this.cropX = this.cropStartX;
                    this.cropY = this.cropStartY;
                    this.cropWidth = 0;
                    this.cropHeight = 0;
                    this.cropFraming = null;
                }

                this.dragging = true;
                this.dragButton = mouseButton;
                return true;
            }

            this.dragging = true;
            this.dragButton = mouseButton;
            this.dragStartMouseX = mouseX;
            this.dragStartMouseY = mouseY;
            this.dragStartYRot = this.yRot;
            this.dragStartXRot = this.xRot;
            this.dragStartTargetX = this.targetX;
            this.dragStartTargetY = this.targetY;
            this.dragStartTargetZ = this.targetZ;
            return true;
        }

        return super.onMouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    public void onMouseReleased(int mouseX, int mouseY, int mouseButton)
    {
        this.dragging = false;
        this.cropDragMode = CROP_DRAG_NONE;
        super.onMouseReleased(mouseX, mouseY, mouseButton);
    }

    @Override
    public boolean onMouseMoved(int mouseX, int mouseY)
    {
        this.updateHoveredOverlayButton(mouseX, mouseY);

        if (this.dragging)
        {
            if (this.cropSelecting && this.dragButton == 0 && this.cropDragMode != CROP_DRAG_NONE)
            {
                int endX = MathHelper.clamp(mouseX - this.getX(), 0, this.getWidth());
                int endY = MathHelper.clamp(mouseY - this.getY(), 0, this.getHeight());

                if (this.cropDragMode == CROP_DRAG_MOVE)
                {
                    int[] bounds = CaptureCropMath.move(this.cropDragOriginX, this.cropDragOriginY,
                            this.cropWidth, this.cropHeight, endX - this.cropDragMouseX, endY - this.cropDragMouseY,
                            this.getWidth(), this.getHeight());
                    this.cropX = bounds[0];
                    this.cropY = bounds[1];
                    this.updateCropFraming();
                    return true;
                }

                if (this.cropDragMode == CROP_DRAG_RESIZE)
                {
                    int[] bounds = CaptureCropMath.resizeFree(this.cropAnchorX, this.cropAnchorY, endX, endY,
                            this.cropDragFromLeft, this.cropDragFromTop, this.cropResizeX, this.cropResizeY,
                            this.cropX, this.cropY, this.cropWidth, this.cropHeight, this.getWidth(), this.getHeight());
                    this.cropX = bounds[0];
                    this.cropY = bounds[1];
                    this.cropWidth = bounds[2];
                    this.cropHeight = bounds[3];
                    this.updateCropFraming();
                    return true;
                }

                this.cropX = Math.min(this.cropStartX, endX);
                this.cropY = Math.min(this.cropStartY, endY);
                this.cropWidth = Math.abs(endX - this.cropStartX);
                this.cropHeight = Math.abs(endY - this.cropStartY);
                this.updateCropFraming();
                return true;
            }

            this.markManualView();
            int dx = mouseX - this.dragStartMouseX;
            int dy = mouseY - this.dragStartMouseY;
            boolean rotating = (this.dragButton == 0) != this.freecam;

            if (rotating)
            {
                this.yRot = this.dragStartYRot + dx * 0.5f;
                this.xRot = MathHelper.clamp(this.dragStartXRot - dy * 0.5f, -90f, 90f);
            }
            else
            {
                // ponytail: pan uses a yaw-only right vector and world-up, ignoring pitch -
                // good enough for a preview pan, a full trackball basis isn't worth it here.
                double yawRad = Math.toRadians(this.dragStartYRot);
                double rightX = Math.cos(yawRad);
                double rightZ = Math.sin(yawRad);
                double panScale = this.distance / 300.0;

                this.targetX = this.dragStartTargetX - dx * rightX * panScale;
                this.targetZ = this.dragStartTargetZ - dx * rightZ * panScale;
                this.targetY = this.dragStartTargetY + dy * panScale;
            }

            return true;
        }

        return super.onMouseMoved(mouseX, mouseY);
    }

    @Override
    protected boolean onMouseScrolled(int mouseX, int mouseY, double mouseWheelDelta, double horizontalWheelDelta)
    {
        if (this.isButtonOnlyMode())
        {
            return false;
        }

        if (this.gifExport != null && this.gifExport.isFinished() == false)
        {
            return true;
        }

        this.markManualView();
        double factor = mouseWheelDelta < 0 ? 1.1 : (1.0 / 1.1);
        this.distance = MathHelper.clamp(this.distance * factor, MIN_DISTANCE, this.maxDistance);
        return true;
    }

    @Override
    public void renderAt(int x, int y, float z, ScreenContext ctx)
    {
        super.renderAt(x, y, z, ctx);

        int width = this.getWidth();
        int height = this.getHeight();

        if (width <= 0 || height <= 0)
        {
            return;
        }

        if (this.isButtonOnlyMode())
        {
            if (this.fbo != null)
            {
                this.fbo.destroyBuffers();
                this.fbo = null;
                this.fboRendered = false;
            }

            this.renderOverlayButtons(x, y, ctx);
            return;
        }

        if (net.minecraft.client.render.platform.GLX.useFbo() == false)
        {
            this.cancelGifExport();
            if (this.pendingCapture != null)
            {
                Consumer<BufferedImage> callback = this.pendingCapture;
                this.pendingCapture = null;
                callback.accept(null);
            }

            PreviewRenderUtils.renderPlaceholder(x, y, width, height, z, "schematicpreview.label.preview.unavailable", ctx);
            return;
        }

        CompletableFuture<PreviewCache.LoadedSchematic> future = PreviewCache.getLoadedSchematic(this.path);

        if (future.isDone() == false)
        {
            PreviewRenderUtils.renderPlaceholder(x, y, width, height, z, "schematicpreview.label.preview.loading", ctx);
            this.renderOverlayButtons(x, y, ctx);
            return;
        }

        PreviewCache.LoadedSchematic loaded = future.getNow(null);

        if (loaded == null || loaded.schematic == null)
        {
            String key = loaded != null && loaded.tooLarge
                    ? "schematicpreview.label.preview.too_large"
                    : "schematicpreview.label.preview.invalid";
            PreviewRenderUtils.renderPlaceholder(x, y, width, height, z, key, ctx);
            return;
        }

        // Uses off-thread computed block count so large schematics never stall the render thread.
        if (loaded.blockCount > Configs.Preview.PREVIEW_MAX_BLOCKS.getIntegerValue())
        {
            PreviewRenderUtils.renderPlaceholder(x, y, width, height, z, "schematicpreview.label.preview.too_large", ctx);
            return;
        }

        PreviewRenderer renderer = PreviewCache.getRenderer(this.path, loaded.schematic);
        this.previewRenderer = renderer;

        if (this.cameraInitialized == false)
        {
            Vec3d center = renderer.getCenter();
            this.centerX = center.x;
            this.centerY = center.y;
            this.centerZ = center.z;
            this.targetX = center.x;
            this.targetY = center.y;
            this.targetZ = center.z;
            this.defaultDistance = renderer.getDefaultDistance(Configs.Preview.PREVIEW_FOV.getDoubleValue(), this.outputAspect > 0 ? this.outputAspect : (double) width / height);
            this.distance = this.defaultDistance;
            this.maxDistance = this.defaultDistance * 8.0;
            this.lastFitWidth = width;
            this.lastFitHeight = height;
            this.yRot = this.hasSelectedPreset ? this.presetYRot : (float) Configs.Preview.PREVIEW_ROTATION_Y.getDoubleValue();
            this.xRot = this.hasSelectedPreset ? MathHelper.clamp(this.presetXRot, -90f, 90f) :
                    (float) Configs.Preview.PREVIEW_ROTATION_X.getDoubleValue();
            this.presetYRot = this.yRot;
            this.presetXRot = this.xRot;
            this.cameraInitialized = true;
        }

        if (PreviewCache.tickPriorityRenderer(renderer) == false)
        {
            PreviewRenderUtils.renderPlaceholder(x, y, width, height, z, "schematicpreview.label.preview.loading", ctx);
            this.renderOverlayButtons(x, y, ctx);
            return;
        }

        this.advanceAutoRotation();

        this.drawSceneToFbo(width, height, renderer);
        PreviewRenderUtils.blitFramebuffer(this.fbo, x, y, width, height, z);
        this.renderCropOverlay(x, y);
        this.renderOverlayButtons(x, y, ctx);
        this.serviceCaptureRequest(renderer);
        this.serviceGifExport(renderer);
    }

    private void advanceAutoRotation()
    {
        long now = System.nanoTime();

        if (this.lastRenderNanos == 0L)
        {
            this.lastRenderNanos = now;
            return;
        }

        double elapsed = Math.max(0.0, (now - this.lastRenderNanos) / 1000000000.0);
        this.lastRenderNanos = now;

        if (this.autoRotate && this.dragging == false && this.freecam == false &&
            (this.gifExport == null || this.gifExport.isFinished()))
        {
            this.yRot += elapsed * this.getRotationSpeed() * this.rotationDirection;
        }
    }

    /**
     * Resolves a pending {@link #requestCapture(Consumer)} right after this frame's
     * {@link #drawSceneToFbo}, so the capture sees the same GL state and tessellation progress
     * as the on-screen draw - a click handler runs during input processing, before either.
     */
    private void serviceCaptureRequest(PreviewRenderer renderer)
    {
        if (this.pendingCapture == null)
        {
            return;
        }

        Consumer<BufferedImage> callback = this.pendingCapture;
        this.pendingCapture = null;

        if (renderer.isTessellationDone() == false || this.fbo == null)
        {
            callback.accept(null);
            return;
        }

        boolean sizedCapture = this.captureWidth > 0 && this.captureHeight > 0;
        int width = sizedCapture ? this.captureWidth : this.fbo.viewWidth;
        int height = sizedCapture ? this.captureHeight : this.fbo.viewHeight;
        double fov = Configs.Preview.PREVIEW_FOV.getDoubleValue();
        double distance = sizedCapture && this.captureFit && this.captureCrop == false ? renderer.getDefaultDistance(fov, (double) width / height) : this.distance;
        BufferedImage image;

        try
        {
            image = this.captureOutput(renderer, width, height, fov, this.yRot, this.xRot, distance,
                    this.captureFit && this.captureCrop == false ? this.centerX : this.targetX,
                    this.captureFit && this.captureCrop == false ? this.centerY : this.targetY,
                    this.captureFit && this.captureCrop == false ? this.centerZ : this.targetZ, this.captureCrop, true, Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue());
        }
        catch (RuntimeException e)
        {
            callback.accept(null);
            return;
        }
        callback.accept(image);
    }

    private void drawSceneToFbo(int width, int height, PreviewRenderer renderer)
    {
        int scale = PreviewRenderUtils.getGuiScaleFactor(this.mc);
        int texWidth = Math.max(1, width * scale);
        int texHeight = Math.max(1, height * scale);

        if (this.fbo == null || this.fbo.viewWidth != texWidth || this.fbo.viewHeight != texHeight)
        {
            if (this.fbo != null)
            {
                this.fbo.destroyBuffers();
                this.fbo = null;
            }

            this.fbo = new RenderTarget(texWidth, texHeight, true);
            this.fbo.setFilterMode(GL11.GL_NEAREST);
            this.fboRendered = false;
        }

        double fov = Configs.Preview.PREVIEW_FOV.getDoubleValue();

        if (this.outputAspect > 0 && this.cropSelecting == false)
        {
            double frameHeight = Math.min(1.0, (double) width / height / this.outputAspect);
            fov = Math.toDegrees(2.0 * Math.atan(Math.tan(Math.toRadians(fov) / 2.0) / frameHeight));
        }

        boolean fit = this.showFitCapture && this.cropSelecting == false;
        double renderDistance = fit ? this.defaultDistance : this.distance;
        double renderTargetX = fit ? this.centerX : this.targetX;
        double renderTargetY = fit ? this.centerY : this.targetY;
        double renderTargetZ = fit ? this.centerZ : this.targetZ;
        boolean renderTileEntities = Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue();
        float effectiveBrightness = this.sidePanelWidget ? 15f : this.brightness;
        boolean effectiveGamma = this.sidePanelWidget == false && this.gammaOverride;
        boolean interactiveMotion = this.dragging || (this.autoRotate && this.freecam == false &&
                (this.gifExport == null || this.gifExport.isFinished()));
        int rendererId = System.identityHashCode(renderer);
        long signature = computeRenderSignature(texWidth, texHeight, fov, this.yRot, this.xRot,
                renderDistance, renderTargetX, renderTargetY, renderTargetZ,
                renderTileEntities, effectiveBrightness, effectiveGamma, interactiveMotion);

        if (this.fboRendered && this.lastRenderSignature == signature && this.lastRendererIdentity == rendererId)
        {
            return;
        }

        this.fbo.bindWrite(true);

        try
        {
            renderer.draw(texWidth, texHeight, fov, this.yRot, this.xRot, renderDistance,
                          renderTargetX, renderTargetY, renderTargetZ,
                          renderTileEntities, false,
                          effectiveBrightness, effectiveGamma, interactiveMotion);
            this.fboRendered = true;
            this.lastRenderSignature = signature;
            this.lastRendererIdentity = rendererId;
        }
        finally
        {
            this.mc.getRenderTarget().bindWrite(true);
        }
    }

    private static long computeRenderSignature(int texWidth, int texHeight, double fov, float yRot, float xRot,
                                               double distance, double targetX, double targetY, double targetZ,
                                               boolean renderTileEntities, float brightness, boolean gammaOverride,
                                               boolean interactiveMotion)
    {
        long hash = 31L * texWidth + texHeight;
        hash = 31L * hash + Double.doubleToLongBits(fov);
        hash = 31L * hash + Float.floatToIntBits(yRot);
        hash = 31L * hash + Float.floatToIntBits(xRot);
        hash = 31L * hash + Double.doubleToLongBits(distance);
        hash = 31L * hash + Double.doubleToLongBits(targetX);
        hash = 31L * hash + Double.doubleToLongBits(targetY);
        hash = 31L * hash + Double.doubleToLongBits(targetZ);
        hash = 31L * hash + Float.floatToIntBits(brightness);
        hash = 31L * hash + (renderTileEntities ? 1L : 0L);
        hash = 31L * hash + (gammaOverride ? 1L : 0L);
        return 31L * hash + (interactiveMotion ? 1L : 0L);
    }

    private void renderOverlayButtons(int x, int y, ScreenContext ctx)
    {
        this.updateHoveredOverlayButton(ctx.mouseX, ctx.mouseY);
        int barY = this.getY() + 2;

        if (this.sidePanelWidget)
        {
            ShapeRenderUtils.renderRectangle(this.getFullscreenButtonX(), barY, this.getZ() + 2f, BUTTON_SIZE, BUTTON_SIZE, 0x80000000, RenderContext.DUMMY);
            SchematicPreviewIcons.FULLSCREEN.renderAt(this.getFullscreenButtonX(), barY, this.getZ() + 2.5f, IconWidget.getVariantIndex(true, this.isOverFullscreenButton(ctx.mouseX, ctx.mouseY)), ctx);
        }

        if (this.isButtonOnlyMode() == false)
        {
            int freecamColor = this.freecam ? 0xFF3070FF : 0x80000000;
            ShapeRenderUtils.renderRectangle(this.getFreecamButtonX(), barY, this.getZ() + 2f, BUTTON_SIZE, BUTTON_SIZE, freecamColor, RenderContext.DUMMY);
            SchematicPreviewIcons.FREECAM.renderAt(this.getFreecamButtonX(), barY, this.getZ() + 2.5f, IconWidget.getVariantIndex(true, this.isOverFreecamButton(ctx.mouseX, ctx.mouseY)), ctx);
        }
    }

    /**
     * Asks for the current view as a transparent-background image. {@code callback} runs on the
     * next render frame, with {@code null} if nothing has rendered yet or tessellation is
     * still in progress.
     */
    public void requestCapture(Consumer<BufferedImage> callback)
    {
        if (this.cameraInitialized == false || this.fbo == null)
        {
            callback.accept(null);
            return;
        }

        this.captureWidth = 0;
        this.captureHeight = 0;
        this.captureFit = false;
        this.captureCrop = false;
        this.pendingCapture = callback;
    }

    public void requestCapture(int width, int height, boolean fit, Consumer<BufferedImage> callback)
    {
        this.requestCapture(width, height, fit, false, callback);
    }

    public void requestCapture(int width, int height, boolean fit, boolean crop, Consumer<BufferedImage> callback)
    {
        if (this.isReadyForExport() == false || GifCaptureMath.areDimensionsValid(width, height) == false)
        {
            callback.accept(null);
            return;
        }

        this.captureWidth = width;
        this.captureHeight = height;
        this.captureFit = fit;
        this.captureCrop = crop;
        this.pendingCapture = image -> {
            this.captureWidth = 0;
            this.captureHeight = 0;
            this.captureCrop = false;
            callback.accept(image);
        };
    }

    public GifExportJob startGifExport(int width, int height, int fps, double durationSeconds, boolean fit, boolean crop)
    {
        if (this.isReadyForExport() == false)
        {
            throw new IllegalArgumentException("Preview is not ready");
        }

        if (this.gifExport != null && this.gifExport.isFinished() == false)
        {
            throw new IllegalStateException("A GIF export is already running");
        }

        this.gifExport = new GifExportJob(this.path, width, height, fps, durationSeconds);
        this.gifFramesQueued = 0;
        this.gifFinishSent = false;
        this.gifStartYRot = this.yRot;
        this.gifStartXRot = this.xRot;
        this.gifStartDistance = this.distance;
        this.gifWidth = width;
        this.gifHeight = height;
        this.gifFit = fit;
        this.gifCrop = crop;
        this.gifFov = Configs.Preview.PREVIEW_FOV.getDoubleValue();
        this.gifTargetX = fit && crop == false ? this.centerX : this.targetX;
        this.gifTargetY = fit && crop == false ? this.centerY : this.targetY;
        this.gifTargetZ = fit && crop == false ? this.centerZ : this.targetZ;
        this.gifRotationDirection = this.rotationDirection;
        double[] cropFraming = this.cropFraming != null ? this.cropFraming : CaptureCropMath.normalize(
                this.cropX, this.cropY, this.cropWidth, this.cropHeight, this.getWidth(), this.getHeight());
        this.gifCropCenterX = cropFraming[0];
        this.gifCropCenterY = cropFraming[1];
        this.gifCropWidth = cropFraming[2];
        this.gifCropHeight = cropFraming[3];
        this.gifBrightness = this.getBrightness();
        this.gifGammaOverride = this.isGammaOverride();
        this.gifRenderTileEntities = Configs.Preview.RENDER_TILE_ENTITIES.getBooleanValue();
        this.dragging = false;
        this.lastRenderNanos = System.nanoTime();
        return this.gifExport;
    }

    public boolean isReadyForExport()
    {
        return net.minecraft.client.render.platform.GLX.useFbo() &&
                this.cameraInitialized && this.fbo != null && this.previewRenderer != null && this.previewRenderer.isTessellationDone();
    }

    @Nullable
    public ISchematic getSchematic()
    {
        CompletableFuture<PreviewCache.LoadedSchematic> future = PreviewCache.getLoadedSchematic(this.path);

        if (future.isDone() == false)
        {
            return null;
        }

        PreviewCache.LoadedSchematic loaded = future.getNow(null);
        return loaded != null ? loaded.schematic : null;
    }

    @Nullable
    public GifExportJob getGifExport()
    {
        return this.gifExport;
    }

    public int getGifFramesCaptured()
    {
        return this.gifFramesQueued;
    }

    public void cancelGifExport()
    {
        if (this.gifExport != null)
        {
            this.gifExport.cancel();
        }
    }

    private void serviceGifExport(PreviewRenderer renderer)
    {
        GifExportJob job = this.gifExport;

        if (job == null || job.isFinished() || job.isCancelled() || job.getError() != null || renderer.isTessellationDone() == false)
        {
            return;
        }

        int frameCount = job.getFrameCount();

        if (this.gifFramesQueued >= frameCount)
        {
            if (this.gifFinishSent == false)
            {
                this.gifFinishSent = job.finish();
            }

            return;
        }

        if (job.hasFrameCapacity() == false)
        {
            return;
        }

        double fov = this.gifFov;
        float yaw = this.gifStartYRot + this.gifRotationDirection *
                (GifCaptureMath.frameYaw(0f, this.gifFramesQueued, frameCount));
        double distance = this.gifFit && this.gifCrop == false ? renderer.getDefaultDistance(fov, (double) this.gifWidth / this.gifHeight) : this.gifStartDistance;
        BufferedImage image;

        try
        {
            // Same transparent capture as PNG; GifSequenceWriter bins the alpha to one
            // palette entry, because GIF cannot carry partial alpha.
            image = this.captureOutput(renderer, this.gifWidth, this.gifHeight, fov, yaw, this.gifStartXRot, distance,
                    this.gifTargetX, this.gifTargetY, this.gifTargetZ, this.gifCrop, true, this.gifRenderTileEntities,
                    this.gifCropCenterX, this.gifCropCenterY, this.gifCropWidth, this.gifCropHeight,
                    this.gifBrightness, this.gifGammaOverride);
        }
        catch (RuntimeException e)
        {
            org.apache.logging.log4j.LogManager.getLogger("SchematicPreview").error("GIF frame capture failed", e);
            job.fail(e);
            return;
        }

        if (job.offer(image))
        {
            this.gifFramesQueued++;

            if (this.gifFramesQueued >= frameCount)
            {
                this.gifFinishSent = job.finish();
            }
        }
    }

    public void setCaptureFraming(int mode, double aspect)
    {
        boolean aspectChanged = this.outputAspect != aspect;
        this.outputAspect = aspect;
        this.showFitCapture = mode == 0;
        this.setCropSelecting(mode == 2);

        if (aspectChanged && this.cameraInitialized && this.previewRenderer != null)
        {
            this.defaultDistance = this.previewRenderer.getDefaultDistance(Configs.Preview.PREVIEW_FOV.getDoubleValue(), aspect);
            this.maxDistance = this.defaultDistance * 8.0;

            if (this.usingPreset)
            {
                this.distance = this.defaultDistance;
            }
        }

        if (mode == 0 && this.cameraInitialized)
        {
            this.targetX = this.centerX;
            this.targetY = this.centerY;
            this.targetZ = this.centerZ;
            this.distance = this.defaultDistance;
            this.usingPreset = true;
        }
    }

    private void setCropSelecting(boolean selecting)
    {
        this.cropSelecting = selecting;
    }

    public int getCropWidth() { return this.cropWidth; }
    public int getCropHeight() { return this.cropHeight; }

    public void setCropDimensions(int width, int height)
    {
        if (this.getWidth() <= 0 || this.getHeight() <= 0)
        {
            return;
        }

        width = Math.max(4, Math.min(this.getWidth(), width));
        height = Math.max(4, Math.min(this.getHeight(), height));
        int centerX = this.hasCropSelection() ? this.cropX + this.cropWidth / 2 : this.getWidth() / 2;
        int centerY = this.hasCropSelection() ? this.cropY + this.cropHeight / 2 : this.getHeight() / 2;
        this.cropWidth = width;
        this.cropHeight = height;
        this.cropX = MathHelper.clamp(centerX - width / 2, 0, this.getWidth() - width);
        this.cropY = MathHelper.clamp(centerY - height / 2, 0, this.getHeight() - height);
        this.updateCropFraming();
    }

    public void resetCrop()
    {
        this.cropWidth = 0;
        this.cropHeight = 0;
        this.cropFraming = null;
    }

    @Nullable
    double[] copyCropFraming()
    {
        return this.hasCropSelection() && this.cropFraming != null ? this.cropFraming.clone() : null;
    }

    void restoreCropFraming(@Nullable double[] framing)
    {
        if (framing == null || this.getWidth() <= 0 || this.getHeight() <= 0)
        {
            this.resetCrop();
            return;
        }

        int[] bounds = CaptureCropMath.bounds(framing, this.getWidth(), this.getHeight());
        this.cropWidth = Math.min(this.getWidth(), bounds[2]);
        this.cropHeight = Math.min(this.getHeight(), bounds[3]);
        this.cropX = MathHelper.clamp(bounds[0], 0, this.getWidth() - this.cropWidth);
        this.cropY = MathHelper.clamp(bounds[1], 0, this.getHeight() - this.cropHeight);
        this.updateCropFraming();
    }

    private int getCropCorner(int x, int y)
    {
        int half = CROP_HANDLE_SIZE / 2;
        if (this.hasCropSelection() == false)
        {
            return -1;
        }

        int left = this.cropX;
        int right = this.cropX + this.cropWidth;
        int top = this.cropY;
        int bottom = this.cropY + this.cropHeight;
        int[][] handles = { { left, top }, { right, top }, { left, bottom }, { right, bottom },
                            { (left + right) / 2, top }, { right, (top + bottom) / 2 },
                            { (left + right) / 2, bottom }, { left, (top + bottom) / 2 } };

        for (int i = 0; i < handles.length; i++)
        {
            if (Math.abs(x - handles[i][0]) <= half && Math.abs(y - handles[i][1]) <= half)
            {
                return i;
            }
        }

        return -1;
    }

    private void updateCropFraming()
    {
        this.cropFraming = CaptureCropMath.normalize(this.cropX, this.cropY, this.cropWidth, this.cropHeight,
                                                      this.getWidth(), this.getHeight());
    }

    @Override
    public void setPositionAndSize(int x, int y, int width, int height)
    {
        int oldWidth = this.getWidth();
        int oldHeight = this.getHeight();

        if (oldWidth > 0 && oldHeight > 0 && width > 0 && height > 0 &&
            (width != oldWidth || height != oldHeight))
        {
            if (this.cropFraming != null)
            {
                int[] bounds = CaptureCropMath.bounds(this.cropFraming, width, height);
                this.cropWidth = Math.min(width, bounds[2]);
                this.cropHeight = Math.min(height, bounds[3]);
                this.cropX = MathHelper.clamp(bounds[0], 0, width - this.cropWidth);
                this.cropY = MathHelper.clamp(bounds[1], 0, height - this.cropHeight);
                this.cropFraming = CaptureCropMath.normalize(this.cropX, this.cropY, this.cropWidth,
                        this.cropHeight, width, height);
            }

            this.dragging = false;
        }

        super.setPositionAndSize(x, y, width, height);

        if (this.cameraInitialized && this.previewRenderer != null && width > 0 && height > 0 &&
            (width != this.lastFitWidth || height != this.lastFitHeight))
        {
            this.defaultDistance = this.previewRenderer.getDefaultDistance(Configs.Preview.PREVIEW_FOV.getDoubleValue(), this.outputAspect > 0 ? this.outputAspect : (double) width / height);

            if (this.usingPreset)
            {
                this.distance = this.defaultDistance;
                this.maxDistance = this.defaultDistance * 8.0;
            }

            this.lastFitWidth = width;
            this.lastFitHeight = height;
        }
    }

    public boolean hasCropSelection()
    {
        return this.cropWidth >= 4 && this.cropHeight >= 4;
    }

    private BufferedImage captureOutput(PreviewRenderer renderer, int width, int height, double fov, float yaw, float pitch,
                                        double distance, double targetX, double targetY, double targetZ,
                                        boolean crop, boolean transparent, boolean renderTileEntities)
    {
        double[] framing = this.cropFraming != null ? this.cropFraming : CaptureCropMath.normalize(
                this.cropX, this.cropY, this.cropWidth, this.cropHeight, this.getWidth(), this.getHeight());
        return this.captureOutput(renderer, width, height, fov, yaw, pitch, distance, targetX, targetY, targetZ,
                crop, transparent, renderTileEntities, framing[0], framing[1], framing[2], framing[3],
                this.brightness, this.gammaOverride);
    }

    private BufferedImage captureOutput(PreviewRenderer renderer, int width, int height, double fov, float yaw, float pitch,
                                        double distance, double targetX, double targetY, double targetZ,
                                        boolean crop, boolean transparent, boolean renderTileEntities,
                                        double cropCenterX, double cropCenterY, double cropWidth, double cropHeight,
                                        float brightness, boolean gammaOverride)
    {
        int renderWidth = width;
        int renderHeight = height;
        double cropAspect = cropHeight > 0.0 ? cropWidth / cropHeight : (double) width / height;

        if (crop && cropAspect > 0.0)
        {
            double outputAspect = (double) width / height;

            if (cropAspect > outputAspect)
            {
                renderHeight = Math.max(1, (int) Math.round(width / cropAspect));
            }
            else
            {
                renderWidth = Math.max(1, (int) Math.round(height * cropAspect));
            }
        }

        BufferedImage content = renderer.captureImage(renderWidth, renderHeight, fov, yaw, pitch, distance,
                targetX, targetY, targetZ, renderTileEntities, transparent,
                crop ? cropCenterX : 0.0, crop ? cropCenterY : 0.0, crop ? cropHeight : 1.0,
                brightness, gammaOverride);

        if (crop == false || (renderWidth == width && renderHeight == height))
        {
            return content;
        }

        BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D graphics = output.createGraphics();
        graphics.drawImage(content, (width - renderWidth) / 2, (height - renderHeight) / 2, null);
        graphics.dispose();
        return output;
    }

    private void renderCropOverlay(int x, int y)
    {
        int frameX = this.cropX;
        int frameY = this.cropY;
        int frameWidth = this.cropWidth;
        int frameHeight = this.cropHeight;

        if (this.cropSelecting == false)
        {
            if (this.outputAspect <= 0)
            {
                return;
            }

            frameWidth = Math.min(this.getWidth(), (int) Math.round(this.getHeight() * this.outputAspect));
            frameHeight = Math.min(this.getHeight(), (int) Math.round(this.getWidth() / this.outputAspect));
            frameX = (this.getWidth() - frameWidth) / 2;
            frameY = (this.getHeight() - frameHeight) / 2;
        }

        if (frameWidth < 1 || frameHeight < 1)
        {
            return;
        }

        int left = x + frameX;
        int top = y + frameY;
        int right = left + frameWidth;
        int bottom = top + frameHeight;
        int viewLeft = x;
        int viewTop = y;
        int viewRight = x + this.getWidth();
        int viewBottom = y + this.getHeight();
        float z = this.getZ() + 0.5f;

        if (this.cropSelecting)
        {
            ShapeRenderUtils.renderRectangle(left, top, z, frameWidth, frameHeight, 0x303080FF, RenderContext.DUMMY);

            if (this.outputAspect > 0.0)
            {
                double cropAspect = (double) frameWidth / frameHeight;
                int outputWidth = frameWidth;
                int outputHeight = frameHeight;
                if (cropAspect > this.outputAspect) outputHeight = (int) Math.ceil(frameWidth / this.outputAspect);
                else outputWidth = (int) Math.ceil(frameHeight * this.outputAspect);
                int outLeft = x + this.cropX + (this.cropWidth - outputWidth) / 2;
                int outTop = y + this.cropY + (this.cropHeight - outputHeight) / 2;
                int outRight = outLeft + outputWidth;
                int outBottom = outTop + outputHeight;
                int clipLeft = Math.max(viewLeft, outLeft);
                int clipRight = Math.min(viewRight, outRight);
                int clipTop = Math.max(viewTop, outTop);
                int clipBottom = Math.min(viewBottom, outBottom);

                if (clipRight > clipLeft)
                {
                    if (outTop >= viewTop && outTop < viewBottom)
                    {
                        ShapeRenderUtils.renderRectangle(clipLeft, outTop, z + 0.05f, clipRight - clipLeft, 1, 0xFFB0CFFF, RenderContext.DUMMY);
                    }
                    if (outBottom - 1 >= viewTop && outBottom - 1 < viewBottom)
                    {
                        ShapeRenderUtils.renderRectangle(clipLeft, outBottom - 1, z + 0.05f, clipRight - clipLeft, 1, 0xFFB0CFFF, RenderContext.DUMMY);
                    }
                }
                if (clipBottom > clipTop)
                {
                    if (outLeft >= viewLeft && outLeft < viewRight)
                    {
                        ShapeRenderUtils.renderRectangle(outLeft, clipTop, z + 0.05f, 1, clipBottom - clipTop, 0xFFB0CFFF, RenderContext.DUMMY);
                    }
                    if (outRight - 1 >= viewLeft && outRight - 1 < viewRight)
                    {
                        ShapeRenderUtils.renderRectangle(outRight - 1, clipTop, z + 0.05f, 1, clipBottom - clipTop, 0xFFB0CFFF, RenderContext.DUMMY);
                    }
                }
            }
        }

        ShapeRenderUtils.renderRectangle(left, top, z + 0.1f, frameWidth, 1, 0xFF70A8FF, RenderContext.DUMMY);
        ShapeRenderUtils.renderRectangle(left, bottom - 1, z + 0.1f, frameWidth, 1, 0xFF70A8FF, RenderContext.DUMMY);
        ShapeRenderUtils.renderRectangle(left, top, z + 0.1f, 1, frameHeight, 0xFF70A8FF, RenderContext.DUMMY);
        ShapeRenderUtils.renderRectangle(right - 1, top, z + 0.1f, 1, frameHeight, 0xFF70A8FF, RenderContext.DUMMY);

        if (this.cropSelecting && this.hasCropSelection())
        {
            int half = CROP_HANDLE_SIZE / 2;
            int maxHandleX = Math.max(viewLeft, viewRight - CROP_HANDLE_SIZE);
            int maxHandleY = Math.max(viewTop, viewBottom - CROP_HANDLE_SIZE);
            int[][] handles = {
                { left, top }, { right, top }, { left, bottom }, { right, bottom },
                { (left + right) / 2, top }, { right, (top + bottom) / 2 },
                { (left + right) / 2, bottom }, { left, (top + bottom) / 2 }
            };

            for (int[] handle : handles)
            {
                int hx = MathHelper.clamp(handle[0] - half, viewLeft, maxHandleX);
                int hy = MathHelper.clamp(handle[1] - half, viewTop, maxHandleY);
                ShapeRenderUtils.renderRectangle(hx, hy, z + 0.2f, CROP_HANDLE_SIZE, CROP_HANDLE_SIZE, 0xFFFFFFFF, RenderContext.DUMMY);
            }
        }
    }

    public void close()
    {
        this.cancelGifExport();
        this.pendingCapture = null;

        if (this.sidePanelWidget == false)
        {
            PreviewRenderer.releaseCapture();
        }

        if (this.fbo != null)
        {
            this.fbo.destroyBuffers();
            this.fbo = null;
        }

        this.fboRendered = false;
    }
}
