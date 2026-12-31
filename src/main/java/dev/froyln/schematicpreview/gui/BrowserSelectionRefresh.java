package dev.froyln.schematicpreview.gui;

import java.nio.file.Path;

/**
 * Plain (non-mixin) interface implemented by {@code BaseSchematicBrowserScreenMixin} so async
 * selection loads can refresh the active browser screen (including subclass buttons such as
 * {@code SchematicManagerScreen}) once off-thread parsing completes.
 */
public interface BrowserSelectionRefresh
{
    void schematicpreview$refreshSelectionIfMatches(Path path);
}
