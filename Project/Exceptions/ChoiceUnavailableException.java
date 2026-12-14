package Project.Exceptions;

// kk753 12/13/2026 - a valid pick that a session setting does not allow right now (RPS-5 locked or cooldown)
/** Reports a pick that the current session settings do not allow yet. */
public final class ChoiceUnavailableException extends IT114CustomException {
    /**
     * Create the client-facing explanation.
     * 
     * @param reason why this pick is not allowed right now
     */
    public ChoiceUnavailableException(String reason) {
        super(reason);
    }
}
