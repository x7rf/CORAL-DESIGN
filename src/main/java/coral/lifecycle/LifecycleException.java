package coral.lifecycle;

/** A lifecycle request that CORAL refuses. Nothing is written when one is thrown. */
public class LifecycleException extends RuntimeException {

    public LifecycleException(String message) {
        super(message);
    }

    /** The change is not in the FR-22 table. */
    public static class IllegalTransition extends LifecycleException {
        public IllegalTransition(CycleStatus from, CycleStatus to, RiskLevel risk) {
            super("Illegal status change " + from + " -> " + to + (risk == null ? "" : " for a " + risk + "-risk patch"));
        }
    }

    /** The cycle already has a final status (Healed, Unresolved or Rolled Back). */
    public static class TerminalCycle extends LifecycleException {
        public TerminalCycle(long cycleId, CycleStatus status) {
            super("Cycle #" + cycleId + " is " + status + ", a final status; it cannot change");
        }
    }

    /** The cycle changed since the caller looked at it (for example, another operator decided first). */
    public static class StaleCycle extends LifecycleException {
        public StaleCycle(long cycleId, CycleStatus expected, CycleStatus actual) {
            super("Cycle #" + cycleId + " is " + actual + ", not " + expected);
        }
    }

    public static class CycleNotFound extends LifecycleException {
        public CycleNotFound(long cycleId) {
            super("Cycle #" + cycleId + " does not exist");
        }
    }

    /** The request is well-formed but the cycle is not in a state where it makes sense. */
    public static class Refused extends LifecycleException {
        public Refused(String message) {
            super(message);
        }
    }
}
