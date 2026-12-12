package Project.Common;

// kk753 12/07/2026 - carries one player's score total from the server
/** Carries one participant's authoritative point total. */
public class PointsPayload extends Payload {
    private int points;

    /**
     * Read the point total received from the server.
     * 
     * @return the participant's current points
     */
    public int getPoints() {
        return points;
    }

    /**
     * Set the point total before the server sends this payload.
     * 
     * @param points the participant's current points
     */
    public void setPoints(int points) {
        this.points = points;
    }

    /** Include the point total when logging this payload. */
    @Override
    public String toString() {
        return super.toString() + String.format(" Points: [%s]", getPoints());
    }
}