package dev.froyln.schematicpreview.gui;

import malilib.render.RenderContext;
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
import litematica.schematic.ISchematic;
import malilib.config.value.HorizontalAlignment;
import malilib.gui.BaseScreen;
import malilib.gui.callback.SliderCallbackWithText;
import malilib.gui.util.ScreenContext;
import malilib.gui.widget.BaseTextFieldWidget;
import malilib.gui.widget.DoubleTextFieldWidget;
import malilib.gui.widget.IntegerTextFieldWidget;
import malilib.gui.widget.InteractableWidget;
import malilib.gui.widget.LabelWidget;
import malilib.gui.widget.ScrollBarWidget;
import malilib.gui.widget.HorizontalSliderWidget;
import malilib.gui.widget.button.ButtonActionListener;
import malilib.gui.widget.button.GenericButton;
import malilib.input.Keys;
import malilib.overlay.message.MessageDispatcher;
import malilib.render.ShapeRenderUtils;
import malilib.render.text.StyledTextLine;
import malilib.render.text.StyledTextUtils;
import malilib.util.StringUtils;
import malilib.util.data.LeftRight;
import net.minecraft.util.math.MathHelper;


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
    private static final int PANEL_DIVIDER = 0xFF3A3A3A;
    private static final int HEADER_COLOR = 0xFF70A8FF;
    private static final int SCROLLBAR_WIDTH = 6;
    private static final int LABEL_HEIGHT = 10;
    private static final int TOGGLE_WIDTH = 48;
    private static final int COLLAPSED_GIF_WIDTH = 56;

    private final Path path;
    private PreviewWidget widget;
    private GenericButton saveButton;
    private GenericButton copyButton;
    private GenericButton gifButton;
    private GenericButton toggleButton;
    private ScrollBarWidget panelScrollBar;
    private InteractableWidget keyboardFocus;
    private boolean keyboardFocusVisible;
    private final Map<BaseTextFieldWidget, String> fieldStartValues = new HashMap<>();
    @Nullable private double[] fieldStartCrop;
    private final Map<InteractableWidget, Integer> panelWidgetY = new java.util.IdentityHashMap<>();
    private LabelWidget titleLabel;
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
    private HorizontalSliderWidget speedSlider;
    private HorizontalSliderWidget brightnessSlider;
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
    private InteractableWidget[] lockableWidgets;
    private List<InteractableWidget> cachedPanelWidgets;
    private int lastTitleWidth = -1;
    @Nullable private StyledTextLine cachedClampedTitle;
    @Nullable private String lastStatusText;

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
        this.keyboardFocusVisible = false;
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
        this.saveButton.setAutomaticWidth(false);
        this.saveButton.setRenderButtonBackgroundTexture(true);
        this.saveButton.translateAndAddHoverString("schematicpreview.button.save_screenshot");
        this.saveButton.setActionListener((mouseButton, w) -> {
            this.onSave();
            return true;
        });

        this.copyButton = this.addWidget(GenericButton.create(BUTTON_SIZE, BUTTON_SIZE, SchematicPreviewIcons.COPY));
        this.copyButton.setAutomaticWidth(false);
        this.copyButton.setRenderButtonBackgroundTexture(true);
        this.copyButton.translateAndAddHoverString("schematicpreview.button.copy_screenshot");
        this.copyButton.setActionListener((mouseButton, w) -> {
            this.onCopy();
            return true;
        });

        this.gifButton = this.addWidget(this.createGifButton());
        this.gifButton.setAutomaticWidth(false);
        this.gifButton.setHoverStringProvider("ready", () -> this.isGifExportEnabled()
                ? Collections.emptyList()
                : Collections.singletonList(StringUtils.translate("schematicpreview.message.preview_not_ready")));
        this.gifButton.setHoverStringProvider("action", () -> Collections.singletonList(StringUtils.translate(
                this.widget != null && this.widget.getGifExport() != null && this.widget.getGifExport().isFinished() == false
                        ? "schematicpreview.hover.gif.cancel" : "schematicpreview.hover.gif.export")));

        this.toggleButton = this.addWidget(GenericButton.create(TOGGLE_WIDTH, BUTTON_SIZE,
                "schematicpreview.button.panel.hide"));
        this.toggleButton.setAutomaticWidth(false);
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

        this.titleLabel = this.addWidget(new LabelWidget(100, LABEL_HEIGHT, 0xFFFFFFFF));
        this.titleLabel.setAutomaticWidth(false);
        this.titleLabel.setAutomaticHeight(false);
        this.titleLabel.setHoverStringProvider("schematic", () -> Collections.singletonList(this.path.getFileName().toString()));
        this.interactionHint = this.addWidget(new LabelWidget(0xFFB0B0B0, "schematicpreview.label.interaction_hint"));
        this.interactionHint.setAutomaticWidth(false);
        this.interactionHint.setAutomaticHeight(false);

        this.panelScrollBar = this.addWidget(new ScrollBarWidget(SCROLLBAR_WIDTH, 100));
        this.panelScrollBar.setArrowTextures(null, null);
        this.panelScrollBar.setBackgroundColor(0xFF262626);
        this.panelScrollBar.setScrollBarColor(0xFF808080);
        this.panelScrollBar.setValueChangeListener(() -> {
            this.panelScroll = this.panelScrollBar.getValue();
        });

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

        this.speedLabel = this.addLabelWidget("schematicpreview.label.rotation.speed");
        this.brightnessLabel = this.addLabelWidget("schematicpreview.label.lighting.brightness");
        this.outputLabel = this.addLabelWidget("schematicpreview.label.output_size");
        this.cropLabel = this.addLabelWidget("schematicpreview.label.crop_size");
        this.fpsLabel = this.addLabelWidget("schematicpreview.label.fps");
        this.durationLabel = this.addLabelWidget("schematicpreview.label.duration");
        this.speedUnit = this.addLabelWidget("°/s");
        this.brightnessUnit = this.addLabelWidget("/15");
        this.outputUnit = this.addLabelWidget("px");
        this.cropUnit = this.addLabelWidget("px");
        this.durationUnit = this.addLabelWidget("s");
        this.outputTimes = this.addLabelWidget("×");
        this.outputTimes.setHorizontalAlignment(HorizontalAlignment.CENTER);
        this.cropTimes = this.addLabelWidget("×");
        this.cropTimes.setHorizontalAlignment(HorizontalAlignment.CENTER);
        this.statusLabel = this.addWidget(new LabelWidget(260, LABEL_HEIGHT, HEADER_COLOR));
        this.statusLabel.setAutomaticWidth(false);
        this.statusLabel.setAutomaticHeight(false);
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
        this.cameraHeader = this.createSectionHeader("camera", () -> this.cameraExpanded, () -> this.cameraExpanded = !this.cameraExpanded);
        this.lightingHeader = this.createSectionHeader("lighting", () -> this.lightingExpanded, () -> this.lightingExpanded = !this.lightingExpanded);
        this.exportHeader = this.createSectionHeader("export", () -> this.exportExpanded, () -> this.exportExpanded = !this.exportExpanded);
        this.addWidget(this.cameraHeader);
        this.addWidget(this.lightingHeader);
        this.addWidget(this.exportHeader);

        this.lockableWidgets = new InteractableWidget[] {
                this.rotationButton, this.directionButton,
                this.speedSlider, this.speedField, this.brightnessSlider, this.brightnessField, this.gammaButton,
                this.resetLightingButton, this.widthField, this.heightField, this.fpsField, this.durationField,
                this.cropWidthField, this.cropHeightField, this.thumbnailButton, this.saveButton,
                this.copyButton
        };
        this.cachedPanelWidgets = this.buildPanelWidgets();
        this.lastTitleWidth = -1;
        this.cachedClampedTitle = null;
        this.lastStatusText = null;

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
            int headerDividerY = this.getContentTop() - 4;
            int footerDividerY = this.getPanelFooterTop();

            ShapeRenderUtils.renderRectangle(panelX, top, this.z, panelWidth, height, PANEL_BACKGROUND, RenderContext.DUMMY);
            ShapeRenderUtils.renderRectangle(panelX, top, this.z + 0.1f, 1, height, PANEL_BORDER, RenderContext.DUMMY);
            ShapeRenderUtils.renderRectangle(panelX + 1, headerDividerY, this.z + 0.1f, panelWidth - 1, 1, PANEL_DIVIDER, RenderContext.DUMMY);
            ShapeRenderUtils.renderRectangle(panelX + 1, footerDividerY, this.z + 0.1f, panelWidth - 1, 1, PANEL_DIVIDER, RenderContext.DUMMY);
        }
    }

    @Override
    protected void renderCustomContents(ScreenContext ctx)
    {
        super.renderCustomContents(ctx);
        this.renderKeyboardFocus();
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
        for (InteractableWidget widget : this.lockableWidgets) widget.setEnabled(settingsLocked == false);
        this.resetCropButton.setEnabled(settingsLocked == false && this.widget != null && this.widget.hasCropSelection());
        for (GenericButton button : this.viewButtons) button.setEnabled(settingsLocked == false);
        for (GenericButton button : this.framingButtons) button.setEnabled(settingsLocked == false);
        this.thumbnailButton.setEnabled(settingsLocked == false && SchematicThumbnailSaver.isSupported(
                this.path, this.widget != null ? this.widget.getSchematic() : null));

        this.updateSelectionHighlights();
        this.syncNumberFields();

        int panelWidth = this.getPanelWidth();
        int panelX = this.getRight() - panelWidth;
        int headerY = this.getY() + 4;
        int labelYOffset = (BUTTON_SIZE - 8) / 2;

        if (this.closeButton != null)
        {
            this.closeButton.setPosition(this.getRight() - this.closeButton.getWidth() - 6,
                    headerY + (BUTTON_SIZE - this.closeButton.getHeight()) / 2);
        }

        int toggleRight = this.closeButton != null ? this.closeButton.getX() - 6 : this.getRight() - 6;
        this.toggleButton.updateWidgetState();
        this.toggleButton.setPositionAndSize(toggleRight - TOGGLE_WIDTH, headerY, TOGGLE_WIDTH, BUTTON_SIZE);
        this.gifButton.updateWidgetState();

        if (this.panelExpanded)
        {
            this.parkPanelContentWidgets();
            int titleX = panelX + 12;
            int titleWidth = Math.max(16, this.toggleButton.getX() - titleX - 6);
            if (titleWidth != this.lastTitleWidth || this.cachedClampedTitle == null)
            {
                this.lastTitleWidth = titleWidth;
                this.cachedClampedTitle = StyledTextUtils.clampStyledTextToMaxWidth(
                        StyledTextLine.unParsed(this.path.getFileName().toString()), titleWidth, LeftRight.RIGHT, "...");
                this.titleLabel.setLines(this.cachedClampedTitle);
            }
            this.titleLabel.setPositionAndSize(titleX, headerY + labelYOffset, titleWidth, LABEL_HEIGHT);

            int hintWidth = Math.max(0, panelX - (this.getX() + 6) - 6);
            if (hintWidth >= 24)
            {
                this.interactionHint.setPositionAndSize(this.getX() + 6, headerY + labelYOffset, hintWidth, LABEL_HEIGHT);
            }
            else
            {
                this.parkWidget(this.interactionHint);
            }

            this.configureExpandedActionButton(this.saveButton, "schematicpreview.button.save_png");
            this.configureExpandedActionButton(this.copyButton, "schematicpreview.button.copy_image");

            int contentTop = this.getContentTop();
            int viewHeight = this.getPanelViewHeight();
            int baseInnerWidth = panelWidth - 24;
            int contentHeight = this.computePanelContentHeight(baseInnerWidth);
            boolean needsScrollBar = contentHeight > viewHeight;
            int innerWidth = needsScrollBar ? Math.max(1, panelWidth - 24 - SCROLLBAR_WIDTH - 4) : baseInnerWidth;

            if (needsScrollBar)
            {
                contentHeight = this.computePanelContentHeight(innerWidth);
            }

            this.panelContentHeight = contentHeight;
            int maxScroll = this.getMaxPanelScroll();
            this.panelScroll = MathHelper.clamp(this.panelScroll, 0, maxScroll);

            if (maxScroll > 0)
            {
                this.panelScrollBar.setPositionAndSize(panelX + panelWidth - SCROLLBAR_WIDTH - 3, contentTop, SCROLLBAR_WIDTH, viewHeight);
                this.panelScrollBar.setMaxValueNoNotify(maxScroll);
                this.panelScrollBar.setTotalHeight(Math.max(viewHeight, this.panelContentHeight));
                this.panelScrollBar.setValueNoNotify(this.panelScroll);
            }
            else
            {
                this.parkWidget(this.panelScrollBar);
            }

            int innerX = panelX + 12;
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
                    this.placePanelLabel(this.speedLabel, innerX, y, innerWidth);
                    y += ROW_H;
                    int fieldWidth = Math.min(42, Math.max(32, innerWidth / 4));
                    int unitWidth = 20;
                    int sliderWidth = Math.max(18, innerWidth - fieldWidth - unitWidth - 6);
                    this.placePanelWidget(this.speedSlider, innerX, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.speedField, innerX + sliderWidth + 4, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelLabel(this.speedUnit, innerX + sliderWidth + fieldWidth + 6, y, unitWidth);
                    y += ROW_H;
                }
                else
                {
                    int labelWidth = Math.min(50, Math.max(36, innerWidth / 5));
                    int fieldWidth = Math.min(48, Math.max(36, innerWidth / 5));
                    int unitWidth = 20;
                    int sliderWidth = Math.max(24, innerWidth - labelWidth - fieldWidth - unitWidth - 10);
                    this.placePanelLabel(this.speedLabel, innerX, y, labelWidth);
                    this.placePanelWidget(this.speedSlider, innerX + labelWidth + 4, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.speedField, innerX + labelWidth + sliderWidth + 8, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelLabel(this.speedUnit, innerX + labelWidth + sliderWidth + fieldWidth + 10, y, unitWidth);
                    y += ROW_H;
                }
            }

            y = this.layoutSectionHeader(this.lightingHeader, "lighting", this.lightingExpanded, innerX, y, innerWidth);
            if (this.lightingExpanded)
            {
                if (innerWidth < 200)
                {
                    this.placePanelLabel(this.brightnessLabel, innerX, y, innerWidth);
                    y += ROW_H;
                    int fieldWidth = Math.min(38, Math.max(30, innerWidth / 4));
                    int unitWidth = 20;
                    int sliderWidth = Math.max(18, innerWidth - fieldWidth - unitWidth - 6);
                    this.placePanelWidget(this.brightnessSlider, innerX, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.brightnessField, innerX + sliderWidth + 4, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelLabel(this.brightnessUnit, innerX + sliderWidth + fieldWidth + 6, y, unitWidth);
                    y += ROW_H;
                }
                else
                {
                    int labelWidth = Math.min(60, Math.max(46, innerWidth / 4));
                    int fieldWidth = Math.min(40, Math.max(34, innerWidth / 6));
                    int unitWidth = 20;
                    int sliderWidth = Math.max(24, innerWidth - labelWidth - fieldWidth - unitWidth - 10);
                    this.placePanelLabel(this.brightnessLabel, innerX, y, labelWidth);
                    this.placePanelWidget(this.brightnessSlider, innerX + labelWidth + 4, y, sliderWidth, BUTTON_SIZE);
                    this.placePanelWidget(this.brightnessField, innerX + labelWidth + sliderWidth + 8, y, fieldWidth, BUTTON_SIZE);
                    this.placePanelLabel(this.brightnessUnit, innerX + labelWidth + sliderWidth + fieldWidth + 10, y, unitWidth);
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
                int dimLabelWidth = innerWidth < 200 ? innerWidth : Math.min(48, Math.max(38, innerWidth / 5));
                int dimStart = innerWidth < 200 ? 0 : dimLabelWidth + 4;
                int dimRowWidth = innerWidth - dimStart;
                int dimFieldWidth = Math.max(28, (dimRowWidth - 32) / 2);
                this.placePanelLabel(this.outputLabel, innerX, y, dimLabelWidth);
                if (innerWidth < 200) y += ROW_H;
                this.placeDimensionRow(this.widthField, this.outputTimes, this.heightField, this.outputUnit,
                        innerX + dimStart, y, dimRowWidth, dimFieldWidth);
                y += ROW_H;
                int segmentWidth = (innerWidth - 8) / 3;
                for (int i = 0; i < this.framingButtons.length; i++)
                {
                    this.placePanelWidget(this.framingButtons[i], innerWidth < 200 ? innerX : innerX + i * (segmentWidth + 4),
                            y, innerWidth < 200 ? innerWidth : segmentWidth, BUTTON_SIZE);
                    if (innerWidth < 200) y += ROW_H;
                }
                if (innerWidth >= 200) y += ROW_H;

                if (this.captureMode == 2)
                {
                    this.placePanelLabel(this.cropLabel, innerX, y, dimLabelWidth);
                    if (innerWidth < 200) y += ROW_H;
                    this.placeDimensionRow(this.cropWidthField, this.cropTimes, this.cropHeightField, this.cropUnit,
                            innerX + dimStart, y, dimRowWidth, dimFieldWidth);
                    y += ROW_H;
                    this.placePanelWidget(this.resetCropButton, innerX, y, innerWidth, BUTTON_SIZE);
                    y += ROW_H;
                }

                if (innerWidth < 230)
                {
                    this.placePanelLabel(this.fpsLabel, innerX, y, 36);
                    this.placePanelWidget(this.fpsField, innerX + 40, y, innerWidth - 40, BUTTON_SIZE);
                    y += ROW_H;
                    this.placePanelLabel(this.durationLabel, innerX, y, 52);
                    this.placePanelWidget(this.durationField, innerX + 56, y, innerWidth - 70, BUTTON_SIZE);
                    this.placePanelLabel(this.durationUnit, innerX + innerWidth - 10, y, 10);
                }
                else
                {
                    int fpsLabelW = 26;
                    int durLabelW = 48;
                    int unitW = 10;
                    int fieldSpace = innerWidth - fpsLabelW - durLabelW - unitW - 18;
                    int fpsFieldW = Math.max(36, fieldSpace / 2);
                    int durFieldW = Math.max(36, fieldSpace - fpsFieldW);
                    int xCur = innerX;
                    this.placePanelLabel(this.fpsLabel, xCur, y, fpsLabelW);
                    xCur += fpsLabelW + 4;
                    this.placePanelWidget(this.fpsField, xCur, y, fpsFieldW, BUTTON_SIZE);
                    xCur += fpsFieldW + 8;
                    this.placePanelLabel(this.durationLabel, xCur, y, durLabelW);
                    xCur += durLabelW + 4;
                    this.placePanelWidget(this.durationField, xCur, y, durFieldW, BUTTON_SIZE);
                    xCur += durFieldW + 2;
                    this.placePanelLabel(this.durationUnit, xCur, y, unitW);
                }
                y += ROW_H;
                this.placeRow(this.saveButton, this.copyButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
                this.placePanelWidget(this.thumbnailButton, innerX, y, innerWidth, BUTTON_SIZE);
                y += ROW_H;
            }

            int footerWidth = panelWidth - 24;
            int gifY = this.getY() + this.getScreenHeight() - BUTTON_SIZE - 6;
            this.statusLabel.updateWidgetState();
            this.statusLabel.setPositionAndSize(innerX, gifY - LABEL_HEIGHT - 6, footerWidth, LABEL_HEIGHT);
            this.gifButton.setPositionAndSize(innerX, gifY, footerWidth, BUTTON_SIZE);
        }
        else
        {
            this.parkPanelContentWidgets();
            this.parkWidget(this.titleLabel);
            this.parkWidget(this.panelScrollBar);
            this.configureCollapsedIconButton(this.saveButton);
            this.configureCollapsedIconButton(this.copyButton);
            this.saveButton.setPositionAndSize(this.getX() + 4, headerY, BUTTON_SIZE, BUTTON_SIZE);
            this.copyButton.setPositionAndSize(this.getX() + 4 + BUTTON_SIZE + 2, headerY, BUTTON_SIZE, BUTTON_SIZE);
            this.gifButton.setPositionAndSize(this.toggleButton.getX() - COLLAPSED_GIF_WIDTH - 4, headerY, COLLAPSED_GIF_WIDTH, BUTTON_SIZE);

            int hintX = this.copyButton.getRight() + 8;
            int hintWidth = Math.max(0, this.gifButton.getX() - hintX - 6);
            if (hintWidth >= 24)
            {
                this.interactionHint.setPositionAndSize(hintX, headerY + labelYOffset, hintWidth, LABEL_HEIGHT);
            }
            else
            {
                this.parkWidget(this.interactionHint);
            }
        }

        if (this.widget != null)
        {
            int top = this.getContentTop();
            this.widget.setPositionAndSize(this.getX(), top,
                    Math.max(1, this.getScreenWidth() - (this.panelExpanded ? panelWidth : 0)),
                    Math.max(1, this.getScreenHeight() - (top - this.getY())));
        }
    }

    private LabelWidget addLabelWidget(String text)
    {
        LabelWidget label = this.addWidget(new LabelWidget(0xFFE0E0E0, text));
        label.setAutomaticWidth(false);
        label.setAutomaticHeight(false);
        return label;
    }

    private void configureExpandedActionButton(GenericButton button, String translationKey)
    {
        button.getPadding().setLeftRight(4);
        button.getTextOffset().setCenterHorizontally(false);
        button.getTextOffset().setXOffset(4);
        button.setDisplayString(StringUtils.translate(translationKey));
    }

    private void configureCollapsedIconButton(GenericButton button)
    {
        button.getPadding().setAll(0);
        button.getTextOffset().setCenterHorizontally(true);
        button.getTextOffset().setXOffset(0);
        button.setDisplayString(null);
    }

    private void updateSelectionHighlights()
    {
        for (int i = 0; i < this.viewButtons.length; i++)
        {
            boolean active = i < 7 && this.selectedPreset == i;
            this.viewButtons[i].getBorderRenderer().getNormalSettings().setBorderWidthAndColor(active ? 1 : 0, active ? HEADER_COLOR : 0);
        }

        for (int i = 0; i < this.framingButtons.length; i++)
        {
            boolean active = this.captureMode == i;
            this.framingButtons[i].getBorderRenderer().getNormalSettings().setBorderWidthAndColor(active ? 1 : 0, active ? HEADER_COLOR : 0);
        }
    }

    private int computePanelContentHeight(int innerWidth)
    {
        int rows = 3; // Camera, Lighting, Export headers
        if (this.cameraExpanded)
        {
            int columns = innerWidth < 200 ? 2 : 4;
            rows += (this.viewButtons.length + columns - 1) / columns;
            rows += 1; // rotation / direction
            rows += innerWidth < 200 ? 2 : 1; // speed
        }
        if (this.lightingExpanded)
        {
            rows += innerWidth < 200 ? 2 : 1; // brightness
            rows += 2; // gamma + reset
        }
        if (this.exportExpanded)
        {
            rows += innerWidth < 200 ? 2 : 1; // output
            rows += innerWidth < 200 ? 3 : 1; // framing
            if (this.captureMode == 2)
            {
                rows += innerWidth < 200 ? 2 : 1; // crop dims
                rows += 1; // reset crop
            }
            rows += innerWidth < 230 ? 2 : 1; // fps / duration
            rows += 2; // save/copy + thumbnail
        }
        return rows * ROW_H;
    }

    private void placeRow(InteractableWidget first, InteractableWidget second, int x, int y, int width, int height)
    {
        int gap = 4;
        int half = (width - gap) / 2;
        this.placePanelWidget(first, x, y, half, height);
        this.placePanelWidget(second, x + half + gap, y, width - half - gap, height);
    }

    private void placeDimensionRow(InteractableWidget a, LabelWidget separator, InteractableWidget b, LabelWidget unit,
                                   int x, int y, int width, int fieldWidth)
    {
        int sepW = 10;
        int unitW = 16;
        int left = x;
        int w1 = Math.min(fieldWidth, Math.max(1, x + width - left));
        this.placePanelWidget(a, left, y, w1, BUTTON_SIZE);
        left += w1 + 2;
        this.placePanelLabel(separator, left, y, sepW);
        left += sepW + 2;
        int w2 = Math.min(fieldWidth, Math.max(1, x + width - left - unitW - 2));
        this.placePanelWidget(b, left, y, w2, BUTTON_SIZE);
        left += w2 + 2;
        this.placePanelLabel(unit, left, y, Math.max(1, x + width - left));
    }

    private int layoutSectionHeader(GenericButton header, String name, boolean expanded, int x, int y, int width)
    {
        this.placePanelWidget(header, x, y, width, BUTTON_SIZE);
        return y + ROW_H;
    }

    private void placePanelLabel(LabelWidget label, int x, int y, int width)
    {
        this.panelWidgetY.put(label, y);
        label.updateWidgetState();
        if (y < this.getContentTop() || y + BUTTON_SIZE > this.getPanelFooterTop() - 4)
        {
            this.parkWidget(label);
        }
        else
        {
            label.setPositionAndSize(x, y + (BUTTON_SIZE - 8) / 2, Math.max(1, width), LABEL_HEIGHT);
        }
    }

    private void placePanelWidget(InteractableWidget widget, int x, int y, int width, int height)
    {
        this.panelWidgetY.put(widget, y);
        widget.updateWidgetState();
        if (y < this.getContentTop() || y + height > this.getPanelFooterTop() - 4)
        {
            widget.setPositionAndSize(this.getRight() + 8, this.getY() - 100, width, height);
        }
        else
        {
            widget.setPositionAndSize(x, y, width, height);
        }
    }

    private void parkWidget(InteractableWidget widget)
    {
        if (widget != null)
        {
            widget.setPosition(this.getRight() + 8, this.getY() - 100);
        }
    }

    private void parkPanelContentWidgets()
    {
        this.panelWidgetY.clear();
        for (InteractableWidget widget : this.getPanelWidgets()) this.parkWidget(widget);
    }

    @Override
    public boolean onMouseScrolled(int mouseX, int mouseY, double mouseWheelDelta, double horizontalWheelDelta)
    {
        if (this.panelExpanded && this.viewButtons != null &&
            mouseX >= this.getRight() - this.getPanelWidth() && mouseY >= this.getContentTop())
        {
            int step = mouseWheelDelta < 0 ? ROW_H : -ROW_H;
            this.panelScroll = MathHelper.clamp(this.panelScroll + step, 0, this.getMaxPanelScroll());
            return true;
        }

        return super.onMouseScrolled(mouseX, mouseY, mouseWheelDelta, horizontalWheelDelta);
    }

    private int getMaxPanelScroll()
    {
        int overflow = Math.max(0, this.panelContentHeight - this.getPanelViewHeight());
        // Round up to a whole row so the snapped scroll stays on the row grid.
        return ((overflow + ROW_H - 1) / ROW_H) * ROW_H;
    }

    private int getPanelFooterTop()
    {
        return this.getY() + this.getScreenHeight() - BUTTON_SIZE - LABEL_HEIGHT - 18;
    }

    private int getPanelViewHeight()
    {
        return Math.max(0, this.getPanelFooterTop() - 4 - this.getContentTop());
    }

    private int getContentTop()
    {
        return this.getY() + BUTTON_SIZE + 12;
    }

    private int getPanelWidth()
    {
        int available = Math.max(1, this.getScreenWidth() - 80);
        return Math.min(PANEL_WIDTH, Math.max(Math.min(180, available),
                Math.min(available, (int) (this.getScreenWidth() * 0.40))));
    }

    private <T extends BaseTextFieldWidget> T addTextField(T field, Consumer<String> listener)
    {
        field.setListener(listener);
        return this.addWidget(field);
    }

    private List<InteractableWidget> getPanelWidgets()
    {
        return this.cachedPanelWidgets != null ? this.cachedPanelWidgets : this.buildPanelWidgets();
    }

    private List<InteractableWidget> buildPanelWidgets()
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
                widgets.add(this.widthField); widgets.add(this.heightField);
                Collections.addAll(widgets, this.framingButtons);
                if (this.captureMode == 2)
                {
                    widgets.add(this.cropWidthField); widgets.add(this.cropHeightField); widgets.add(this.resetCropButton);
                }
                widgets.add(this.fpsField); widgets.add(this.durationField);
                widgets.add(this.saveButton); widgets.add(this.copyButton);
                widgets.add(this.thumbnailButton);
            }
        }
        else
        {
            widgets.add(this.saveButton);
            widgets.add(this.copyButton);
        }
        widgets.add(this.gifButton);
        if (this.closeButton != null) widgets.add(this.closeButton);
        widgets.removeIf(widget -> widget == null || widget.isEnabled() == false);
        return widgets;
    }

    private final class ValueSlider extends HorizontalSliderWidget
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

    private static final class ValueSliderCallback implements SliderCallbackWithText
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
            double stepped = Math.round(raw / this.step) * this.step;
            // Without this, 1552 * 0.1 shows up in the text field as 155.20000000000002
            stepped = Math.round(stepped * 1000.0) / 1000.0;
            this.setter.accept(Math.max(this.min, Math.min(this.max, stepped)));
        }
        public StyledTextLine getDisplayText() { return StyledTextLine.EMPTY; }
        public void updateDisplayText() {}
    }

    private GenericButton createViewButton(String name, float yRot, float xRot, int presetIndex)
    {
        String key = "schematicpreview.button.view." + name;
        GenericButton button = GenericButton.create(BUTTON_SIZE, () -> StringUtils.translate(key),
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
        button.setAutomaticWidth(false);
        return button;
    }

    private GenericButton createActionButton(java.util.function.Supplier<String> label, ButtonActionListener action)
    {
        GenericButton button = GenericButton.create(BUTTON_SIZE, label, action);
        button.setAutomaticWidth(false);
        return button;
    }

    private GenericButton createFramingButton(int mode, String name)
    {
        GenericButton button = GenericButton.create(BUTTON_SIZE, () -> StringUtils.translate("schematicpreview.button.gif." + name),
                () -> {
                    this.captureMode = mode;
                    this.updateCropAspect();
                });
        button.setAutomaticWidth(false);
        return button;
    }

    private GenericButton createSectionHeader(String name, java.util.function.BooleanSupplier expanded, Runnable action)
    {
        GenericButton header = GenericButton.create(BUTTON_SIZE,
                () -> StringUtils.translate("schematicpreview.panel." + name) + (expanded.getAsBoolean() ? "  -" : "  +"),
                () -> action.run());
        header.setAutomaticWidth(false);
        header.setRenderButtonBackgroundTexture(false);
        header.getBackgroundRenderer().getNormalSettings().setEnabledAndColor(true, 0xFF222222);
        header.getBackgroundRenderer().getHoverSettings().setEnabledAndColor(true, 0xFF2D2D2D);
        header.getBorderRenderer().getNormalSettings().setBorderWidthAndColor(1, PANEL_DIVIDER);
        header.getTextSettings().setTextColor(HEADER_COLOR);
        header.getTextSettings().setHoveredTextColor(0xFFA0C8FF);
        return header;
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
        else if (status.isEmpty() && this.captureMode == 2 && (this.widget == null || this.widget.hasCropSelection() == false))
        {
            status = StringUtils.translate("schematicpreview.message.gif_crop_missing");
        }
        else if (status.isEmpty() && dev.froyln.schematicpreview.gui.GifCaptureMath.isValid(
                this.captureWidth, this.captureHeight, this.captureFps, this.captureDuration))
        {
            int frames = dev.froyln.schematicpreview.gui.GifCaptureMath.getFrameCount(this.captureFps, this.captureDuration);
            double effectiveDuration = GifCaptureMath.durationCentiseconds(this.captureFps, frames) / 100.0;
            status = StringUtils.translate("schematicpreview.status.gif_ready", frames, effectiveDuration);
        }
        if (status.equals(this.lastStatusText) == false)
        {
            this.lastStatusText = status;
            this.statusLabel.setLines(StyledTextLine.unParsed(status));
        }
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
    public void render(int mouseX, int mouseY, float partialTicks)
    {
        this.positionButtons();
        super.render(mouseX, mouseY, partialTicks);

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
                this.keyboardFocusVisible = true;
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

            if (this.keyboardFocus instanceof HorizontalSliderWidget) return true;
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
            this.keyboardFocusVisible = false;
        }
        else
        {
            if (this.keyboardFocus instanceof BaseTextFieldWidget)
            {
                this.fieldStartValues.remove((BaseTextFieldWidget) this.keyboardFocus);
                this.keyboardFocus = null;
            }
            this.keyboardFocusVisible = false;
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
        if (this.keyboardFocusVisible && this.keyboardFocus != null && this.keyboardFocus.getX() <= this.getRight() &&
            this.keyboardFocus.getY() >= this.getY() && this.getKeyboardWidgets().contains(this.keyboardFocus))
        {
            ShapeRenderUtils.renderOutlinedRectangle(this.keyboardFocus.getX() - 1, this.keyboardFocus.getY() - 1,
                    this.z + 2, this.keyboardFocus.getWidth() + 2, this.keyboardFocus.getHeight() + 2,
                    0x00000000, HEADER_COLOR, RenderContext.DUMMY);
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
        this.requestSizedImage(image -> ScreenshotUtil.saveAsync(image, this.path, file -> {
            if (file != null)
            {
                MessageDispatcher.success().translate("schematicpreview.message.screenshot_saved", file.getName());
            }
            else
            {
                MessageDispatcher.error().translate("schematicpreview.message.screenshot_failed");
            }
        }));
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
    public void removed()
    {
        if (this.widget != null)
        {
            this.widget.close();
        }

        super.removed();
    }
}
