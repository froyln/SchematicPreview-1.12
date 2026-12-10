package dev.froyln.schematicpreview.gui;

/** Small, renderer-independent GIF settings and frame timing rules. */
public final class GifCaptureMath
{
    private static final int MAX_PIXELS = 4 * 1024 * 1024;

    private GifCaptureMath()
    {
    }

    public static boolean isValid(int width, int height, int fps, double durationSeconds)
    {
        return areDimensionsValid(width, height) && fps >= 1 && fps <= 30 &&
               Double.isFinite(durationSeconds) && durationSeconds >= 0.1 && durationSeconds <= 60.0 &&
               getFrameCount(fps, durationSeconds) <= 1800;
    }

    public static int getFrameCount(int fps, double durationSeconds)
    {
        return Math.max(1, (int) Math.round(fps * durationSeconds));
    }

    public static boolean areDimensionsValid(int width, int height)
    {
        return width >= 16 && height >= 16 && width <= 2048 && height <= 2048 && (long) width * height <= MAX_PIXELS;
    }

    public static float frameYaw(float startYaw, int frame, int frameCount)
    {
        if (frameCount < 1 || frame < 0 || frame >= frameCount)
        {
            throw new IllegalArgumentException("Invalid GIF frame index");
        }

        return startYaw + 360f * frame / frameCount;
    }

    public static int frameDelayCentiseconds(int fps, int frameIndex)
    {
        long start = durationCentiseconds(fps, frameIndex);
        long end = durationCentiseconds(fps, frameIndex + 1);
        return (int) (end - start);
    }

    public static long durationCentiseconds(int fps, int frameCount)
    {
        return Math.round(100.0 * frameCount / fps);
    }

    public static int delayCentiseconds(int fps)
    {
        if (fps < 1 || fps > 30)
        {
            throw new IllegalArgumentException("FPS out of range");
        }

        return Math.max(2, (int) Math.round(100.0 / fps));
    }
}
