package dev.froyln.schematicpreview.gui;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.util.function.Consumer;

import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.widget.button.GenericButton;
import fi.dy.masa.malilib.gui.widget.button.ButtonActionListener;
import fi.dy.masa.malilib.overlay.message.MessageDispatcher;
import fi.dy.masa.malilib.util.StringUtils;

import dev.froyln.schematicpreview.render.PreviewRenderUtils;

/**
 * Fullscreen view of a schematic preview. Asks {@code PreviewCache} for the same path's
 * {@code PreviewRenderer} the side panel used, so entering/leaving fullscreen never
 * re-tessellates.
 */
public class PreviewFullscreenScreen extends BaseScreen
{
    private static final int TOP_MARGIN = 54;
    private static final int BUTTON_SIZE = 14;

    private final Path path;
    private PreviewWidget widget;
    private GenericButton saveButton;
    private GenericButton copyButton;
    private GenericButton[] viewButtons;
    private GenericButton rotationButton;
    private GenericButton speedButton;
    private GenericButton directionButton;
    private GenericButton brightnessButton;
    private GenericButton gammaButton;
    private GenericButton resetLightingButton;
    private GenericButton captureWidthButton;
    private GenericButton captureHeightButton;
    private GenericButton captureFpsButton;
    private GenericButton captureDurationButton;
    private GenericButton captureFitButton;
    private GenericButton gifButton;
    private int captureWidth = 512;
    private int captureHeight = 512;
    private int captureFpsIndex = 1;
    private int captureDurationIndex = 1;
    private int captureMode;
    private boolean gifResultReported;
    private static final int[] CAPTURE_SIZES = { 256, 512, 768, 1024 };
    private static final int[] CAPTURE_FPS = { 5, 10, 15 };
    private static final int[] CAPTURE_DURATIONS = { 5, 10, 15 };

    public PreviewFullscreenScreen(Path path)
    {
        this.path = path;

        // Solid backdrop instead of malilib's translucent default.
        this.backgroundColor = 0xFF000000;
    }

