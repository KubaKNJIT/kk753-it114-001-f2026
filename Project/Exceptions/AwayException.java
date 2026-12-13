package Project.Exceptions;

// kk753 12/13/2026 - reports a pick from a player who is marked away
/** Reports a pick from a player who is marked away. */
public final class AwayException extends IT114CustomException {
    /** Create the client-facing explanation. */
    public AwayException() {
        super("Return from Away before picking");
    }
}