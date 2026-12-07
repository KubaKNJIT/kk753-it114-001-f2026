package Project.Exceptions;

// kk753 12/07/2026 - reports a second pick in the same round
/** Reports a second pick in the same round. */
public final class AlreadySubmittedException extends IT114CustomException {
    /** Create the client-facing explanation. */
    public AlreadySubmittedException() {
        super("You already picked this round");
    }
}