package dev.froyln.schematicpreview.gui;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Path;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.HashMap;
import java.util.Map;
import javax.annotation.Nullable;

import net.minecraft.util.math.MathHelper;

import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.util.ScreenContext;
import fi.dy.masa.malilib.gui.widget.InteractableWidget;
import fi.dy.masa.malilib.gui.widget.LabelWidget;
import fi.dy.masa.malilib.gui.widget.DoubleTextFieldWidget;
import fi.dy.masa.malilib.gui.widget.IntegerTextFieldWidget;
import fi.dy.masa.malilib.gui.widget.SliderWidget;
import fi.dy.masa.malilib.gui.widget.BaseTextFieldWidget;
import fi.dy.masa.malilib.gui.widget.button.GenericButton;
import fi.dy.masa.malilib.gui.widget.button.ButtonActionListener;
import fi.dy.masa.malilib.gui.callback.SliderCallback;
import fi.dy.masa.malilib.render.text.StyledTextLine;
import fi.dy.masa.malilib.input.Keys;
import fi.dy.masa.malilib.overlay.message.MessageDispatcher;
import fi.dy.masa.malilib.render.ShapeRenderUtils;
import fi.dy.masa.malilib.util.StringUtils;
import fi.dy.masa.litematica.schematic.ISchematic;


/**
 * Fullscreen view of a schematic preview. Asks {@code PreviewCache} for the same path's
 * {@code PreviewRenderer} the side panel used, so entering/leaving fullscreen never
 * re-tessellates.
 *
 * Layout: a persistent top action strip (save/copy, panel toggle, close) and a collapsible
 * right-hand panel grouping Camera / Appearance / Export controls. The single GIF export/
 * status button sits in the Export group while the panel is expanded and in the strip while
 * it is collapsed; the preview takes whatever is left.
 */
public class PreviewFullscreenScreen extends BaseScreen
{
    private static final int BUTTON_SIZE = 22;
    private static final int ROW_H = 30;
    private static final int PANEL_WIDTH = 280;
    private static final int PANEL_BACKGROUND = 0xFF161616;
    private static final int PANEL_BORDER = 0xFF6A6A6A;
    private static final int HEADER_COLOR = 0xFF70A8FF;

    private final Path path;
    private PreviewWidget widget;
    private GenericButton saveButton;
    private GenericButton copyButton;
    private GenericButton gifButton;
    private GenericButton toggleButton;
    private InteractableWidget keyboardFocus;
    private final Map<BaseTextFieldWidget, String> fieldStartValues = new HashMap<>();
    @Nullable private double[] fieldStartCrop;
    private final Map<InteractableWidget, Integer> panelWidgetY = new java.util.IdentityHashMap<>();
    private GenericButton titleButton;
    private LabelWidget interactionHint;
    private GenericButton[] viewButtons;
    private GenericButton[] framingButtons;
    private GenericButton rotationButton;
    private GenericButton directionButton;
    private GenericButton gammaButton;
    private GenericButton resetLightingButton;
    private GenericButton resetCropButton;
    private GenericButton thumbnailButton;
    private GenericButton cameraHeader;
    private GenericButton lightingHeader;
    private GenericButton exportHeader;
    private LabelWidget speedLabel;
    private LabelWidget brightnessLabel;
    private LabelWidget outputLabel;
    private LabelWidget cropLabel;
    private LabelWidget fpsLabel;
    private LabelWidget durationLabel;
    private LabelWidget speedUnit;
    private LabelWidget brightnessUnit;
    private LabelWidget outputUnit;
    private LabelWidget cropUnit;
    private LabelWidget durationUnit;
    private LabelWidget outputTimes;
    private LabelWidget cropTimes;
    private LabelWidget statusLabel;
    private SliderWidget speedSlider;
    private SliderWidget brightnessSlider;
    private DoubleTextFieldWidget speedField;
    private DoubleTextFieldWidget brightnessField;
    private DoubleTextFieldWidget durationField;
    private IntegerTextFieldWidget widthField;
    private IntegerTextFieldWidget heightField;
    private IntegerTextFieldWidget fpsField;
    private IntegerTextFieldWidget cropWidthField;
    private IntegerTextFieldWidget cropHeightField;
    private boolean panelExpanded = true;
    private boolean cameraExpanded = true;
    private boolean lightingExpanded = true;
    private boolean exportExpanded = true;
    private int panelScroll;
    private int panelContentHeight;
    private int captureWidth = 512;
    private int captureHeight = 512;
    private int captureFps = 15;
    private double captureDuration = 5.0;
    private int captureMode;
    private int selectedPreset = 6;
    private int lastPresetIndex = 6;
    private boolean gifResultReported;
    @Nullable private Runnable pendingThumbnailConfirmation;
    private String statusMessage = "";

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
        this.keyboardFocus = null;
        this.fieldStartValues.clear();
        this.fieldStartCrop = null;

