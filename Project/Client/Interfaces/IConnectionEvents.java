package Project.Client.Interfaces;

// kk753 12/12/2026 - connect/disconnect callback for the window
/** Connection events used by the window to set its title and choose a screen. */
public interface IConnectionEvents extends IClientEvents {
    /** Report the accepted name on connection, or an empty name on disconnect. */
    void onConnectionChanged(boolean connected, String clientName);
}
