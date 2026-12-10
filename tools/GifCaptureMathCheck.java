import dev.froyln.schematicpreview.gui.GifCaptureMath;

public final class GifCaptureMathCheck
{
    public static void main(String[] args)
    {
        assert GifCaptureMath.isValid(256, 256, 10, 10);
        assert GifCaptureMath.isValid(2048, 2048, 10, 10);
        assert GifCaptureMath.isValid(900, 600, 24, 2.5);
        assert GifCaptureMath.isValid(2048, 2049, 10, 10) == false;
        assert GifCaptureMath.isValid(512, 512, 0, 10) == false;
        assert GifCaptureMath.getFrameCount(24, 2.5) == 60;
        assert GifCaptureMath.isValid(100, 100, 30, 60.1) == false;
        assert GifCaptureMath.frameYaw(30f, 0, 10) == 30f;
        assert GifCaptureMath.frameYaw(30f, 5, 10) == 210f;
        assert GifCaptureMath.frameYaw(30f, 9, 10) == 354f;
        assert GifCaptureMath.delayCentiseconds(5) == 20;
        assert GifCaptureMath.delayCentiseconds(10) == 10;
        assert GifCaptureMath.delayCentiseconds(15) == 7;
    }
}
