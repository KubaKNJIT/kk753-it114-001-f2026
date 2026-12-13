package Project.Common;

/**
 * Ordinary identity data for one connected user.
 * ServerThread holds this record; Server uses it for recipients and user lists.
 * Payloads may carry the record between Client and ServerThread.
 */
public class User implements java.io.Serializable {
    private final long clientId;
    private final String clientName;
    // kk753 12/07/2026
    private volatile boolean ready;
    //kk753 12/13/2026
    private volatile boolean away;
    private volatile int points;
    private volatile boolean submitted;
    private volatile boolean eliminated;
    private transient String choice;

    public User(long clientId, String clientName) {
        this.clientId = clientId;
        this.clientName = clientName;
    }

    public long getClientId() {
        return clientId;
    }

    public String getClientName() {
        return clientName;
    }

    public String getDisplayName() {
        return (clientName == null ? "Client" : clientName) + "#" + clientId;
    }

    // kk753 12/07/2026 - readiness is set by the server; clients keep a copy for
    // display
    /** The server sets this state; clients retain the received copy for display. */
    public boolean isReady() {
        return ready;
    }

    /**
     * Set authoritative readiness on the server or apply its update on a client.
     * 
     * @param ready whether this user joined the ready window
     */
    public void setReady(boolean ready) {
        this.ready = ready;
    }

    // kk753 12/13/2026 - away status accessors
    /** Return whether this connected user has stepped away from play. */
    public boolean isAway() {
        return away;
    }

    /**
     * Store the accepted presence value for this connected user.
     * 
     * @param away true while the user is away
     */
    public void setAway(boolean away) {
        this.away = away;
    }

    // kk753 12/13/2026 - display-only flag the client sets on roster copies;
    // transient, so it is never sent
    private transient boolean spectator;

    /** Return whether this user is watching the current game without playing. */
    public boolean isSpectator() {
        return spectator;
    }

    /**
     * Mark a roster copy as a spectator for display.
     * 
     * @param spectator true while watching an active game without playing
     */
    public void setSpectator(boolean spectator) {
        this.spectator = spectator;
    }


    // kk753 12/13/2026 - server-only: last round's confirmed pick, used by the
    // cooldown; transient, never sent
    private transient String lastChoice;

    /** @return the pick this player confirmed last round, or null */
    public String getLastChoice() {
        return lastChoice;
    }

    /** @param lastChoice the pick confirmed last round, or null to clear it */
    public void setLastChoice(String lastChoice) {
        this.lastChoice = lastChoice;
    }

    // kk753 12/07/2026 - score, pick and elimination accessors
    /**
     * Report the public total calculated by GameServer.
     * 
     * @return this player's current session points
     */
    public int getPoints() {
        return points;
    }

    /**
     * Set GameServer's total on the server or apply a score update on a client.
     * 
     * @param points this player's current session total
     */
    public void setPoints(int points) {
        this.points = points;
    }

    /**
     * Report whether this player picked this round, without revealing the pick.
     * 
     * @return true after a valid pick this round
     */
    public boolean isSubmitted() {
        return submitted;
    }

    /**
     * Record pick completion on the server or apply its update on a client.
     * 
     * @param submitted whether this player picked this round
     */
    public void setSubmitted(boolean submitted) {
        this.submitted = submitted;
    }

    /**
     * Report whether this player is out of the current session.
     * 
     * @return true once eliminated
     */
    public boolean isEliminated() {
        return eliminated;
    }

    /**
     * Set elimination on the server or apply its update on a client.
     * 
     * @param eliminated whether this player is out of the session
     */
    public void setEliminated(boolean eliminated) {
        this.eliminated = eliminated;
    }

    /**
     * Read the server-side pick for battle evaluation.
     * 
     * @return "r", "p" or "s", or null when none is stored
     */
    public String getChoice() {
        return choice;
    }

    /**
     * Called by GameServer to record or clear this round's pick.
     * 
     * @param choice "r", "p" or "s", or null to clear it
     */
    public void setChoice(String choice) {
        this.choice = choice;
    }

    @Override
    public String toString() {
        return getDisplayName();
    }
}
