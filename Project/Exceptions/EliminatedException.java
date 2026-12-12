package Project.Exceptions;

// kk753 12/07/2026 - reports a pick from an eliminated player
/** Reports a pick from an eliminated player. */
public final class EliminatedException extends IT114CustomException {
    /** Create the client-facing explanation. */
    public EliminatedException() {
        super("You are eliminated and cannot pick");
    }
}