package dev.froyln.schematicpreview.util;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FilePublication
{
    private FilePublication()
    {
    }

    /** Publishes a completed temporary file without replacing the destination. */
    public static void create(Path temporary, Path destination) throws IOException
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
            // Filesystems without hard links still get an exclusive destination.
            Files.copy(temporary, destination);
        }
    }
}
