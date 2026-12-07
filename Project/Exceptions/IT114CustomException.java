package Project.Exceptions;

// kk753 12/07/2026 - base type for rejected game actions; its message goes to the sender
/** Base class for expected player-action failures shown to the requesting client. */
public abstract class IT114CustomException extends Exception {
    /**
     * Store the explanation that the action handler will send to its requester.
     * @param message the client-facing failure explanation
     */
    protected IT114CustomException(String message) {
        super(message);
    }
}