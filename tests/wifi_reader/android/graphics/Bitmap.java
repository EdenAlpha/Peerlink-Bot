package android.graphics;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** Host-only surface adapter for the compiled Kotlin reader. */
public final class Bitmap {
    private BufferedImage image;

    public Bitmap(BufferedImage image) { this.image = image; }
    public int getWidth() { return image.getWidth(); }
    public int getHeight() { return image.getHeight(); }
    public void getPixels(int[] dst, int offset, int stride, int x, int y, int w, int h) {
        image.getRGB(x, y, w, h, dst, offset, stride);
    }
    public void recycle() { image = null; }
    public static Bitmap createScaledBitmap(Bitmap source, int w, int h, boolean filter) {
        BufferedImage target = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, filter
                    ? RenderingHints.VALUE_INTERPOLATION_BILINEAR
                    : RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g.drawImage(source.image, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return new Bitmap(target);
    }
}
