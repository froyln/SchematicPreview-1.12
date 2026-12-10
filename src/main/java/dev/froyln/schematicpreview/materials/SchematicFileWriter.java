package dev.froyln.schematicpreview.materials;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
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
        return publish(file, write, true);
    }

    public static boolean create(Path file, Predicate<Path> write)
    {
        return publish(file, write, false);
    }

    private static boolean publish(Path file, Predicate<Path> write, boolean overwrite)
    {
        try
        {
            Path destination = overwrite ? file.toRealPath() : file.toAbsolutePath();
            Path temporary = Files.createTempFile(destination.getParent(), ".schematicpreview-", ".tmp");

            try
            {
                if (write.test(temporary) == false)
                {
                    return false;
                }

                if (overwrite)
                {
                    Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
                else
                {
                    try
                    {
                        Files.createLink(destination, temporary);
                    }
                    catch (FileAlreadyExistsException e)
                    {
                        throw e;
                    }
                    catch (IOException | UnsupportedOperationException e)
                    {
                        Files.copy(temporary, destination);
                    }
                }

                return true;
            }
            finally
            {
                Files.deleteIfExists(temporary);
            }
        }
        catch (FileAlreadyExistsException e)
        {
            MessageDispatcher.error().translate("litematica.error.schematic_write_to_file_failed.exists", file.toString());
            return false;
        }
        catch (IOException e)
        {
            MessageDispatcher.error().translate("litematica.error.schematic_write_to_file_failed.exception", file.toString());
            return false;
        }
    }
}
