import com.peerlink.app.service.RoomWatch;
import com.peerlink.app.tunnel.RoomTraffic;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.TreeSet;

/**
 * Replay only the wake schedule, without Android or screenshots. Input is
 * normalized per-connection write lengths, all times in elapsed milliseconds.
 * s starts a session, t <time> <flow-index> <bytes> adds a complete PSH group,
 * h <time> adds a connectivity check, j <time> marks a known room entry.
 * Output is aggregated across sessions. No packet captures are needed here.
 */
public final class ReplayRoomTiming {
    private record Event(long at, int flow, int bytes) {}
    private static final class Totals {
        int sessions, joins, recent, before, after, withinSecond;
    }

    private final ArrayList<Event> events = new ArrayList<>();
    private final ArrayList<Long> joins = new ArrayList<>();

    private void run(int captureMs, Totals totals) {
        if (joins.isEmpty()) return;
        totals.sessions++;
        events.sort(Comparator.comparingLong(Event::at));
        var window = new RoomTraffic.Window();
        var watch = new RoomWatch(0);
        var flows = new HashMap<Integer, RoomTraffic>();
        var starts = new TreeSet<Long>();
        var cues = new TreeSet<Long>();
        long end = joins.stream().max(Long::compare).orElseThrow() + 6_000;
        int next = 0;
        for (long time = 0; time <= end;) {
            while (next < events.size() && events.get(next).at() <= time) {
                var event = events.get(next++);
                if (event.flow() < 0) {
                    window.signal(RoomTraffic.Cue.CONNECTIVITY, event.at());
                } else {
                    flows.computeIfAbsent(event.flow(), id -> new RoomTraffic(window))
                        .accept(event.bytes(), true, event.at());
                }
                if (window.getLastCueMs() >= 0) cues.add(window.getLastCueMs());
            }
            long sleep = watch.delayMs(time, window.getLastCueMs());
            if (sleep > 0) {
                time += sleep;
                continue;
            }
            starts.add(time);
            time += captureMs;
            // Isolate the network trigger. A real recognized frame would keep
            // the faster cadence active even without additional packets.
            watch.finished(time, false);
        }
        for (long join : joins) {
            totals.joins++;
            if (!cues.subSet(join - 16_000, true, join, true).isEmpty()) totals.recent++;
            if (!starts.subSet(join - 2_000, true, join, true).isEmpty()) totals.before++;
            if (!starts.subSet(join, true, join + 1_000, false).isEmpty()) totals.withinSecond++;
            if (!starts.subSet(join, true, join + 2_000, false).isEmpty()) totals.after++;
        }
    }

    public static void main(String[] args) throws Exception {
        int ms = Integer.parseInt(args[0]);
        if (ms < 1 || ms > 10_000) throw new IllegalArgumentException("Expected capture duration in ms");
        var totals = new Totals();
        var replay = new ReplayRoomTiming();
        var input = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = input.readLine()) != null) {
            if (line.isBlank()) continue;
            String[] f = line.trim().split("\\s+");
            switch (f[0]) {
                case "s" -> {
                    replay.run(ms, totals);
                    replay = new ReplayRoomTiming();
                }
                case "h" -> replay.events.add(new Event(Long.parseLong(f[1]), -1, 0));
                case "t" -> replay.events.add(new Event(Long.parseLong(f[1]),
                    Integer.parseInt(f[2]), Integer.parseInt(f[3])));
                case "j" -> replay.joins.add(Long.parseLong(f[1]));
                default -> throw new IllegalArgumentException("Unknown event type");
            }
        }
        replay.run(ms, totals);
        System.out.printf("captureMs=%d sessions=%d joins=%d recentCue=%d before2s=%d after1s=%d after2s=%d%n",
            ms, totals.sessions, totals.joins, totals.recent, totals.before, totals.withinSecond, totals.after);
    }
}
