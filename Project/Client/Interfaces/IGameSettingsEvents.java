package Project.Client.Interfaces;

// kk753 12/13/2026 - session creator, settings and this client's own confirmed pick
/** Session settings updates used by the game view. */
public interface IGameSettingsEvents extends IClientEvents {
    /**
     * Report the session creator and the settings they chose.
     * 
     * @param creatorId   the creator's ID, or DEFAULT_CLIENT_ID when no session is
     *                    open
     * @param creatorName the creator's display name, or an empty string
     * @param rps5        true when Lizard and Spock are allowed from round 3
     * @param cooldown    true when a player cannot repeat last round's pick
     */
    void onSettingsChanged(long creatorId, String creatorName, boolean rps5, boolean cooldown);

    /** Report this client's pick after the server accepted it. */
    default void onPickConfirmed(String choice) {
    }
}