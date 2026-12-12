package Project.Exceptions;

// kk753 12/07/2026 - reports a pick received outside the choosing phase
/** Reports a pick received outside the choosing phase. */
public final class SessionNotInProgressException extends IT114CustomException {
    /** Create the client-facing explanation. */
    public SessionNotInProgressException() {
        super("Picks are only accepted while players are choosing");
    }
}
