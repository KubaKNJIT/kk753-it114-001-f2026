package Project.Client.Interfaces;

// kk753 12/12/2026 - chat and game event messages
/** Messages delivered to the chat and game events views. */
public interface IMessageEvents extends IClientEvents {
    /**
     * Deliver text to the chat transcript when showInChat is true, or to game
     * events otherwise.
     */
    void onMessage(String message, boolean showInChat);
}
