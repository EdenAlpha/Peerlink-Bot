package com.peerlink.test;

import android.os.Debug;
import com.peerlink.app.bot.DecisionCore;
import com.peerlink.app.bot.DecisionCore.Recommendation;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Offline parity check. This program receives no network or game input. */
public final class Replay {
    private static volatile int sink;
    private static int run(DecisionCore core, int[][] rows, int count) {
        int side = -1, digest = 1;
        for (int i = 0; i < count; i++) {
            int[] row = rows[i];
            if (row[1] != side) { side = row[1]; core.reset(); }
            Recommendation r = core.decide(row);
            digest = 31 * digest + r.getReceiver() + Float.floatToIntBits(r.getX())
                + 3 * Float.floatToIntBits(r.getY()) + (r.getSprint() ? 1 : 0)
                + (r.getAction() == null ? 0 : r.getAction().hashCode());
        }
        return digest;
    }
    public static void main(String[] args) throws IOException {
        int[][] rows;
        DecisionCore core = new DecisionCore();
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(new FileInputStream(args[0]))))) {
            int count = input.readInt();
            if (count < 1 || count > 65536) throw new IOException("Invalid size");
            rows = new int[count][56];
            int side = -1;
            for (int i = 0; i < count; i++) {
                int[] row = rows[i];
                for (int j = 0; j < 56; j++) row[j] = input.readInt();
                if (row[1] != side) { side = row[1]; core.reset(); }
                Recommendation r = core.decide(row);
                if (r == null || input.readInt() != Float.floatToRawIntBits(r.getX())
                        || input.readInt() != Float.floatToRawIntBits(r.getY())
                        || input.readBoolean() != r.getSprint() || input.readInt() != r.getReceiver()
                        || !input.readUTF().equals(r.getAction() == null ? "" : r.getAction()))
                    throw new AssertionError("Difference at row " + i);
            }
            if (input.read() != -1) throw new IOException("Unexpected trailing bytes");
        }
        System.out.println("Android API " + android.os.Build.VERSION.SDK_INT
            + "   recommendations matching original " + rows.length + "/" + rows.length);
        int count = Math.min(4096, rows.length);
        sink = run(core, rows, count);
        long[] blocks = new long[7];
        for (int i = 0; i < blocks.length; i++) {
            long before = Debug.threadCpuTimeNanos();
            int sum = run(core, rows, count);
            long after = Debug.threadCpuTimeNanos();
            if (sum != sink || before < 0 || after <= before) throw new AssertionError();
            blocks[i] = after - before;
        }
        System.out.println("Thread CPU ns per " + count + " decisions " + Arrays.toString(blocks));
        Arrays.sort(blocks);
        System.out.println("Median ns/decision " + blocks[3]/(double)count + "  digest " + sink);
    }
}
