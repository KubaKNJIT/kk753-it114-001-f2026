package Project.Exceptions;

// kk753 12/07/2026 - reports a pick that is not rock, paper or scissors
/** Reports a pick that is not rock, paper or scissors. */
public final class InvalidChoiceException extends IT114CustomException {
    /** Create the client-facing explanation. */
    public InvalidChoiceException() {
        super("Pick r, p or s");
    }
}