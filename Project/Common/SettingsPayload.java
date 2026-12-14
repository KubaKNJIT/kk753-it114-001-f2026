package Project.Common;

// kk753 12/13/2026 - carries the session settings; the client ID field holds the session creator
/**
 * Carries the session's adjustable settings and, from the server, its creator.
 */
public class SettingsPayload extends Payload {
    private boolean rps5;
    private boolean cooldown;

    /** @return true when RPS-5 (Lizard and Spock from round 3) is on */
    public boolean isRps5() {
        return rps5;
    }

    /** @param rps5 whether RPS-5 is on */
    public void setRps5(boolean rps5) {
        this.rps5 = rps5;
    }

    /** @return true when the repeat-pick cooldown is on */
    public boolean isCooldown() {
        return cooldown;
    }

    /** @param cooldown whether the repeat-pick cooldown is on */
    public void setCooldown(boolean cooldown) {
        this.cooldown = cooldown;
    }

    /** Include both settings when logging this payload. */
    @Override
    public String toString() {
        return super.toString() + String.format(" RPS5: [%s] Cooldown: [%s]", rps5, cooldown);
    }
}