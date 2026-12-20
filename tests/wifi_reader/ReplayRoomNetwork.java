import com.peerlink.app.service.RoomEvidence;
import com.peerlink.app.service.RoomExchange;
import com.peerlink.app.tunnel.RoomFingerprint;
import com.peerlink.app.tunnel.RoomTraffic;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.TreeMap;

/**
 * Read anonymous traffic metadata in the ReplayRoomTiming format, with
 * "s ID group" and "g time HOME|AWAY" for an independently labelled gate.
 * Use sorted, complete, deduplicated outgoing writes only. No payloads.
 * An input gate is tested with just the observations up to that instant.
 */
public final class ReplayRoomNetwork {
    record Write(long at, int flow, int bytes) {}
    record Gate(long at, String expected) {}

    final ArrayList<Write> writes = new ArrayList<>();
    final ArrayList<Long> joins = new ArrayList<>();
    final ArrayList<Gate> gates = new ArrayList<>();
    final TreeMap<String, Integer> counts = new TreeMap<>();
    String group, id;

    void add(String key) { counts.merge(key, 1, Integer::sum); }

    RoomFingerprint.Observation check(long at) {
        var window = new RoomTraffic.Window(true);
        var flows = new HashMap<Integer, RoomTraffic>();
        for (var write : writes) {
            if (write.at() > at) break;
            flows.computeIfAbsent(write.flow(), ignored -> new RoomTraffic(window))
                .accept(write.bytes(), true, write.at());
        }
        return window.getFingerprint().inspect(at);
    }

    void trial() {
        if (id == null) return;
        writes.sort(Comparator.comparingLong(Write::at));
        for (long at : joins) {
            var seen = check(at + 2200);
            boolean near = seen != null && seen.getRoomAt() >= at - 9000;
            add("logged join " + (near ? seen.getAction().name() : "no recent pattern"));
        }
        for (var gate : gates) {
            var seen = check(gate.at());
            var proof = RoomEvidence.Proof.Companion.fromTraffic(seen, gate.at());
            var side = proof == null ? null : proof.getSignal().getSide();
            var result = side == null ? "unknown" : side.name().equals(gate.expected()) ? "matched" : "wrong";
            if (proof != null) {
                var outgoing = new RoomExchange(proof, gate.at(), 101).outgoing();
                if (!outgoing.equals(RoomExchange.Message.Companion.parse(java.util.Arrays.asList(("PLM1|" + outgoing.encode()).split("\\|")))))
                    throw new AssertionError("Malformed network proposal");
            }
            add(group + " " + gate.expected() + " " + result);
            if (System.getenv("TRACE_REPLAY") != null) System.err.println(id + " " + gate + " " + seen);
            if ("wrong".equals(result)) throw new AssertionError("Incorrect role at gate");
        }
        writes.clear();
        joins.clear();
        gates.clear();
    }

    public static void main(String[] args) throws Exception {
        var run = new ReplayRoomNetwork();
        var in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null;) {
            String[] p = line.split(" ");
            switch (p[0]) {
                case "s" -> { run.trial(); run.id = p[1]; run.group = p[2]; }
                case "t" -> run.writes.add(new Write(Long.parseLong(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])));
                case "j" -> run.joins.add(Long.parseLong(p[1]));
                case "g" -> run.gates.add(new Gate(Long.parseLong(p[1]), p[2]));
            }
        }
        run.trial();
        run.counts.forEach((category, n) -> System.out.println(category + " " + n));
    }
}