        if (this.widget == null)
        {
            this.widget = new PreviewWidget(this.getX(), this.getContentTop(),
                                            this.getScreenWidth(), this.getScreenHeight() - 20, this.path);
            this.widget.setManualViewListener(() -> {
                this.selectedPreset = -1;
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

        this.gifButton = this.addWidget(this.createGifButton());
        this.gifButton.setHoverStringProvider("ready", () -> this.isGifExportEnabled()
                ? Collections.emptyList()
                : Collections.singletonList(StringUtils.translate("schematicpreview.message.preview_not_ready")));
        this.gifButton.setHoverStringProvider("action", () -> Collections.singletonList(StringUtils.translate(
                this.widget != null && this.widget.getGifExport() != null && this.widget.getGifExport().isFinished() == false
                        ? "schematicpreview.hover.gif.cancel" : "schematicpreview.hover.gif.export")));

        this.toggleButton = this.addWidget(GenericButton.create(48, BUTTON_SIZE,
                "schematicpreview.button.panel.hide"));
        this.toggleButton.setDisplayStringSupplier(() -> StringUtils.translate(this.panelExpanded
                ? "schematicpreview.button.panel.hide" : "schematicpreview.button.panel.show"));
        this.toggleButton.setActionListener((mouseButton, button) -> {
                    this.panelExpanded = !this.panelExpanded;
                    return true;
                });
        this.toggleButton.setHoverStringProvider("panel", () -> java.util.Arrays.asList(
                StringUtils.translate(this.panelExpanded
                        ? "schematicpreview.hover.panel.hide" : "schematicpreview.hover.panel.show"),
                StringUtils.translate("schematicpreview.hover.keyboard_navigation")));

        this.titleButton = this.addWidget(GenericButton.create(BUTTON_SIZE,
                () -> this.getSchematicName(), (mouseButton, button) -> false));
        this.titleButton.setIsRightAligned(true);
        this.titleButton.setHoverStringProvider("schematic", () -> Collections.singletonList(this.path.getFileName().toString()));
        this.interactionHint = this.addWidget(new LabelWidget(0xFFB0B0B0, "schematicpreview.label.interaction_hint"));

        this.viewButtons = new GenericButton[] {
            this.createViewButton("front", 0f, 0f, 0),
            this.createViewButton("back", 180f, 0f, 1),
            this.createViewButton("left", -90f, 0f, 2),
            this.createViewButton("right", 90f, 0f, 3),
            this.createViewButton("top", 0f, 90f, 4),
            this.createViewButton("bottom", 0f, -90f, 5),
            this.createViewButton("isometric", 45f, 30f, 6),
            this.createViewButton("reset", 45f, 30f, 7)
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
        this.directionButton = this.createActionButton(
                () -> StringUtils.translate(this.widget != null && this.widget.isRotationClockwise()
                        ? "schematicpreview.button.rotation.clockwise_on" : "schematicpreview.button.rotation.clockwise_off"),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.toggleRotationDirection();
                    }
                    return true;
                });
        this.addWidget(this.rotationButton);
        this.addWidget(this.directionButton);

        this.gammaButton = this.createActionButton(
                () -> StringUtils.translate(this.widget != null && this.widget.isGammaOverride()
                        ? "schematicpreview.button.gamma.on" : "schematicpreview.button.gamma.off"),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.toggleGammaOverride();
                    }
                    return true;
                });
        this.resetLightingButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.lighting.reset"),
                (mouseButton, button) -> {
                    if (this.widget != null)
                    {
                        this.widget.resetLighting();
                    }
                    return true;
                });
        this.gammaButton.translateAndAddHoverString("schematicpreview.hover.gamma_override");
        this.addWidget(this.gammaButton);
        this.addWidget(this.resetLightingButton);

        this.speedLabel = this.addWidget(new LabelWidget(0xFFE0E0E0, "schematicpreview.label.rotation.speed"));
        this.brightnessLabel = this.addWidget(new LabelWidget(0xFFE0E0E0, "schematicpreview.label.lighting.brightness"));
        this.outputLabel = this.addWidget(new LabelWidget(0xFFE0E0E0, "schematicpreview.label.output_size"));
        this.cropLabel = this.addWidget(new LabelWidget(0xFFE0E0E0, "schematicpreview.label.crop_size"));
        this.fpsLabel = this.addWidget(new LabelWidget(0xFFE0E0E0, "schematicpreview.label.fps"));
        this.durationLabel = this.addWidget(new LabelWidget(0xFFE0E0E0, "schematicpreview.label.duration"));
        this.speedUnit = this.addWidget(new LabelWidget(0xFFE0E0E0, "°/s"));
        this.brightnessUnit = this.addWidget(new LabelWidget(0xFFE0E0E0, "/15"));
        this.outputUnit = this.addWidget(new LabelWidget(0xFFE0E0E0, "px"));
        this.cropUnit = this.addWidget(new LabelWidget(0xFFE0E0E0, "px"));
        this.durationUnit = this.addWidget(new LabelWidget(0xFFE0E0E0, "s"));
        this.outputTimes = this.addWidget(new LabelWidget(0xFFE0E0E0, "×"));
        this.cropTimes = this.addWidget(new LabelWidget(0xFFE0E0E0, "×"));
        this.statusLabel = this.addWidget(new LabelWidget(260, BUTTON_SIZE, HEADER_COLOR));
        this.speedSlider = this.addWidget(new ValueSlider(this.getPanelWidth() - 126, BUTTON_SIZE, 0, 180,
                () -> this.widget != null ? this.widget.getRotationSpeed() : 30.0,
                value -> { if (this.widget != null) this.widget.setRotationSpeed(value); }));
        this.brightnessSlider = this.addWidget(new ValueSlider(this.getPanelWidth() - 126, BUTTON_SIZE, 0, 15,
                () -> this.widget != null ? this.widget.getBrightness() : 15.0,
                value -> { if (this.widget != null) this.widget.setBrightness((float) value); }));
        this.speedField = this.addTextField(new DoubleTextFieldWidget(54, BUTTON_SIZE, 30.0, 0.0, 180.0), text -> {
            if (this.widget != null) this.widget.setRotationSpeed(Double.parseDouble(text));
        });
        this.brightnessField = this.addTextField(new DoubleTextFieldWidget(42, BUTTON_SIZE, 15.0, 0.0, 15.0), text -> {
            if (this.widget != null) this.widget.setBrightness((float) Double.parseDouble(text));
        });
        this.speedField.setUpdateListenerAlways(true);
        this.brightnessField.setUpdateListenerAlways(true);
        this.speedSlider.translateAndAddHoverString("schematicpreview.hover.rotation.speed");
        this.speedField.translateAndAddHoverString("schematicpreview.hover.rotation.speed");
        this.brightnessSlider.translateAndAddHoverString("schematicpreview.hover.lighting.brightness");
        this.brightnessField.translateAndAddHoverString("schematicpreview.hover.lighting.brightness");
        this.widthField = this.addTextField(new IntegerTextFieldWidget(48, BUTTON_SIZE, this.captureWidth, 16, 2048), this::setCaptureWidth);
        this.heightField = this.addTextField(new IntegerTextFieldWidget(48, BUTTON_SIZE, this.captureHeight, 16, 2048), this::setCaptureHeight);
        this.fpsField = this.addTextField(new IntegerTextFieldWidget(48, BUTTON_SIZE, this.captureFps, 1, 30), text -> this.captureFps = Integer.parseInt(text));
        this.durationField = this.addTextField(new DoubleTextFieldWidget(48, BUTTON_SIZE, this.captureDuration, 0.1, 60.0), text -> this.captureDuration = Double.parseDouble(text));
        this.cropWidthField = this.addTextField(new IntegerTextFieldWidget(48, BUTTON_SIZE, 320, 4, 4096), this::setCropWidth);
        this.cropHeightField = this.addTextField(new IntegerTextFieldWidget(48, BUTTON_SIZE, 240, 4, 4096), this::setCropHeight);

        this.framingButtons = new GenericButton[] {
            this.createFramingButton(0, "fit"), this.createFramingButton(1, "current"), this.createFramingButton(2, "crop")
        };
        for (GenericButton button : this.framingButtons) this.addWidget(button);
        this.resetCropButton = this.createActionButton(() -> StringUtils.translate("schematicpreview.button.crop.reset"),
                (mouseButton, button) -> { if (this.widget != null) this.widget.resetCrop(); return true; });
        this.addWidget(this.resetCropButton);
        this.thumbnailButton = this.createActionButton(
                () -> StringUtils.translate("schematicpreview.button.save_thumbnail"),
                (mouseButton, button) -> {
                    this.onSaveThumbnail();
                    return true;
                });
        this.thumbnailButton.translateAndAddHoverString("schematicpreview.hover.save_thumbnail");
        this.addWidget(this.thumbnailButton);
        this.cameraHeader = this.createSectionHeader("camera", () -> this.cameraExpanded = !this.cameraExpanded);
        this.lightingHeader = this.createSectionHeader("lighting", () -> this.lightingExpanded = !this.lightingExpanded);
        this.exportHeader = this.createSectionHeader("export", () -> this.exportExpanded = !this.exportExpanded);
        this.addWidget(this.cameraHeader);
        this.addWidget(this.lightingHeader);
        this.addWidget(this.exportHeader);

        this.positionButtons();
    }

    private GenericButton createGifButton()
    {
        GenericButton button = GenericButton.create(56, BUTTON_SIZE, "schematicpreview.button.gif.export");
        button.setDisplayStringSupplier(this::getGifButtonLabel);
        button.setActionListener((mouseButton, b) -> {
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
                            this.captureFps, this.captureDuration,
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
        return button;
    }

    @Override
    protected void updateWidgetPositions()
    {
        super.updateWidgetPositions();

        this.positionButtons();
    }

    @Override
    protected void renderScreenBackground(ScreenContext ctx)
    {
        super.renderScreenBackground(ctx);

        if (this.panelExpanded && this.viewButtons != null)
        {
            int panelWidth = this.getPanelWidth();
            int top = this.getY();
            int height = this.getScreenHeight();
            int panelX = this.getRight() - panelWidth;

            ShapeRenderUtils.renderRectangle(panelX, top, this.z, panelWidth, height, PANEL_BACKGROUND);
            ShapeRenderUtils.renderRectangle(panelX, top, this.z + 0.1f, 1, height, PANEL_BORDER);
        }
    }

    /**
     * Lays out the always-visible action strip (right to left, starting before the close
     * button) and the collapsible panel, then gives the preview whatever is left. Called
     * every frame because several labels change with widget/export state.
     */
    private void positionButtons()
    {
        if (this.viewButtons == null)
        {
            return;
        }

        this.gifButton.setEnabled(this.isGifExportEnabled());
        GifExportJob runningJob = this.widget != null ? this.widget.getGifExport() : null;
        boolean settingsLocked = runningJob != null && runningJob.isFinished() == false;
        for (InteractableWidget widget : new InteractableWidget[] { this.rotationButton, this.directionButton,
                this.speedSlider, this.speedField, this.brightnessSlider, this.brightnessField, this.gammaButton,
                this.resetLightingButton, this.widthField, this.heightField, this.fpsField, this.durationField,
                this.cropWidthField, this.cropHeightField, this.resetCropButton, this.thumbnailButton, this.saveButton,
                this.copyButton }) widget.setEnabled(settingsLocked == false);
        for (GenericButton button : this.viewButtons) button.setEnabled(settingsLocked == false);
        for (GenericButton button : this.framingButtons) button.setEnabled(settingsLocked == false);
        this.thumbnailButton.setEnabled(settingsLocked == false && SchematicThumbnailSaver.isSupported(
                this.path, this.widget != null ? this.widget.getSchematic() : null));

        this.syncNumberFields();
        int panelX = this.getRight() - this.getPanelWidth();
        int headerY = this.getY() + 2;
        this.gifButton.updateWidgetState();
        this.toggleButton.updateWidgetState();
        int gifButtonWidth = this.panelExpanded ? this.getPanelWidth() - 24 : 56;
        this.toggleButton.setPositionAndSize(this.panelExpanded ? panelX + this.getPanelWidth() - 60
                : this.getRight() - 68, headerY, 48, BUTTON_SIZE);
        this.gifButton.setPositionAndSize(this.panelExpanded ? panelX + 12
                : this.getX() + (this.getScreenWidth() - gifButtonWidth) / 2,
                this.getY() + this.getScreenHeight() - BUTTON_SIZE - 6,
                gifButtonWidth, BUTTON_SIZE);
        this.interactionHint.setPositionAndSize(this.getX() + (this.panelExpanded ? 4 : BUTTON_SIZE * 2 + 10),
                headerY + 5, Math.max(0, panelX - this.getX() - 16), BUTTON_SIZE - 4);

        if (this.panelExpanded)
        {
            this.parkPanelContentWidgets();
            this.titleButton.setPositionAndSize(panelX + 12, headerY, this.getPanelWidth() - 52, BUTTON_SIZE);
            int contentTop = this.getContentTop();
            int footerTop = this.getY() + this.getScreenHeight() - BUTTON_SIZE - 10;
            int innerX = panelX + 12;
            int innerWidth = this.getPanelWidth() - 24;
            int y = contentTop - this.panelScroll;
            y = this.layoutSectionHeader(this.cameraHeader, "camera", this.cameraExpanded, innerX, y, innerWidth);

            if (this.cameraExpanded)
            {
                int gap = 4;
                int columns = innerWidth < 200 ? 2 : 4;
                int cellWidth = (innerWidth - gap * (columns - 1)) / columns;
                for (int i = 0; i < this.viewButtons.length; i++)
                {
                    this.placePanelWidget(this.viewButtons[i], innerX + (i % columns) * (cellWidth + gap),
                            y + (i / columns) * ROW_H, cellWidth, BUTTON_SIZE);
                }
                y += ROW_H * ((this.viewButtons.length + columns - 1) / columns);
                this.placeRow(this.rotationButton, this.directionButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
                if (innerWidth < 200)
                {
                    this.placePanelWidget(this.speedLabel, innerX, y, innerWidth, BUTTON_SIZE);
                    y += ROW_H;
                    int fieldWidth = Math.min(38, Math.max(30, innerWidth / 4));
                    int unitWidth = 20;
                    int sliderWidth = Math.max(18, innerWidth - fieldWidth - unitWidth - 8);
                    this.placePanelWidget(this.speedSlider, innerX, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.speedField, innerX + sliderWidth + 4, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.speedUnit, innerX + sliderWidth + fieldWidth + 6, y, unitWidth, BUTTON_SIZE);
                    y += ROW_H;
                }
                else
                {
                    int labelWidth = Math.min(52, Math.max(36, innerWidth / 5));
                    int fieldWidth = Math.min(52, Math.max(36, innerWidth / 5));
                    int unitWidth = 20;
                    int sliderWidth = innerWidth - labelWidth - fieldWidth - unitWidth - 26;
                    this.placePanelWidget(this.speedLabel, innerX, y, labelWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.speedSlider, innerX + labelWidth + 4, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.speedField, innerX + labelWidth + sliderWidth + 8, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.speedUnit, innerX + labelWidth + sliderWidth + fieldWidth + 10, y, unitWidth, BUTTON_SIZE);
                    y += ROW_H;
                }
            }

            y = this.layoutSectionHeader(this.lightingHeader, "lighting", this.lightingExpanded, innerX, y, innerWidth);
            if (this.lightingExpanded)
            {
                if (innerWidth < 200)
                {
                    this.placePanelWidget(this.brightnessLabel, innerX, y, innerWidth, BUTTON_SIZE);
                    y += ROW_H;
                    int fieldWidth = Math.min(38, Math.max(30, innerWidth / 4));
                    int unitWidth = 24;
                    int sliderWidth = Math.max(18, innerWidth - fieldWidth - unitWidth - 8);
                    this.placePanelWidget(this.brightnessSlider, innerX, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.brightnessField, innerX + sliderWidth + 4, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.brightnessUnit, innerX + sliderWidth + fieldWidth + 6, y, unitWidth, BUTTON_SIZE);
                    y += ROW_H;
                }
                else
                {
                    int labelWidth = Math.min(72, Math.max(42, innerWidth / 3));
                    int fieldWidth = Math.min(42, Math.max(34, innerWidth / 6));
                    int unitWidth = 24;
                    int sliderWidth = innerWidth - labelWidth - fieldWidth - unitWidth - 26;
                    this.placePanelWidget(this.brightnessLabel, innerX, y, labelWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.brightnessSlider, innerX + labelWidth + 4, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.brightnessField, innerX + labelWidth + sliderWidth + 8, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.brightnessUnit, innerX + labelWidth + sliderWidth + fieldWidth + 10, y, unitWidth, BUTTON_SIZE);
                    y += ROW_H;
                }
                this.placePanelWidget(this.gammaButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
                this.placePanelWidget(this.resetLightingButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
            }

            y = this.layoutSectionHeader(this.exportHeader, "export", this.exportExpanded, innerX, y, innerWidth);
            if (this.exportExpanded)
            {
                int dimLabelWidth = innerWidth < 200 ? innerWidth : Math.min(52, Math.max(38, innerWidth / 4));
                int dimFieldWidth = innerWidth < 200 ? Math.max(28, (innerWidth - 38) / 2) : Math.max(24, (innerWidth - dimLabelWidth - 36) / 2);
                this.placePanelWidget(this.outputLabel, innerX, y, dimLabelWidth, BUTTON_SIZE);
                if (innerWidth < 200) y += ROW_H;
                this.placeRow(this.widthField, this.outputTimes, this.heightField, this.outputUnit,
                        innerX + (innerWidth < 200 ? 0 : dimLabelWidth + 2), y,
                        innerWidth - (innerWidth < 200 ? 0 : dimLabelWidth + 2), new int[] { dimFieldWidth, 10, dimFieldWidth, 16 });
                y += ROW_H;
                int segmentWidth = (innerWidth - 8) / 3;
                for (int i = 0; i < this.framingButtons.length; i++)
                {
                    this.placePanelWidget(this.framingButtons[i], innerWidth < 200 ? innerX : innerX + i * (segmentWidth + 4),
                            y, innerWidth < 200 ? innerWidth : segmentWidth, BUTTON_SIZE);
                    if (innerWidth < 200) y += ROW_H;
                }
                if (innerWidth >= 200) y += ROW_H;
                this.placePanelWidget(this.cropLabel, innerX, y, dimLabelWidth, BUTTON_SIZE);
                if (innerWidth < 200) y += ROW_H;
                this.placeRow(this.cropWidthField, this.cropTimes, this.cropHeightField, this.cropUnit,
                        innerX + (innerWidth < 200 ? 0 : dimLabelWidth + 2), y,
                        innerWidth - (innerWidth < 200 ? 0 : dimLabelWidth + 2), new int[] { dimFieldWidth, 10, dimFieldWidth, 16 });
                y += ROW_H;
                this.placePanelWidget(this.resetCropButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
                if (innerWidth < 230)
                {
                    this.placePanelWidget(this.fpsLabel, innerX, y, 38, BUTTON_SIZE);
                    this.placePanelWidget(this.fpsField, innerX + 40, y, innerWidth - 40, BUTTON_SIZE);
                    y += ROW_H;
                    this.placePanelWidget(this.durationLabel, innerX, y, 60, BUTTON_SIZE);
                    this.placePanelWidget(this.durationField, innerX + 62, y, innerWidth - 84, BUTTON_SIZE);
                    this.placePanelWidget(this.durationUnit, innerX + innerWidth - 20, y, 20, BUTTON_SIZE);
                }
                else
                {
                    this.placePanelWidget(this.fpsLabel, innerX, y, 34, BUTTON_SIZE);
                    this.placePanelWidget(this.fpsField, innerX + 36, y, 46, BUTTON_SIZE);
                    this.placePanelWidget(this.durationLabel, innerX + 88, y, 60, BUTTON_SIZE);
                    this.placePanelWidget(this.durationField, innerX + 150, y, 52, BUTTON_SIZE);
                    this.placePanelWidget(this.durationUnit, innerX + 204, y, 20, BUTTON_SIZE);
                }
                y += ROW_H;
                this.placeRow(this.saveButton, this.copyButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
                this.placePanelWidget(this.thumbnailButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
            }

            this.panelContentHeight = Math.max(0, y - (contentTop - this.panelScroll));
            this.panelScroll = MathHelper.clamp(this.panelScroll, 0, this.getMaxPanelScroll());
            this.statusLabel.updateWidgetState();
            this.statusLabel.setPositionAndSize(innerX, footerTop - BUTTON_SIZE - 4, innerWidth, BUTTON_SIZE);
        }
        else
        {
            this.parkPanelContentWidgets();
            this.titleButton.setPosition(this.getRight() + 8, this.getY() - 100);
            this.saveButton.setPosition(this.getX() + 4, headerY);
            this.copyButton.setPosition(this.getX() + 4 + BUTTON_SIZE + 2, headerY);
            if (this.closeButton != null) this.toggleButton.setPosition(this.closeButton.getX() - BUTTON_SIZE - 2, headerY);
        }

        if (this.widget != null)
        {
            int top = this.getContentTop();
            this.widget.setPositionAndSize(this.getX(), top,
                    Math.max(1, this.getScreenWidth() - (this.panelExpanded ? this.getPanelWidth() : 0)),
                    Math.max(1, this.getScreenHeight() - (top - this.getY())));
        }
    }

    private void placeRow(InteractableWidget first, InteractableWidget second, int x, int y, int width, int height)
    {
        int gap = 4;
        int half = (width - gap) / 2;
        this.placePanelWidget(first, x, y, half, height);
        this.placePanelWidget(second, x + half + gap, y, width - half - gap, height);
    }

    private void placeRow(InteractableWidget a, InteractableWidget separator, InteractableWidget b, InteractableWidget unit,
                         int x, int y, int width, int[] widths)
    {
        int left = x;
        InteractableWidget[] items = { a, separator, b, unit };
        for (int i = 0; i < items.length; i++)
        {
            int w = Math.min(widths[i], Math.max(1, x + width - left));
            this.placePanelWidget(items[i], left, y, w, BUTTON_SIZE);
            left += w + 2;
        }
    }

    private int layoutSectionHeader(GenericButton header, String name, boolean expanded, int x, int y, int width)
    {
        header.setDisplayString(StringUtils.translate("schematicpreview.panel." + name) + (expanded ? "  −" : "  +"));
        this.placePanelWidget(header, x, y, width, BUTTON_SIZE);
        return y + ROW_H;
    }

    private void placePanelWidget(InteractableWidget widget, int x, int y, int width, int height)
    {
        this.panelWidgetY.put(widget, y);
        widget.updateWidgetState();
        if (y < this.getContentTop() || y + height > this.getY() + this.getScreenHeight() - BUTTON_SIZE * 2 - 20)
        {
            widget.setPositionAndSize(this.getRight() + 8, this.getY() - 100, width, height);
        }
        else
        {
            widget.setPositionAndSize(x, y, width, height);
        }
    }

    private void parkPanelContentWidgets()
    {
        this.panelWidgetY.clear();
        for (InteractableWidget widget : this.getPanelWidgets()) widget.setPosition(this.getRight() + 8, this.getY() - 100);
    }

    @Override
    public boolean onMouseScrolled(int mouseX, int mouseY, double mouseWheelDelta)
    {
        if (this.panelExpanded && this.viewButtons != null &&
            mouseX >= this.getRight() - this.getPanelWidth() && mouseY >= this.getContentTop())
        {
            int step = mouseWheelDelta < 0 ? ROW_H : -ROW_H;
            this.panelScroll = MathHelper.clamp(this.panelScroll + step, 0, this.getMaxPanelScroll());
            return true;
        }

        return super.onMouseScrolled(mouseX, mouseY, mouseWheelDelta);
    }

    private int getMaxPanelScroll()
    {
        int overflow = Math.max(0, this.panelContentHeight - this.getPanelViewHeight());
        // Round up to a whole row so the snapped scroll stays on the row grid.
        return ((overflow + ROW_H - 1) / ROW_H) * ROW_H;
    }

    private int getPanelViewHeight()
    {
        return Math.max(0, this.getScreenHeight() - (this.getContentTop() - this.getY()) - BUTTON_SIZE * 2 - 20);
    }

    private int getContentTop()
    {
        return this.getY() + BUTTON_SIZE + 10;
    }

    private int getPanelWidth()
    {
        int available = Math.max(1, this.getScreenWidth() - 80);
        return Math.min(PANEL_WIDTH, Math.max(Math.min(180, available),
                Math.min(available, (int) (this.getScreenWidth() * 0.40))));
    }

    private List<InteractableWidget> getPanelWidgets()
    {
        List<InteractableWidget> widgets = new ArrayList<>();
        Collections.addAll(widgets, this.viewButtons);
        Collections.addAll(widgets, this.framingButtons);
        Collections.addAll(widgets, this.cameraHeader, this.lightingHeader, this.exportHeader,
                this.rotationButton, this.directionButton, this.speedLabel, this.speedSlider, this.speedField, this.speedUnit,
                this.brightnessLabel, this.brightnessSlider, this.brightnessField, this.brightnessUnit, this.gammaButton,
                this.resetLightingButton, this.outputLabel, this.widthField, this.outputTimes, this.heightField, this.outputUnit,
                this.cropLabel, this.cropWidthField, this.cropTimes, this.cropHeightField, this.cropUnit, this.resetCropButton,
                this.fpsLabel, this.fpsField, this.durationLabel, this.durationField, this.durationUnit,
                this.saveButton, this.copyButton, this.thumbnailButton, this.statusLabel);
        return widgets;
    }

    private List<InteractableWidget> getKeyboardWidgets()
    {
        List<InteractableWidget> widgets = new ArrayList<>();
        widgets.add(this.titleButton);
        widgets.add(this.toggleButton);
        if (this.panelExpanded)
        {
            widgets.add(this.cameraHeader);
            if (this.cameraExpanded)
            {
                Collections.addAll(widgets, this.viewButtons);
                widgets.add(this.rotationButton); widgets.add(this.directionButton);
                widgets.add(this.speedSlider); widgets.add(this.speedField);
            }
            widgets.add(this.lightingHeader);
            if (this.lightingExpanded)
            {
                widgets.add(this.brightnessSlider); widgets.add(this.brightnessField);
                widgets.add(this.gammaButton); widgets.add(this.resetLightingButton);
            }
            widgets.add(this.exportHeader);
            if (this.exportExpanded)
            {
                widgets.add(this.saveButton); widgets.add(this.copyButton);
                widgets.add(this.widthField); widgets.add(this.heightField);
                Collections.addAll(widgets, this.framingButtons);
                widgets.add(this.cropWidthField); widgets.add(this.cropHeightField); widgets.add(this.resetCropButton);
                widgets.add(this.fpsField); widgets.add(this.durationField);
                widgets.add(this.thumbnailButton);
            }
        }
        widgets.add(this.gifButton);
        if (this.closeButton != null) widgets.add(this.closeButton);
        widgets.removeIf(widget -> widget == null || widget.isEnabled() == false);
        return widgets;
    }

    private final class ValueSlider extends SliderWidget
    {
        private final ValueSliderCallback valueCallback;

        ValueSlider(int width, int height, double min, double max, java.util.function.DoubleSupplier getter,
                    java.util.function.DoubleConsumer setter)
        {
            this(new ValueSliderCallback(min, max, 0.1, getter, setter), width, height);
        }

        private ValueSlider(ValueSliderCallback callback, int width, int height)
        {
            super(width, height, callback);
            this.valueCallback = callback;
        }

        @Override
        public boolean onKeyTyped(int keyCode, int scanCode, int modifiers)
        {
            if (PreviewFullscreenScreen.this.keyboardFocus == this &&
                (keyCode == Keys.KEY_LEFT || keyCode == Keys.KEY_DOWN || keyCode == Keys.KEY_RIGHT || keyCode == Keys.KEY_UP))
            {
                double delta = (keyCode == Keys.KEY_LEFT || keyCode == Keys.KEY_DOWN) ? -0.01 : 0.01;
                this.valueCallback.setRelativeValue(this.valueCallback.getRelativeValue() + delta);
                return true;
            }
            return super.onKeyTyped(keyCode, scanCode, modifiers);
        }
    }

    private static final class ValueSliderCallback implements SliderCallback
    {
        private final double min;
        private final double max;
        private final double step;
        private final java.util.function.DoubleSupplier getter;
        private final java.util.function.DoubleConsumer setter;

        ValueSliderCallback(double min, double max, double step, java.util.function.DoubleSupplier getter,
                            java.util.function.DoubleConsumer setter)
        {
            this.min = min; this.max = max; this.step = step; this.getter = getter; this.setter = setter;
        }

        public int getMaxSteps() { return (int) Math.ceil((this.max - this.min) / this.step); }
        public double getRelativeValue() { return (this.getter.getAsDouble() - this.min) / (this.max - this.min); }
        public void setRelativeValue(double value)
        {
            double raw = this.min + Math.max(0, Math.min(1, value)) * (this.max - this.min);
            this.setter.accept(Math.max(this.min, Math.min(this.max, Math.round(raw / this.step) * this.step)));
        }
        public StyledTextLine getDisplayText() { return StyledTextLine.EMPTY; }
        public void updateDisplayText() {}
    }

    private GenericButton createViewButton(String name, float yRot, float xRot, int presetIndex)
    {
        String key = "schematicpreview.button.view." + name;
        GenericButton button = GenericButton.create(BUTTON_SIZE, () ->
                (this.selectedPreset == presetIndex ? "✓ " : "") + StringUtils.translate(key),
                () -> {
                    if (this.widget != null)
                    {
                        if ("reset".equals(name))
                        {
                            this.widget.resetSelectedView();
                            this.selectedPreset = this.lastPresetIndex;
                        }
                        else
                        {
                            this.widget.resetView(yRot, xRot);
                            this.selectedPreset = presetIndex;
                            this.lastPresetIndex = presetIndex;
                        }
                    }
                });
        return button;
    }

    private GenericButton createActionButton(java.util.function.Supplier<String> label, ButtonActionListener action)
    {
        return GenericButton.create(BUTTON_SIZE, label, action);
    }

    private GenericButton createFramingButton(int mode, String name)
    {
        return GenericButton.create(BUTTON_SIZE, () ->
                (this.captureMode == mode ? "✓ " : "") + StringUtils.translate("schematicpreview.button.gif." + name),
                () -> {
                    this.captureMode = mode;
                    this.updateCropAspect();
                });
    }

    private GenericButton createSectionHeader(String name, Runnable action)
    {
        return GenericButton.create(BUTTON_SIZE, () -> StringUtils.translate("schematicpreview.panel." + name),
                () -> action.run());
    }

    private String getSchematicName()
    {
        String name = this.path.getFileName().toString();
        int max = Math.max(10, (this.getPanelWidth() - 58) / 6);
        return name.length() > max ? name.substring(0, max - 1) + "…" : name;
    }

    private void updateCropAspect()
    {
        if (this.widget != null)
        {
            this.widget.setCaptureFraming(this.captureMode, (double) this.captureWidth / this.captureHeight);
            this.syncCropFields();
        }
    }

    private void setCaptureWidth(String value)
    {
        int width = Integer.parseInt(value);
        if (dev.froyln.schematicpreview.gui.GifCaptureMath.areDimensionsValid(width, this.captureHeight))
        {
            this.captureWidth = width;
            this.statusMessage = "";
            this.updateCropAspect();
        }
        else this.statusMessage = StringUtils.translate("schematicpreview.error.output_too_large");
    }

    private void setCaptureHeight(String value)
    {
        int height = Integer.parseInt(value);
        if (dev.froyln.schematicpreview.gui.GifCaptureMath.areDimensionsValid(this.captureWidth, height))
        {
            this.captureHeight = height;
            this.statusMessage = "";
            this.updateCropAspect();
        }
        else this.statusMessage = StringUtils.translate("schematicpreview.error.output_too_large");
    }

    private void setCropWidth(String value)
    {
        if (this.widget != null)
        {
            int width = Integer.parseInt(value);
            if (width > this.widget.getWidth())
            {
                this.statusMessage = StringUtils.translate("schematicpreview.error.crop_exceeds_preview");
                return;
            }
            int height = this.widget.getCropHeight() >= 4 ? this.widget.getCropHeight() : 240;
            this.widget.setCropDimensions(width, height);
            this.statusMessage = "";
            this.syncCropFields();
        }
    }

    private void setCropHeight(String value)
    {
        if (this.widget != null)
        {
            int height = Integer.parseInt(value);
            if (height > this.widget.getHeight())
            {
                this.statusMessage = StringUtils.translate("schematicpreview.error.crop_exceeds_preview");
                return;
            }
            int width = this.widget.getCropWidth() >= 4 ? this.widget.getCropWidth() : 320;
            this.widget.setCropDimensions(width, height);
            this.statusMessage = "";
            this.syncCropFields();
        }
    }

    private void syncNumberFields()
    {
        this.setFieldValue(this.speedField, String.valueOf(this.widget != null ? this.widget.getRotationSpeed() : 30.0));
        this.setFieldValue(this.brightnessField, String.valueOf(this.widget != null ? this.widget.getBrightness() : 15.0f));
        this.setFieldValue(this.widthField, String.valueOf(this.captureWidth));
        this.setFieldValue(this.heightField, String.valueOf(this.captureHeight));
        this.setFieldValue(this.fpsField, String.valueOf(this.captureFps));
        this.setFieldValue(this.durationField, String.valueOf(this.captureDuration));
        this.syncCropFields();
        String status = this.statusMessage;
        GifExportJob job = this.widget != null ? this.widget.getGifExport() : null;
        if (job != null && job.isFinished() == false)
        {
            status = StringUtils.translate("schematicpreview.status.gif_progress", this.widget.getGifFramesCaptured(),
                    job.getFrameCount(), job.getFramesWritten(), job.getFrameCount());
        }
        else if (status.isEmpty() && dev.froyln.schematicpreview.gui.GifCaptureMath.isValid(
                this.captureWidth, this.captureHeight, this.captureFps, this.captureDuration))
        {
            int frames = dev.froyln.schematicpreview.gui.GifCaptureMath.getFrameCount(this.captureFps, this.captureDuration);
            double effectiveDuration = GifCaptureMath.durationCentiseconds(this.captureFps, frames) / 100.0;
            status = StringUtils.translate("schematicpreview.status.gif_ready", frames, effectiveDuration);
        }
        this.statusLabel.setLabelStyledTextLines(StyledTextLine.of(status));
    }

    private void setFieldValue(BaseTextFieldWidget field, String value)
    {
        if (field != null && field.isFocused() == false && field.getText().equals(value) == false &&
            this.isValidNumberText(field))
        {
            field.setTextNoNotify(value);
        }
    }

    private boolean isValidNumberText(BaseTextFieldWidget field)
    {
        try { Double.parseDouble(field.getText()); return true; }
        catch (Exception ignored) { return false; }
    }

    private void syncCropFields()
    {
        if (this.cropWidthField != null && this.widget != null)
        {
            int width = this.widget.getCropWidth();
            int height = this.widget.getCropHeight();
            this.setFieldValue(this.cropWidthField, String.valueOf(width > 0 ? width : 320));
            this.setFieldValue(this.cropHeightField, String.valueOf(height > 0 ? height : 240));
        }
    }

    /** Export needs a fully tessellated preview; an in-flight capture always stays clickable so cancel remains reachable. */
    private boolean isGifExportEnabled()
    {
        if (this.widget == null)
        {
            return false;
        }

        GifExportJob job = this.widget.getGifExport();
        boolean running = job != null && job.isFinished() == false;
        return running || (this.widget.isReadyForExport() &&
                dev.froyln.schematicpreview.gui.GifCaptureMath.isValid(this.captureWidth, this.captureHeight, this.captureFps, this.captureDuration));
    }

    private String getGifButtonLabel()
    {
        GifExportJob job = this.widget != null ? this.widget.getGifExport() : null;

        if (this.panelExpanded == false)
        {
            return StringUtils.translate(job != null && job.isFinished() == false
                    ? "schematicpreview.button.gif.cancel_short" : "schematicpreview.button.gif.short");
        }

        if (job != null && job.isFinished() == false)
        {
            boolean encoding = this.widget.getGifFramesCaptured() >= job.getFrameCount();
            return StringUtils.translate(encoding ? "schematicpreview.button.gif.encoding" : "schematicpreview.button.gif.cancel_progress",
                    encoding ? job.getFramesWritten() : this.widget.getGifFramesCaptured(), job.getFrameCount());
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
        this.renderKeyboardFocus();

        if (this.pendingThumbnailConfirmation != null)
        {
            Runnable confirm = this.pendingThumbnailConfirmation;
            this.pendingThumbnailConfirmation = null;
            confirm.run();
        }

        GifExportJob job = this.widget != null ? this.widget.getGifExport() : null;

        if (this.gifResultReported == false && job != null && job.isFinished())
        {
            this.gifResultReported = true;

            if (job.getError() != null)
            {
                MessageDispatcher.error().translate("schematicpreview.message.gif_failed");
                this.statusMessage = StringUtils.translate("schematicpreview.message.gif_failed");
            }
            else if (job.isCancelled())
            {
                this.statusMessage = StringUtils.translate("schematicpreview.message.gif_cancelled");
            }
            else if (job.isCancelled() == false && job.getFramesWritten() == job.getFrameCount())
            {
                MessageDispatcher.success().translate("schematicpreview.message.gif_saved", job.getOutput().getName());
                this.statusMessage = StringUtils.translate("schematicpreview.message.gif_saved", job.getOutput().getName());
            }
            else if (job.isCancelled() == false)
            {
                this.statusMessage = StringUtils.translate("schematicpreview.message.gif_failed");
            }
        }
    }

    @Override
    public boolean onKeyTyped(int keyCode, int scanCode, int modifiers)
    {
        BaseTextFieldWidget focusedField = this.getFocusedField();

        if (keyCode == Keys.KEY_ESCAPE && focusedField != null)
        {
            String original = this.fieldStartValues.remove(focusedField);
            focusedField.setFocused(false);
            if (original == null) original = this.getCommittedFieldValue(focusedField);
            if (focusedField == this.cropWidthField || focusedField == this.cropHeightField)
            {
                if (this.widget != null) this.widget.restoreCropFraming(this.fieldStartCrop);
                this.fieldStartCrop = null;
            }
            else
            {
                this.restoreFieldValue(focusedField, original);
            }
            focusedField.setTextNoNotify(original);
            return true;
        }

        if (keyCode == Keys.KEY_TAB)
        {
            List<InteractableWidget> widgets = this.getKeyboardWidgets();

            if (widgets.isEmpty() == false)
            {
                int current = widgets.indexOf(this.keyboardFocus);
                int step = isShiftDown() ? -1 : 1;
                int next = current < 0 ? (step > 0 ? 0 : widgets.size() - 1) :
                        Math.floorMod(current + step, widgets.size());
                if (focusedField != null) focusedField.setFocused(false);
                this.keyboardFocus = widgets.get(next);
                if (this.keyboardFocus instanceof BaseTextFieldWidget)
                {
                    BaseTextFieldWidget nextField = (BaseTextFieldWidget) this.keyboardFocus;
                    nextField.setFocused(true);
                    this.rememberFieldStart(nextField);
                }
                this.revealKeyboardFocus();
            }

            return true;
        }

        if (focusedField != null)
        {
            boolean handled = super.onKeyTyped(keyCode, scanCode, modifiers);
            if (keyCode == Keys.KEY_ENTER && handled) this.rememberFieldStart(focusedField);
            return handled;
        }

        if ((keyCode == Keys.KEY_ENTER || keyCode == Keys.KEY_SPACE) && this.keyboardFocus != null &&
            this.getKeyboardWidgets().contains(this.keyboardFocus))
        {
            this.revealKeyboardFocus();

            if (this.keyboardFocus instanceof SliderWidget) return true;
            return this.keyboardFocus.tryMouseClick(this.keyboardFocus.getX() + this.keyboardFocus.getWidth() / 2,
                    this.keyboardFocus.getY() + this.keyboardFocus.getHeight() / 2, 0);
        }
        return super.onKeyTyped(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean onMouseClicked(int mouseX, int mouseY, int mouseButton)
    {
        boolean result = super.onMouseClicked(mouseX, mouseY, mouseButton);
        BaseTextFieldWidget field = this.getFocusedField();
        if (field != null)
        {
            if (field != this.keyboardFocus) this.rememberFieldStart(field);
            this.keyboardFocus = field;
        }
        else
        {
            if (this.keyboardFocus instanceof BaseTextFieldWidget)
            {
                this.fieldStartValues.remove((BaseTextFieldWidget) this.keyboardFocus);
                this.keyboardFocus = null;
            }
            for (InteractableWidget widget : this.getKeyboardWidgets())
            {
                if (widget.isMouseOver(mouseX, mouseY))
                {
                    this.keyboardFocus = widget;
                    break;
                }
            }
        }
        return result;
    }

    private void revealKeyboardFocus()
    {
        Integer widgetY = this.panelWidgetY.get(this.keyboardFocus);

        if (this.panelExpanded && widgetY != null)
        {
            int top = this.getContentTop();
            int bottom = top + this.getPanelViewHeight();

            if (widgetY < top)
            {
                this.panelScroll = Math.max(0, this.panelScroll -
                        ((top - widgetY + ROW_H - 1) / ROW_H) * ROW_H);
            }
            else if (widgetY + this.keyboardFocus.getHeight() > bottom)
            {
                this.panelScroll = Math.min(this.getMaxPanelScroll(), this.panelScroll +
                        ((widgetY + this.keyboardFocus.getHeight() - bottom + ROW_H - 1) / ROW_H) * ROW_H);
            }

            this.positionButtons();
        }
    }

    private void renderKeyboardFocus()
    {
        if (this.keyboardFocus != null && this.keyboardFocus.getX() <= this.getRight() &&
            this.keyboardFocus.getY() >= this.getY() && this.getKeyboardWidgets().contains(this.keyboardFocus))
        {
            ShapeRenderUtils.renderOutlinedRectangle(this.keyboardFocus.getX() - 1, this.keyboardFocus.getY() - 1,
                    this.z + 2, this.keyboardFocus.getWidth() + 2, this.keyboardFocus.getHeight() + 2,
                    0x00000000, HEADER_COLOR);
        }
    }

    @Nullable
    private BaseTextFieldWidget getFocusedField()
    {
        for (BaseTextFieldWidget field : this.getAllTextFields()) if (field.isFocused()) return field;
        return null;
    }

    private String getCommittedFieldValue(BaseTextFieldWidget field)
    {
        if (field == this.speedField) return String.valueOf(this.widget.getRotationSpeed());
        if (field == this.brightnessField) return String.valueOf(this.widget.getBrightness());
        if (field == this.widthField) return String.valueOf(this.captureWidth);
        if (field == this.heightField) return String.valueOf(this.captureHeight);
        if (field == this.fpsField) return String.valueOf(this.captureFps);
        if (field == this.durationField) return String.valueOf(this.captureDuration);
        if (field == this.cropWidthField) return String.valueOf(this.widget.getCropWidth() >= 4 ? this.widget.getCropWidth() : 320);
        if (field == this.cropHeightField) return String.valueOf(this.widget.getCropHeight() >= 4 ? this.widget.getCropHeight() : 240);
        return field.getText();
    }

    private void restoreFieldValue(BaseTextFieldWidget field, String text)
    {
        try
        {
            if (field == this.speedField && this.widget != null) this.widget.setRotationSpeed(Double.parseDouble(text));
            else if (field == this.brightnessField && this.widget != null) this.widget.setBrightness((float) Double.parseDouble(text));
            else if (field == this.widthField) this.setCaptureWidth(text);
            else if (field == this.heightField) this.setCaptureHeight(text);
            else if (field == this.fpsField) this.captureFps = Integer.parseInt(text);
            else if (field == this.durationField) this.captureDuration = Double.parseDouble(text);
        }
        catch (NumberFormatException ignored) {}
    }

    private void rememberFieldStart(BaseTextFieldWidget field)
    {
        this.fieldStartValues.put(field, field.getText());

        if (field == this.cropWidthField || field == this.cropHeightField)
        {
            this.fieldStartCrop = this.widget != null ? this.widget.copyCropFraming() : null;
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

    private void onSaveThumbnail()
    {
        ISchematic schematic = this.widget != null ? this.widget.getSchematic() : null;
        if (SchematicThumbnailSaver.isSupported(this.path, schematic) == false)
        {
            MessageDispatcher.warning().translate("schematicpreview.message.thumbnail_unsupported");
            return;
        }

        if (this.widget.isReadyForExport() == false)
        {
            MessageDispatcher.warning().translate("schematicpreview.message.preview_not_ready");
            return;
        }

        this.requestSizedImage(image -> {
            if (image == null)
            {
                MessageDispatcher.warning().translate("schematicpreview.message.preview_not_ready");
            }
            else
            {
                this.pendingThumbnailConfirmation = () -> SchematicThumbnailSaver.confirm(schematic, this.path, image);
            }
        });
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
