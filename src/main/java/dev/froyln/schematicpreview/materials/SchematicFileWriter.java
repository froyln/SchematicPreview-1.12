package dev.froyln.schematicpreview.materials;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Predicate;

import fi.dy.masa.malilib.overlay.message.MessageDispatcher;

/** Writes beside the destination so a serialization failure leaves the original intact. */
public final class SchematicFileWriter
{
    private SchematicFileWriter()
    {
    }

    public static boolean overwrite(Path file, Predicate<Path> write)
    {
        try
        {
            Path destination = file.toRealPath();
            Path temporary = Files.createTempFile(destination.getParent(), ".schematicpreview-", ".tmp");

            try
            {
                if (write.test(temporary) == false)
                {
                    return false;
                }

                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return true;
            }
            finally
            {
                Files.deleteIfExists(temporary);
            }
        }
        catch (IOException e)
        {
            MessageDispatcher.error().translate("litematica.error.schematic_write_to_file_failed.exception", file.toString());
            return false;
        }
    }
}
