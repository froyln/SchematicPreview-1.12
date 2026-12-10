package dev.froyln.schematicpreview.gui;

/** Normalized crop framing shared by the preview overlay and image exports. */
public final class CaptureCropMath
{
    private CaptureCropMath()
    {
    }

    /** Returns center X/Y and width/height as fractions of the source view height. */
    public static double[] normalize(int x, int y, int width, int height, int viewWidth, int viewHeight)
    {
        return new double[] {
            (x + width / 2.0) / viewHeight - 0.5 * viewWidth / viewHeight,
            0.5 - (y + height / 2.0) / viewHeight,
            (double) width / viewHeight,
            (double) height / viewHeight
        };
    }

    /** Returns x, y, width, and height, keeping the normalized framing through any resize. */
    public static int[] bounds(double[] framing, int viewWidth, int viewHeight)
    {
        int width = (int) Math.round(framing[2] * viewHeight);
        int height = (int) Math.round(framing[3] * viewHeight);
        int x = (int) Math.round((framing[0] + 0.5 * viewWidth / viewHeight) * viewHeight - width / 2.0);
        int y = (int) Math.round((0.5 - framing[1]) * viewHeight - height / 2.0);
        return new int[] { x, y, width, height };
    }

    /** Resizes selected edges independently; direction flags identify the fixed opposite edges. */
    public static int[] resizeFree(int anchorX, int anchorY, int pointerX, int pointerY,
                                   boolean fromLeft, boolean fromTop, boolean resizeX, boolean resizeY,
                                   int oldX, int oldY, int oldWidth, int oldHeight, int viewWidth, int viewHeight)
    {
        pointerX = clamp(pointerX, 0, viewWidth);
        pointerY = clamp(pointerY, 0, viewHeight);
        int left = resizeX ? (fromLeft ? Math.min(pointerX, anchorX) : Math.min(anchorX, pointerX)) : oldX;
        int right = resizeX ? (fromLeft ? Math.max(pointerX, anchorX) : Math.max(anchorX, pointerX)) : oldX + oldWidth;
        int top = resizeY ? (fromTop ? Math.min(pointerY, anchorY) : Math.min(anchorY, pointerY)) : oldY;
        int bottom = resizeY ? (fromTop ? Math.max(pointerY, anchorY) : Math.max(anchorY, pointerY)) : oldY + oldHeight;
        return new int[] { left, top, Math.max(0, right - left), Math.max(0, bottom - top) };
    }

    public static int[] move(int x, int y, int width, int height, int dx, int dy, int viewWidth, int viewHeight)
    {
        return new int[] {
            clamp(x + dx, 0, Math.max(0, viewWidth - width)),
            clamp(y + dy, 0, Math.max(0, viewHeight - height)),
            width, height
        };
    }

    private static int clamp(int value, int min, int max)
    {
        return Math.max(min, Math.min(max, value));
    }
}
