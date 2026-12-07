package Project.Server;

import Project.Common.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;

// kk753 12/07/2026 - owns the ready check, participants, phase and deadlines
/**
 * Owns the small ready-check session. All methods run while holding Server's
 * monitor, including timer callbacks, so a request cannot race a deadline.
 */
final class GameServer {
    // kk753 12/07/2026 - session timing, participants, phase and the active
    // deadline
    private static final long READY_MS = 30_000L;
    private static final long SESSION_MS = 8_000L;
    private final Timer timer = new Timer(true);
    private final Map<Long, User> players = new LinkedHashMap<>();
    private Phase phase = Phase.INACTIVE;
    private TimerTask activeDeadline;

    // kk753 12/07/2026 - adds a user to the ready check, opening it if needed
    /**
     * Apply a READY request forwarded by Server. A newcomer during play waits for
     * the next session.
     *
     * @param sender the requesting user
     */
    void handleReady(User sender) {
        if (phase == Phase.IN_PROGRESS) {
            Server.INSTANCE.sendTo(sender.getClientId(),
                    recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID, "Wait for the next ready check"));
            return;
        }
        if (players.containsKey(sender.getClientId())) {
            Server.INSTANCE.sendTo(sender.getClientId(),
                    recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID, "You are already marked ready"));
            return;
        }
        sender.setReady(true);
        players.put(sender.getClientId(), sender);
        if (phase == Phase.INACTIVE) {
            phase = Phase.READY;
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "Ready check started; type /ready within " + ((READY_MS + 999) / 1000) + " seconds"));
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendGamePhase(phase));
            schedule(READY_MS);
        }
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendReadyStatus(sender.getClientId(), true));
    }

    // kk753 12/07/2026 - lets a participant end the session and clear readiness
    /**
     * Apply a RESET request forwarded by Server; only an active participant may
     * restart readiness.
     *
     * @param sender the requesting user
     */
    void handleReset(User sender) {
        if (!players.containsKey(sender.getClientId())) {
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "Only an active participant can reset"));
            return;
        }
        resetSession("Session reset; type /ready to join again");
    }

    // kk753 12/07/2026 - runs the current phase's deadline, ignoring canceled
    // timers
    /**
     * Advance the current phase when its active deadline fires. A canceled callback
     * can already be waiting for that monitor and must then be ignored.
     *
     * @param fired the TimerTask invoking this callback
     */
    void onTimer(TimerTask fired) {
        if (fired != activeDeadline) {
            return;
        }
        activeDeadline = null;
        switch (phase) {
            case READY:
                onReadyExpire();
                break;
            case IN_PROGRESS:
                onSessionExpire();
                break;
            case INACTIVE:
                break;
        }
    }

    // kk753 12/07/2026 - starts the session with 2+ ready players, otherwise resets
    /** Handle expiration of the ready window after onTimer validates its task. */
    private void onReadyExpire() {
        if (players.size() < 2) {
            resetSession("At least two ready players are needed");
        } else {
            phase = Phase.IN_PROGRESS;
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendGamePhase(phase));
            Server.INSTANCE.sendGameAction(
                    recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID, "Example session started"));
            schedule(SESSION_MS);
        }
    }

    // kk753 12/07/2026 - temporary example ending; replaced by game rounds later
    /**
     * Finish the timed example session when onTimer receives its active deadline.
     */
    private void onSessionExpire() {
        resetSession("Example session finished");
    }

    // kk753 12/07/2026 - removes a departed participant and ends the session if too
    // few remain
    /**
     * Update game state after Server removes a participant; spectator departure has
     * no game effect.
     *
     * @param client the disconnected user
     */
    void onClientLeft(User client) {
        if (players.remove(client.getClientId()) == null) {
            return;
        }
        client.setReady(false);
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendReadyStatus(client.getClientId(), false));
        if (players.isEmpty()) {
            resetSession("Session ended because all players left");
        } else if (phase == Phase.IN_PROGRESS && players.size() < 2) {
            resetSession("Session ended because fewer than two players remain");
        }
    }

    // kk753 12/07/2026 - catches a newly connected client up on the phase and
    // readiness
    /**
     * Replay the current public phase and readiness to a newcomer, including a
     * spectator.
     *
     * @param recipientId the newly registered connection
     */
    void syncTo(long recipientId) {
        Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendGamePhase(phase));
        for (long id : players.keySet()) {
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendReadyStatus(id, true));
        }
    }

    // kk753 12/07/2026 - cancels the deadline, clears participants and broadcasts
    // INACTIVE
    /**
     * Invalidate old deadlines, clear participants, and broadcast the reset state.
     *
     * @param message the reason broadcast to all connected users
     */
    private void resetSession(String message) {
        cancelDeadline();
        for (User user : players.values()) {
            user.setReady(false);
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendReadyStatus(user.getClientId(), false));
        }
        players.clear();
        phase = Phase.INACTIVE;
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendGamePhase(phase));
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID, message));
    }

    // kk753 12/07/2026 - stops the current timer so it can't fire later
    /** Cancel the active deadline before a reset or phase/turn replacement. */
    private void cancelDeadline() {
        if (activeDeadline != null) {
            activeDeadline.cancel();
            activeDeadline = null;
        }
    }

    // kk753 12/07/2026 - schedules the next deadline under the Server lock
    /**
     * Replace the deadline. Its callback holds the same Server lock as client
     * actions
     * and finishes departure cleanup after the game event.
     *
     * @param delayMs milliseconds until the deadline
     */
    private void schedule(long delayMs) {
        cancelDeadline();
        activeDeadline = new TimerTask() {
            @Override
            public void run() {
                synchronized (Server.INSTANCE) {
                    try {
                        onTimer(this);
                    } finally {
                        Server.INSTANCE.processDisconnectedBuffer();
                    }
                }
            }
        };
        timer.schedule(activeDeadline, delayMs);
    }
}