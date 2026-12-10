import dev.froyln.schematicpreview.gui.CaptureCropMath;

public final class CaptureCropMathCheck
{
    public static void main(String[] args)
    {
        double[] framing = CaptureCropMath.normalize(820, 291, 165, 330, 1806, 912);
        int[] intermediate = CaptureCropMath.bounds(framing, 38, 78);
        int[] resized = CaptureCropMath.bounds(framing, 1000, 600);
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

        int[] crossingAnchor = CaptureCropMath.resizeFree(200, 200, 180, 180, true, true,
                true, true, 200, 200, 80, 80, 400, 400);
        assert crossingAnchor[0] == 180 && crossingAnchor[1] == 180;
        assert crossingAnchor[2] == 20 && crossingAnchor[3] == 20;
        int[] resizedCrop = CaptureCropMath.resizeFree(200, 200, 140, 160, true, true,
                true, true, 100, 100, 100, 100, 400, 400);
        assert resizedCrop[0] == 140 && resizedCrop[1] == 160;
        assert resizedCrop[2] == 60 && resizedCrop[3] == 40;
        int[] topEdge = CaptureCropMath.resizeFree(50, 250, 50, 150, false, true,
                false, true, 50, 100, 100, 100, 400, 400);
        assert topEdge[0] == 50 && topEdge[2] == 100 && topEdge[1] == 150 && topEdge[3] == 100;
    }
}
