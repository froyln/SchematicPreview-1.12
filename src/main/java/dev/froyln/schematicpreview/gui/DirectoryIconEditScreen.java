package dev.froyln.schematicpreview.gui;

import java.nio.file.Path;
import javax.annotation.Nullable;
import malilib.gui.BaseTextInputScreen;
import malilib.gui.widget.button.GenericButton;
import malilib.gui.widget.util.TextFieldValidator;
import malilib.overlay.message.MessageDispatcher;
import malilib.util.StringUtils;
import net.minecraft.item.Item;
import dev.froyln.schematicpreview.data.DirectoryIconStore;
import dev.froyln.schematicpreview.data.IconPosition;

/**
 * Right-click-on-directory screen (see {@link PreviewDirectoryEntryWidget}): an item id and a
 * position cycle, persisted through {@link DirectoryIconStore}. Leaving the field empty and
 * pressing OK removes any existing custom icon for the directory.
 */
public class DirectoryIconEditScreen extends BaseTextInputScreen
{
    private final Path directory;
    private final GenericButton positionButton;
    private IconPosition position;

    public DirectoryIconEditScreen(Path directory)
    {
        super("schematicpreview.title.directory_icon", existingItemIdOrEmpty(directory));

        this.directory = directory;
        this.baseHeight += 26;
        PopupScreenCompat.keepPopupSize(this);

        DirectoryIconStore.Entry existing = DirectoryIconStore.get(directory);
        this.position = existing != null ? existing.position : IconPosition.DEFAULT;

        // Before setLabelText(), which already lays out the widgets
        this.positionButton = GenericButton.create(20, this::getPositionButtonLabel, this::cyclePosition);
        this.positionButton.setAutomaticWidth(false);

        this.textField.setTextValidator(new ItemIdValidator());
        this.setLabelText("schematicpreview.gui.change_directory_icon");
    }

    @Override
    protected void reAddActiveWidgets()
    {
        super.reAddActiveWidgets();

        this.addWidget(this.positionButton);
    }

    @Override
    protected void updateWidgetPositions()
    {
        super.updateWidgetPositions();

        int x = this.textField.getX();
        int posY = this.textField.getBottom() + 6;
        this.positionButton.setPositionAndSize(x, posY, this.textField.getWidth(), 20);

        int actionY = this.positionButton.getBottom() + 6;
        this.okButton.setPosition(x, actionY);
        this.resetButton.setPosition(this.okButton.getRight() + 6, actionY);
        this.cancelButton.setPosition(this.resetButton.getRight() + 6, actionY);
    }

    @Override
    protected boolean applyValue()
    {
        String itemId = this.textField.getText().trim();

        boolean saved = itemId.isEmpty() ? DirectoryIconStore.remove(this.directory) :
                DirectoryIconStore.set(this.directory, itemId, this.position);

        if (saved == false)
        {
            MessageDispatcher.error().translate("schematicpreview.message.directory_icon_save_failed");
        }

        return saved;
    }

    private void cyclePosition()
    {
        this.position = this.position.next();
    }

    private String getPositionButtonLabel()
    {
        return StringUtils.translate("schematicpreview.gui.change_directory_icon.pos",
                                      StringUtils.translate("schematicpreview.position." + this.position.jsonName));
    }

    @Nullable
    private static String existingItemIdOrEmpty(Path directory)
    {
        DirectoryIconStore.Entry entry = DirectoryIconStore.get(directory);
        return entry != null ? entry.itemId : "";
    }

    private static final class ItemIdValidator implements TextFieldValidator
    {
        @Override
        public boolean isValidInput(String text)
        {
            return text.trim().isEmpty() || Item.byKey(text.trim()) != null;
        }

        @Override
        public String getErrorMessage(String text)
        {
            return StringUtils.translate("schematicpreview.message.invalid_item_id", text);
        }
    }
}
