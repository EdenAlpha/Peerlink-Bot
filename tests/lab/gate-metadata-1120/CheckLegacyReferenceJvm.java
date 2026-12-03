import com.peerlink.app.bot.GateCodec;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

/** Offline fixture. It is not part of the remote Python producer. */
public class CheckLegacyReferenceJvm {
    public static void main(String[] arguments) {
        try {
            if (arguments.length != 0) System.exit(2);
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
            for (String version : new String[] {"6.1.1", "6.2.0"}) {
                byte[] bytes = GateCodec.INSTANCE.sKeyword(version, "11.1.0").getBytes(StandardCharsets.UTF_8);
                try {
                    int length = 0;
                    while (length < bytes.length && bytes[length] != 0) length++;
                    var digest = MessageDigest.getInstance("SHA-256");
                    digest.update(bytes, 0, length);
                    String expected = version + " " + length + " " + HexFormat.of().formatHex(digest.digest());
                    if (!expected.equals(input.readLine())) System.exit(2);
                } finally {
                    Arrays.fill(bytes, (byte) 0);
                }
            }
            if (input.readLine() != null) System.exit(2);
        } catch (Exception ignored) {
            System.exit(2);
        }
    }
}