    @Override
    protected void reAddActiveWidgets()
    {
        super.reAddActiveWidgets();

        if (this.widget == null)
        {
            this.widget = new PreviewWidget(this.getX(), this.getY() + TOP_MARGIN,
                                            this.getScreenWidth(), this.getScreenHeight() - TOP_MARGIN, this.path);
            this.widget.setManualViewListener(() -> {
                if (this.captureMode == 0)
                {
                    this.captureMode = 1;
                    this.widget.setCaptureFraming(this.captureMode, (double) this.captureWidth / this.captureHeight);
                }
            });
        }

        this.addWidget(this.widget);
        this.widget.setCaptureFraming(this.captureMode, (double) this.captureWidth / this.captureHeight);

        this.saveButton = this.addWidget(GenericButton.create(BUTTON_SIZE, BUTTON_SIZE, SchematicPreviewIcons.SAVE));
        this.saveButton.setRenderButtonBackgroundTexture(true);
        this.saveButton.translateAndAddHoverString("schematicpreview.button.save_screenshot");
        this.saveButton.setActionListener((mouseButton, w) -> {
            this.onSave();
            return true;
        });

        this.copyButton = this.addWidget(GenericButton.create(BUTTON_SIZE, BUTTON_SIZE, SchematicPreviewIcons.COPY));
        this.copyButton.setRenderButtonBackgroundTexture(true);
        this.copyButton.translateAndAddHoverString("schematicpreview.button.copy_screenshot");
        this.copyButton.setActionListener((mouseButton, w) -> {
            this.onCopy();
            return true;
        });

        this.viewButtons = new GenericButton[] {
            this.createViewButton("front", 0f, 0f),
            this.createViewButton("back", 180f, 0f),
            this.createViewButton("left", -90f, 0f),
            this.createViewButton("right", 90f, 0f),
            this.createViewButton("top", 0f, 90f),
            this.createViewButton("bottom", 0f, -90f),
            this.createViewButton("isometric", 45f, 30f),
            this.createViewButton("reset", 45f, 30f)
        };

        for (GenericButton button : this.viewButtons)
        {
            this.addWidget(button);
        }

        this.rotationButton = this.createActionButton(
                () -> StringUtils.translate(this.widget != null && this.widget.isAutoRotate()
                        ? "schematicpreview.button.rotation.on" : "schematicpreview.button.rotation.off"),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.toggleAutoRotate();
                    }
                    return true;
                });
        this.speedButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.rotation.speed",
                        this.widget != null ? this.widget.getRotationSpeed() : 30),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.cycleRotationSpeed();
                    }
                    return true;
                });
        this.directionButton = this.createActionButton(
                () -> StringUtils.translate(this.widget != null && this.widget.isRotationClockwise()
                        ? "schematicpreview.button.rotation.clockwise" : "schematicpreview.button.rotation.counterclockwise"),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.toggleRotationDirection();
                    }
                    return true;
                });
        this.addWidget(this.rotationButton);
        this.addWidget(this.speedButton);
        this.addWidget(this.directionButton);

        this.brightnessButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.brightness", this.widget != null ? this.widget.getBrightness() : 1f),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.cycleBrightness();
                    }
                    return true;
                });
        this.gammaButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.gamma", this.widget != null ? this.widget.getGamma() : 1f),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.cycleGamma();
                    }
                    return true;
                });
        this.resetLightingButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.lighting.reset"),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.resetImageAdjustments();
                    }
                    return true;
                });
        this.brightnessButton.translateAndAddHoverString("schematicpreview.hover.image_adjustments");
        this.gammaButton.translateAndAddHoverString("schematicpreview.hover.image_adjustments");
        this.addWidget(this.brightnessButton);
        this.addWidget(this.gammaButton);
        this.addWidget(this.resetLightingButton);

        this.captureWidthButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.gif.width", this.captureWidth),
                (mouseButton, button) -> {
                    this.captureWidth = nextCaptureSize(this.captureWidth);
                    this.updateCropAspect();
                    return true;
                });
        this.captureHeightButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.gif.height", this.captureHeight),
                (mouseButton, button) -> {
                    this.captureHeight = nextCaptureSize(this.captureHeight);
                    this.updateCropAspect();
                    return true;
                });
        this.captureFpsButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.gif.fps", CAPTURE_FPS[this.captureFpsIndex]),
                (mouseButton, button) -> {
                    this.captureFpsIndex = (this.captureFpsIndex + 1) % CAPTURE_FPS.length;
                    return true;
                });
        this.captureDurationButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.gif.duration", CAPTURE_DURATIONS[this.captureDurationIndex]),
                (mouseButton, button) -> {
                    this.captureDurationIndex = (this.captureDurationIndex + 1) % CAPTURE_DURATIONS.length;
                    return true;
                });
        this.captureFitButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.gif." + (this.captureMode == 0 ? "fit" : this.captureMode == 1 ? "current" : "crop")),
                (mouseButton, button) -> {
                    this.captureMode = (this.captureMode + 1) % 3;
                    if (this.widget != null)
                    {
                        this.widget.setCaptureFraming(this.captureMode, (double) this.captureWidth / this.captureHeight);
                    }
                    return true;
                });
        this.gifButton = this.createActionButton(this::getGifButtonLabel, (mouseButton, button) -> {
            if (this.widget == null)
            {
                return true;
            }

            GifExportJob current = this.widget.getGifExport();

            if (current != null && current.isFinished() == false)
            {
                this.widget.cancelGifExport();
            }
            else if (current == null || current.isFinished())
            {
                if (this.widget.isReadyForExport() == false)
                {
                    MessageDispatcher.warning().translate("schematicpreview.message.preview_not_ready");
                    return true;
                }

                if (this.captureMode == 2 && this.widget.hasCropSelection() == false)
                {
                    MessageDispatcher.warning().translate("schematicpreview.message.gif_crop_missing");
                    return true;
                }

                try
                {
                    this.widget.startGifExport(this.captureWidth, this.captureHeight,
                            CAPTURE_FPS[this.captureFpsIndex], CAPTURE_DURATIONS[this.captureDurationIndex],
                            this.captureMode == 0, this.captureMode == 2);
                    this.gifResultReported = false;
                }
                catch (IllegalArgumentException e)
                {
                    MessageDispatcher.warning().translate("schematicpreview.message.gif_settings_invalid");
                }
                catch (IllegalStateException e)
                {
                    MessageDispatcher.error().translate("schematicpreview.message.gif_failed");
                }
            }

            return true;
        });
        this.addWidget(this.captureWidthButton);
        this.addWidget(this.captureHeightButton);
        this.addWidget(this.captureFpsButton);
        this.addWidget(this.captureDurationButton);
        this.addWidget(this.captureFitButton);
        this.addWidget(this.gifButton);

        this.positionButtons();
    }

    @Override
    protected void updateWidgetPositions()
    {
        super.updateWidgetPositions();

        this.positionButtons();
    }

    private void positionButtons()
    {
        if (this.viewButtons == null)
        {
            return;
        }

        boolean imageAdjustments = PreviewRenderUtils.isImageAdjustmentAvailable();
        this.brightnessButton.setEnabled(imageAdjustments);
        this.gammaButton.setEnabled(imageAdjustments);
        this.resetLightingButton.setEnabled(imageAdjustments);

        GenericButton[][] rows = {
            { this.saveButton, this.copyButton, this.viewButtons[0], this.viewButtons[1], this.viewButtons[2],
              this.viewButtons[3], this.viewButtons[4], this.viewButtons[5], this.viewButtons[6], this.viewButtons[7],
              this.rotationButton, this.speedButton, this.directionButton },
            { this.brightnessButton, this.gammaButton, this.resetLightingButton },
            { this.captureWidthButton, this.captureHeightButton, this.captureFpsButton,
              this.captureDurationButton, this.captureFitButton, this.gifButton }
        };
        int y = this.getY() + 2;

        for (GenericButton[] row : rows)
        {
            int x = this.getX() + 2;

            for (GenericButton button : row)
            {
                button.updateWidgetState();

                if (x > this.getX() + 2 && x + button.getWidth() > this.getX() + this.getScreenWidth() - 2)
                {
                    x = this.getX() + 2;
                    y += 16;
                }

                button.setPosition(x, y);
                x += button.getWidth() + 2;
            }

            y += 16;
        }

        if (this.widget != null)
        {
            int top = y + 2 - this.getY();
            this.widget.setPositionAndSize(this.getX(), this.getY() + top,
                                           this.getScreenWidth(), Math.max(1, this.getScreenHeight() - top));
        }
    }

    private GenericButton createViewButton(String name, float yRot, float xRot)
    {
        String key = "schematicpreview.button.view." + name;
        GenericButton button = GenericButton.create(BUTTON_SIZE, () -> StringUtils.translate(key),
                () -> {
                    if (this.widget != null)
                    {
                        if ("reset".equals(name))
                        {
                            this.widget.resetSelectedView();
                        }
                        else
                        {
                            this.widget.resetView(yRot, xRot);
                        }
                    }
                });
        return button;
    }

    private GenericButton createActionButton(java.util.function.Supplier<String> label, ButtonActionListener action)
    {
        return GenericButton.create(BUTTON_SIZE, label, action);
    }

    private static int nextCaptureSize(int current)
    {
        for (int i = 0; i < CAPTURE_SIZES.length; i++)
        {
            if (CAPTURE_SIZES[i] == current)
            {
                return CAPTURE_SIZES[(i + 1) % CAPTURE_SIZES.length];
            }
        }

        return CAPTURE_SIZES[0];
    }

    private void updateCropAspect()
    {
        if (this.widget != null)
        {
            this.widget.setCaptureFraming(this.captureMode, (double) this.captureWidth / this.captureHeight);
        }
    }

    private String getGifButtonLabel()
    {
        GifExportJob job = this.widget != null ? this.widget.getGifExport() : null;

        if (job != null && job.isFinished() == false)
        {
            return StringUtils.translate("schematicpreview.button.gif.progress", job.getFramesWritten(), job.getFrameCount());
        }

        if (job != null && job.getError() != null)
        {
            return StringUtils.translate("schematicpreview.button.gif.failed");
        }

        if (job != null && job.isCancelled() == false && job.getFramesWritten() == job.getFrameCount())
        {
            return StringUtils.translate("schematicpreview.button.gif.saved");
        }

        return StringUtils.translate("schematicpreview.button.gif.export");
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks)
    {
        this.positionButtons();
        super.drawScreen(mouseX, mouseY, partialTicks);
        GifExportJob job = this.widget != null ? this.widget.getGifExport() : null;

        if (this.gifResultReported == false && job != null && job.isFinished())
        {
            this.gifResultReported = true;

            if (job.getError() != null)
            {
                MessageDispatcher.error().translate("schematicpreview.message.gif_failed");
            }
            else if (job.isCancelled() == false && job.getFramesWritten() == job.getFrameCount())
            {
                MessageDispatcher.success().translate("schematicpreview.message.gif_saved", job.getOutput().getName());
            }
        }
    }

    private void requestSizedImage(Consumer<BufferedImage> onImage)
    {
        if (this.widget == null)
        {
            MessageDispatcher.warning().translate("schematicpreview.message.preview_not_ready");
            return;
        }

        if (this.captureMode == 2 && this.widget.hasCropSelection() == false)
        {
            MessageDispatcher.warning().translate("schematicpreview.message.gif_crop_missing");
            return;
        }

        this.widget.requestCapture(this.captureWidth, this.captureHeight, this.captureMode == 0, this.captureMode == 2, image -> {
            if (image == null)
            {
                MessageDispatcher.warning().translate("schematicpreview.message.preview_not_ready");
            }
            else
            {
                onImage.accept(image);
            }
        });
    }

    private void onSave()
    {
        this.requestSizedImage(image -> {
            File file = ScreenshotUtil.save(image, this.path);

            if (file != null)
            {
                MessageDispatcher.success().translate("schematicpreview.message.screenshot_saved", file.getName());
            }
            else
            {
                MessageDispatcher.error().translate("schematicpreview.message.screenshot_failed");
            }
        });
    }

    private void onCopy()
    {
        this.requestSizedImage(image -> ScreenshotUtil.copyToClipboard(image, copied -> {
            if (copied)
            {
                MessageDispatcher.success().translate("schematicpreview.message.image_copied");
            }
            else
            {
                MessageDispatcher.error().translate("schematicpreview.message.screenshot_failed");
            }
        }));
    }

    @Override
    public void onGuiClosed()
    {
        if (this.widget != null)
        {
            this.widget.close();
        }

        super.onGuiClosed();
    }
}
