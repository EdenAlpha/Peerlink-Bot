import com.peerlink.app.service.RoomEvidence;
import com.peerlink.app.service.RoomExchange;
import com.peerlink.app.tunnel.RoomTraffic;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

/** Synthetic perturbations to paired ReplayRoomNetwork inputs, never live traffic. */
public final class RoomNetworkSensitivity {
    record Write(long at, int flow, int bytes) {}
    static final class Phone {
        long gate;
        String expected;
        final List<Write> input = new ArrayList<>();

        RoomEvidence.Proof check(Random r, int jitter, int omitPercent) {
            var window = new RoomTraffic.Window(true);
            var flows = new HashMap<Integer, RoomTraffic>();
            var last = new HashMap<Integer, Long>();
            var perturbed = new ArrayList<Write>();
            for (var item : input) {
                if (item.at() > gate || item.at() < gate - 181000) continue;
                // Simulate unobserved *complete* groups. TCP loss and retransmission
                // are different and should be handled by the existing stream.
                if (r.nextInt(100) < omitPercent) continue;
                long at = item.at() + r.nextInt(2 * jitter + 1) - jitter;
                at = Math.max(at, last.getOrDefault(item.flow(), 0L));
                last.put(item.flow(), at);
                if (at <= gate) perturbed.add(new Write(at, item.flow(), item.bytes()));
            }
            perturbed.sort(Comparator.comparingLong(Write::at));
            for (var w : perturbed) {
                var stream = flows.computeIfAbsent(w.flow(), ignored -> new RoomTraffic(window));
                int a = r.nextInt(w.bytes());
                if (a != 0) stream.accept(a, false, w.at());
                stream.accept(0, true, w.at()); // duplicate, contributes no new bytes
                stream.accept(w.bytes() - a, true, w.at());
            }
            var proof = RoomEvidence.Proof.Companion.fromTraffic(window.getFingerprint().inspect(gate), gate);
            if (proof != null && !expected.equals(proof.getSignal().getSide().name()))
                throw new AssertionError("Wrong local inference");
            return proof;
        }
    }
    static RoomExchange.Message message(RoomExchange from) {
        var fields = ("PLM1|" + from.outgoing().encode()).split("\\|");
        return RoomExchange.Message.Companion.parse(Arrays.asList(fields));
    }
    public static void main(String[] args) throws Exception {
        var pairs = new TreeMap<String, List<Phone>>();
        var reader = new BufferedReader(new InputStreamReader(System.in));
        Phone phone = null;
        for (String line; (line = reader.readLine()) != null;) {
            var f = line.split(" ");
            if (f[0].equals("s")) {
                phone = null;
                if (f.length == 4) {
                    phone = new Phone();
                    pairs.computeIfAbsent(f[3], k -> new ArrayList<>()).add(phone);
                }
            }
            if (phone == null) continue;
            if (f[0].equals("t")) phone.input.add(new Write(Long.parseLong(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3])));
            if (f[0].equals("g")) { phone.gate = Long.parseLong(f[1]); phone.expected = f[2]; }
        }
        if (pairs.isEmpty()) throw new AssertionError("No labelled pairs");
        var r = new Random(51001);
        for (var pair : pairs.values()) {
            if (pair.size() != 2) throw new AssertionError("Incomplete pair");
            for (int omit : new int[]{0, 1, 5}) {
                int ok = 0;
                for (int n = 0; n < 1000; n++) {
                    var a = pair.get(0).check(r, 150, omit);
                    var b = pair.get(1).check(r, 150, omit);
                    if (a == null || b == null) continue;
                    var x = new RoomExchange(a, 0, 2L*n+1);
                    var y = new RoomExchange(b, 0, 2L*n+2);
                    for (int i = 0; i < 3; i++) {
                        var p = message(x);
                        var q = message(y);
                        x.receive(q);
                        y.receive(p);
                    }
                    if (x.getConfirmed() == null && y.getConfirmed() == null) continue;
                    if (x.getConfirmed() != a.getSignal().getSide() || y.getConfirmed() != b.getSignal().getSide())
                        throw new AssertionError("Incomplete or reversed confirmation");
                    ok++;
                }
                System.out.printf("omit=%d%% both=%d unresolved=%d%n", omit, ok, 1000-ok);
            }
        }
    }
}
