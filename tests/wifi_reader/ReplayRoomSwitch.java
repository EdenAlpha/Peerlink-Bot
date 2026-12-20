import com.peerlink.app.service.MatchControlChannel.Side;
import com.peerlink.app.service.RoomEvidence;
import com.peerlink.app.service.RoomExchange;
import com.peerlink.app.service.RoomScreen;
import com.peerlink.app.service.RoomScreen.Kind;
import java.util.Random;

/** Synthetic visible screens and deterministic packet loss. No Android device is involved. */
public final class ReplayRoomSwitch {
    private final Random loss = new Random(38372);
    private final int copies;
    private int confirmed;
    private int declined;
    private int pending;

    private ReplayRoomSwitch(int copies) {
        this.copies = copies;
    }

    private static RoomScreen.Reading see(Kind kind, String number, Side row) {
        return new RoomScreen.Reading(new RoomScreen.View(kind, row, null), number);
    }

    private void deliver(RoomExchange receiver, RoomExchange.Message message) {
        for (int n = 0; n < copies; n++) {
            if (loss.nextDouble() < 0.8) receiver.receive(message);
        }
    }

    private void visit(int attempt, boolean mismatched) {
        var a = new RoomEvidence();
        var b = new RoomEvidence();
        String old = "87654321";
        String current = "01234567";
        String other = mismatched ? "12009934" : current;
        a.record(see(Kind.ENTER, old, null), 0);
        for (long t : new long[]{1000, 1800}) {
            a.record(see(Kind.LOBBY, old, null), t);
            b.record(see(Kind.LOBBY, old, null), t);
        }
        if (a.proof(1900).getSignal() != RoomEvidence.Signal.JOIN) throw new AssertionError();
        for (long t : new long[]{2700, 3500}) {
            a.record(see(Kind.WAITING, null, Side.AWAY), t);
            b.record(see(Kind.LOBBY, old, Side.AWAY), t);
        }
        for (int k = 0; k < 3; k++) {
            a.missedFrame();
            b.missedFrame();
        }

        // A was the joiner. B now enters the new room number instead.
        long base = 10000 + loss.nextInt(3600000);
        b.record(see(Kind.ENTER, other, null), base);
        for (long t : new long[]{base + 1500, base + 2700}) {
            a.record(see(Kind.LOBBY, current, null), t);
            b.record(see(Kind.LOBBY, other, null), t);
        }
        var left = new RoomExchange(a.proof(base + 3000), base + 3000, 2L * attempt + 1);
        var right = new RoomExchange(b.proof(base + 3000), base + 3000, 2L * attempt + 2);
        for (int round = 0; round < 8; round++) {
            var x = left.outgoing();
            var y = right.outgoing();
            deliver(right, x);
            deliver(left, y);
        }
        Side l = left.getConfirmed();
        Side r = right.getConfirmed();
        if (mismatched) {
            if (l != null || r != null) throw new AssertionError("Conflicting rooms accepted");
            declined++;
        } else if (l == Side.HOME && r == Side.AWAY) {
            confirmed++;
        } else if (l == Side.AWAY || r == Side.HOME) {
            throw new AssertionError("The old role survived a new room");
        } else {
            pending++;
        }
    }

    public static void main(String[] args) {
        // Three independently delivered copies model the control channel.
        // One effective send models a burst affecting an entire group.
        for (int copies : new int[]{3, 1}) {
            var trial = new ReplayRoomSwitch(copies);
            for (int i = 1; i <= 10000; i++) {
                trial.visit(i, false);
                trial.visit(i, true);
            }
            System.out.printf("copies=%d confirmed=%d declinedConflicts=%d pending=%d%n",
                copies, trial.confirmed, trial.declined, trial.pending);
            if (trial.confirmed < 9900 || trial.declined != 10000) throw new AssertionError();
        }
    }
}
