package com.peerlink.app.bot;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Verify CPU switches in our uncompressed Perfetto trace before reporting coverage. */
final class SchedulerTraceSamples {
    private long switches, targetRuns;

    String summary(long tid) {
        return " switches=" + switches + " gameTid=" + tid + " scheduled=" + targetRuns +
                (switches == 0 ? " (Android returned no CPU switches)" :
                        targetRuns == 0 ? " (game thread was not observed running)" : "");
    }

    static SchedulerTraceSamples inspect(InputStream stream, long tid) throws IOException {
        SchedulerTraceSamples result = new SchedulerTraceSamples();
        DataInputStream input = new DataInputStream(new BufferedInputStream(stream));
        byte[] buffer = new byte[8192];
        for (int tag; (tag = input.read()) != -1;) {
            if (tag != 10) throw new IOException("Invalid Perfetto trace packet");
            int length = ProtoFields.packetLength(input);
            if (length > buffer.length) buffer = new byte[length];
            input.readFully(buffer, 0, length);
            ProtoFields packet = new ProtoFields(buffer, 0, length);
            while (packet.next()) {
                if (packet.field == 1 && packet.wire == 2) result.readBundle(packet.message(), tid);
            }
        }
        return result;
    }

    private void readBundle(ProtoFields bundle, long tid) throws IOException {
        while (bundle.next()) {
            if (bundle.wire != 2) continue;
            if (bundle.field == 4) { // FtraceEventBundle.CompactSched.switch_next_pid
                ProtoFields compact = bundle.message();
                while (compact.next()) {
                    if (compact.field != 3) continue;
                    if (compact.wire == 2) {
                        ProtoFields pids = compact.message();
                        while (pids.cursor < pids.end) count(pids.varint(), tid);
                    } else if (compact.wire == 0) count(compact.value, tid);
                }
            } else if (bundle.field == 2) { // FtraceEvent.sched_switch.next_pid
                ProtoFields event = bundle.message();
                while (event.next()) {
                    if (event.field != 4 || event.wire != 2) continue;
                    ProtoFields change = event.message();
                    while (change.next()) {
                        if (change.field == 6 && change.wire == 0) count(change.value, tid);
                    }
                }
            }
        }
    }

    private void count(long nextTid, long tid) {
        switches++;
        if (nextTid == tid) targetRuns++;
    }
}
