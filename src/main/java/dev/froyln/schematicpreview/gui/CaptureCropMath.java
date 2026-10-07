package dev.froyln.schematicpreview.gui;

/** Normalized crop framing shared by the preview overlay and image exports. */
public final class CaptureCropMath
{
    private CaptureCropMath()
    {
    }

    /** Returns center X, center Y, and height as fractions of the source view height. */
    public static double[] normalize(int x, int y, int width, int height, int viewWidth, int viewHeight)
    {
        return new double[] {
            (x + width / 2.0) / viewHeight - 0.5 * viewWidth / viewHeight,
            0.5 - (y + height / 2.0) / viewHeight,
            (double) height / viewHeight
        };
    }

    /** Returns x, y, width, and height, keeping the normalized framing through any resize. */
    public static int[] bounds(double[] framing, double aspect, int viewWidth, int viewHeight)
    {
        int height = (int) Math.round(framing[2] * viewHeight);
        int width = (int) Math.round(height * aspect);
        int x = (int) Math.round((framing[0] + 0.5 * viewWidth / viewHeight) * viewHeight - width / 2.0);
        int y = (int) Math.round((0.5 - framing[1]) * viewHeight - height / 2.0);
        return new int[] { x, y, width, height };
    }

    public static int[] move(int x, int y, int width, int height, int dx, int dy, int viewWidth, int viewHeight)
    {
        return new int[] {
            clamp(x + dx, 0, Math.max(0, viewWidth - width)),
            clamp(y + dy, 0, Math.max(0, viewHeight - height)),
            width, height
        };
    }

    public static int[] resize(int anchorX, int anchorY, int pointerX, int pointerY, double aspect,
                               boolean fromLeft, boolean fromTop, int viewWidth, int viewHeight)
    {
        int rawWidth = Math.max(0, fromLeft ? anchorX - pointerX : pointerX - anchorX);
        int rawHeight = Math.max(0, fromTop ? anchorY - pointerY : pointerY - anchorY);
        int width = rawHeight > 0 && rawWidth / (double) rawHeight > aspect
                ? (int) Math.round(rawHeight * aspect) : rawWidth;
        int height = rawWidth > 0 && rawWidth / (double) Math.max(1, rawHeight) < aspect
                ? (int) Math.round(rawWidth / aspect) : rawHeight;
        int availableWidth = fromLeft ? anchorX : viewWidth - anchorX;
        int availableHeight = fromTop ? anchorY : viewHeight - anchorY;
        double scale = Math.min(1.0, Math.min(availableWidth / (double) Math.max(1, width),
                                               availableHeight / (double) Math.max(1, height)));
        width = (int) Math.floor(width * scale);
        height = (int) Math.floor(height * scale);
        return new int[] { fromLeft ? anchorX - width : anchorX, fromTop ? anchorY - height : anchorY, width, height };
    }

    private static int clamp(int value, int min, int max)
    {
        return Math.max(min, Math.min(max, value));
    }
}
