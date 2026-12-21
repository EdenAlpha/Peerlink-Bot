import android.graphics.Bitmap;
import com.peerlink.app.service.ScoreBoardDetector;
import com.peerlink.app.service.MatchScreenProbe;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;

/** JDK 17 harness. Run from the repository root with the release classes and Kotlin stdlib. */
public final class ReplayBoards {
    // A third field requests a centered fit with a black matte.
    private static final int[][] SIZES = {
        {0,0}, {1280,576}, {1066,480}, {1920,864}, {2400,1080}, {1280,720,1},
        {1920,1080,1}, {2400,1080,1}, {1440,720,1}, {2048,1536,1}
    };
    private static final int[][] JPEG = {
        {1138,512}, {1520,720,1}, {1600,720}, {2340,1080,1}, {2220,1080,1},
        {2560,1440,1}, {2160,1080,1}, {1920,1080,1}, {1560,720,1}, {1280,576}
    };

    private static BufferedImage scale(BufferedImage source, int[] size) {
        int w = size[0], h = size[1];
        if (w == 0) return source;
        int rw = w, rh = h;
        if (size.length > 2) {
            rw = Math.min(w, source.getWidth() * h / source.getHeight());
            rh = Math.min(h, source.getHeight() * w / source.getWidth());
        }
        var out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(source, (w-rw)/2, (h-rh)/2, rw, rh, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static BufferedImage jpeg(BufferedImage source) throws Exception {
        var bytes = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (var stream = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(stream);
            var params = writer.getDefaultWriteParam();
            params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            params.setCompressionQuality(.88f);
            writer.write(null, new IIOImage(source, null, null), params);
        } finally {
            writer.dispose();
        }
        return ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static boolean check(BufferedImage image, String[] expected) {
        int h = Math.min(image.getHeight(), 540);
        int w = image.getWidth() * h / image.getHeight();
        var preview = scale(image, new int[]{w, h});
        int rows = h * 34 / 100;
        var sample = MatchScreenProbe.INSTANCE.read(preview.getRGB(0, 0, w, rows, null, 0, w), w, rows);
        if (sample.getMinute() != null || (expected[1].equals("STATS_BOARD") && !sample.getPossibleBoard())) {
            System.err.println("Missed header or misread clock " + sample);
            return false;
        }
        var reader = ScoreBoardDetector.INSTANCE;
        var result = reader.analyze(new Bitmap(image), ScoreBoardDetector.Geometry.Full.INSTANCE);
        boolean board = result != null && result.getType() == ScoreBoardDetector.ScreenType.STATS_BOARD;
        if (!expected[1].equals("STATS_BOARD")) return !board;
        if (!board || !result.getFinality().name().equals(expected[2]) ||
                !(result.getHome()+"-"+result.getAway()).equals(expected[3]) ||
                result.getStats() == null) return false;
        int i = 4;
        for (String stat : reader.getSTAT_NAMES()) {
            var pair = result.getStats().get(stat);
            if (pair == null || !(pair.getFirst()+":"+pair.getSecond()).equals(expected[i++])) return false;
        }
        return i == expected.length;
    }

    public static void main(String[] args) throws Exception {
        int boards = 0, negatives = 0, failed = 0;
        for (var line : Files.readAllLines(Path.of("tests/wifi_reader/boards.txt"))) {
            var expected = line.split(" ");
            Path file = Path.of(expected[0]);
            if (expected[0].startsWith("shot_")) {
                if (args.length == 0) continue; // optional private captures
                file = Path.of(args[0], expected[0]);
            }
            var source = ImageIO.read(file.toFile());
            for (boolean compressed : new boolean[]{false,true}) {
                for (var size : compressed ? JPEG : SIZES) {
                    var image = scale(source, size);
                    if (compressed) image = jpeg(image);
                    if (expected[1].equals("STATS_BOARD")) boards++;
                    else negatives++;
                    if (!check(image, expected)) {
                        failed++;
                        System.err.println(file.getFileName() + " " + image.getWidth() + "x"
                                + image.getHeight() + " JPEG=" + compressed);
                    }
                }
            }
        }
        System.out.println("Board variants " + boards + ", other screens " + negatives + ", failures " + failed);
        if (failed != 0) throw new AssertionError("Board replay failed");
    }
}
