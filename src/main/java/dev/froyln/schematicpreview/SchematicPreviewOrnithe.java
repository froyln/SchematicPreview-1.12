package dev.froyln.schematicpreview;

import malilib.registry.Registry;
import net.ornithemc.osl.entrypoints.api.client.ClientModInitializer;

public class SchematicPreviewOrnithe implements ClientModInitializer
{
    @Override
    public void initClient()
    {
        Registry.INITIALIZATION_DISPATCHER.registerInitializationHandler(new InitHandler());
    }
}
