package Project.Common;

/**
 * Identifies the request, response, or event carried by a Payload.
 * Client and ServerThread processPayload() methods use it to choose a handler.
 */
public enum PayloadType {
    MESSAGE,
    REVERSE,
    USERS,
    DISCONNECT,
    CLIENT_CONNECT,
    CLIENT_ID,
    SERVER_JOIN,
    SERVER_LEAVE,
    SERVER_SYNC,
    //kk753, 12/07/2026
    READY,
    RESET,
    PLAYER_READY_STATUS,
    //kk753 12/13/2026
    AWAY,
    PLAYER_AWAY_STATUS,
    // kk753 12/13/2026 - settings change request (client to server) and current
    // settings (server to clients)
    SETTINGS,
    SETTINGS_SYNC,
    GAME_PHASE_SYNC,
    POINTS,
    PICK,
    PICK_CONFIRM,
    PICK_STATUS,
    ROUND_SYNC,
    ELIMINATED,
    //kk753 12/12/2026 - remaining round time for the UI countdown
    TIMER_SYNC
}
