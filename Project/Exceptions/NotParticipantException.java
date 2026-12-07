package Project.Exceptions;

// kk753 12/07/2026 - reports a game action from a spectator
/** Reports a game action from a spectator. */
public final class NotParticipantException extends IT114CustomException {
    /** Create the client-facing explanation. */
    public NotParticipantException() {
        super("You are spectating this session");
    }
}