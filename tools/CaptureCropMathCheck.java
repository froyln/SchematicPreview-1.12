import dev.froyln.schematicpreview.gui.CaptureCropMath;

public final class CaptureCropMathCheck
{
    public static void main(String[] args)
    {
        double[] framing = CaptureCropMath.normalize(820, 291, 165, 330, 1806, 912);
        int[] intermediate = CaptureCropMath.bounds(framing, 0.5, 38, 78);
        int[] resized = CaptureCropMath.bounds(framing, 0.5, 1000, 600);
        double[] recovered = CaptureCropMath.normalize(resized[0], resized[1], resized[2], resized[3], 1000, 600);

        assert intermediate[2] == 14;
        assert intermediate[3] == 28;
        assert Math.abs(recovered[0] - framing[0]) < 0.002;
        assert Math.abs(recovered[1] - framing[1]) < 0.002;
        assert Math.abs(recovered[2] - framing[2]) < 0.002;
        assert resized[2] == 109;
        assert resized[3] == 217;

        int[] moved = CaptureCropMath.move(4, 5, 20, 30, 100, -100, 38, 78);
        assert moved[0] == 18 && moved[1] == 0;
        int[] oversizedMove = CaptureCropMath.move(4, 5, 50, 80, 100, 100, 38, 78);
        assert oversizedMove[0] == 0 && oversizedMove[1] == 0;

        int[] crossingAnchor = CaptureCropMath.resize(200, 200, 220, 220, 0.5, true, true, 400, 400);
        assert crossingAnchor[2] == 0 && crossingAnchor[3] == 0;
        int[] resizedCrop = CaptureCropMath.resize(200, 200, 140, 160, 1.5, true, true, 400, 400);
        assert resizedCrop[0] == 140 && resizedCrop[1] == 160;
        assert resizedCrop[2] == 60 && resizedCrop[3] == 40;
    }
}
