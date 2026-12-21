package com.peerlink.test;

import android.os.Debug;
import java.io.*;
import java.util.zip.GZIPInputStream;

/** Interleave the old and new planners on the same thread and the same inputs. */
public final class Paired {
    private static final reference.DecisionCore old = new reference.DecisionCore();
    private static final com.peerlink.app.bot.DecisionCore next = new com.peerlink.app.bot.DecisionCore();
    private static volatile int sink;
    private static int use(int prior, float x, float y, int receiver, boolean sprint, String action) {
        return prior * 31 + Float.floatToIntBits(x) + 3 * Float.floatToIntBits(y) + receiver
                + (sprint ? 1 : 0) + (action == null ? 0 : action.hashCode());
    }
    private static long measure(int[][] rows, int start, int length, boolean candidate) {
        int side = -1, sum = 1;
        long before = Debug.threadCpuTimeNanos();
        for (int i = start; i < start + length; i++) {
            int[] row = rows[i];
            if (candidate) {
                if (row[1] != side) { next.reset(); side = row[1]; }
                com.peerlink.app.bot.DecisionCore.Recommendation r = next.decide(row);
                sum = use(sum, r.getX(), r.getY(), r.getReceiver(), r.getSprint(), r.getAction());
            } else {
                if (row[1] != side) { old.reset(); side = row[1]; }
                reference.DecisionCore.Recommendation r = old.decide(row);
                sum = use(sum, r.getX(), r.getY(), r.getReceiver(), r.getSprint(), r.getAction());
            }
        }
        long delta = Debug.threadCpuTimeNanos() - before;
        if (before < 0 || delta <= 0) throw new AssertionError();
        sink = sum;
        return delta;
    }
    public static void main(String[] args) throws IOException {
        int[][] rows;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(new FileInputStream(args[0]))))) {
            if (in.readInt() != 32768) throw new IOException("Expected 32768 cases");
            rows = new int[32768][56];
            for (int[] row : rows) {
                for (int j = 0; j < row.length; j++) row[j] = in.readInt();
                in.readInt(); in.readInt(); in.readBoolean(); in.readInt(); in.readUTF();
            }
        }
        int n = 2048;
        measure(rows, 0, n, true);
        measure(rows, 0, n, false);
        System.out.println("pair,decisions,first,original_ns,revised_ns");
        for (int i = 0; i < rows.length / n; i++) {
            boolean reverse = i % 2 == 1;
            long a = measure(rows, i*n, n, reverse);
            int expected = sink;
            long b = measure(rows, i*n, n, !reverse);
            if (expected != sink) throw new AssertionError("Output difference in block " + i);
            System.out.println(i + "," + n + "," + (reverse ? "revised" : "original")
                + "," + (reverse ? b : a) + "," + (reverse ? a : b));
        }
    }
}
