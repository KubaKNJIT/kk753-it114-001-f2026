package Project.Server;

import Project.Common.*;
import Project.Exceptions.IT114CustomException;
import Project.Exceptions.SessionNotInProgressException;
import Project.Exceptions.NotParticipantException;
import Project.Exceptions.AlreadySubmittedException;
import Project.Exceptions.EliminatedException;
import Project.Exceptions.InvalidChoiceException;
import Project.Exceptions.AwayException;
import Project.Exceptions.ChoiceUnavailableException;
import Project.Exceptions.ChoiceUnavailableException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;

// kk753 12/07/2026 - owns the Rock Paper Scissors session: ready check, rounds, battles, scores and eliminations
/**
 * Owns the Rock Paper Scissors session. All methods run while holding Server's
 * monitor, including timer callbacks, so a request cannot race a deadline.
 */
final class GameServer {
    // kk753 12/07/2026 - ready window and round length, participants, phase,
    // deadline and round number
    private static final long READY_MS = 30_000L;
    private static final long ROUND_MS = 20_000L;
    private final Timer timer = new Timer(true);
    private final Map<Long, User> players = new LinkedHashMap<>();
    private Phase phase = Phase.INACTIVE;
    private TimerTask activeDeadline;
    private int roundNumber;
    // kk753 12/12/2026 - when the current deadline ends (0 = no deadline), for the
    // UI countdown
    private long deadlineAtMillis;
    // kk753 12/13/2026 - session creator (first /ready) and the settings only they
    // can change
    private static final int RPS5_FROM_ROUND = 3;
    private long creatorId = Constants.DEFAULT_CLIENT_ID;
    private boolean rps5Enabled;
    private boolean cooldownEnabled;

    // kk753 12/07/2026 - validation checks; each throws an exception whose message
    // goes to the sender
    /**
     * Reject picks outside the choosing phase.
     * 
     * @throws SessionNotInProgressException when players are not choosing
     */
    private void checkChoosing() throws SessionNotInProgressException {
        if (phase != Phase.CHOOSING) {
            throw new SessionNotInProgressException();
        }
    }

    /**
     * Reject spectators so only players from the current ready check can pick.
     * 
     * @param sender the requesting user
     * @throws NotParticipantException when the user is a spectator
     */
    private void checkIsParticipant(User sender) throws NotParticipantException {
        if (!players.containsKey(sender.getClientId())) {
            throw new NotParticipantException();
        }
    }

    /**
     * Reject eliminated players; they keep watching but cannot pick.
     * 
     * @param sender the requesting player
     * @throws EliminatedException when the player is eliminated
     */
    private void checkNotEliminated(User sender) throws EliminatedException {
        if (sender.isEliminated()) {
            throw new EliminatedException();
        }
    }

    /**
     * Reject a second pick in the same round.
     * 
     * @param sender the requesting player
     * @throws AlreadySubmittedException when the player already picked
     */
    private void checkNotSubmitted(User sender) throws AlreadySubmittedException {
        if (sender.isSubmitted()) {
            throw new AlreadySubmittedException();
        }
    }

    /**
     * Reject anything other than r, p or s.
     * 
     * @param choice the normalized pick
     * @throws InvalidChoiceException when the pick is not r, p or s
     */
        // kk753 12/13/2026 - also applies the session settings: Lizard/Spock only with RPS-5 from round 3,
    // and the cooldown blocks repeating last round's pick
    private void checkChoice(User sender, String choice) throws InvalidChoiceException, ChoiceUnavailableException {
        boolean classic = "r".equals(choice) || "p".equals(choice) || "s".equals(choice);
        boolean extra = "l".equals(choice) || "k".equals(choice);
        if (!classic && !extra) {
            throw new InvalidChoiceException();
        }
        if (extra && !rps5Enabled) {
            throw new ChoiceUnavailableException("RPS-5 is off this session; pick r, p or s");
        }
        if (extra && roundNumber < RPS5_FROM_ROUND) {
            throw new ChoiceUnavailableException("Lizard and Spock unlock in round " + RPS5_FROM_ROUND);
        }
        if (cooldownEnabled && choice.equals(sender.getLastChoice())) {
            throw new ChoiceUnavailableException("Cooldown is on: you picked " + name(choice) + " last round");
        }
    }

    // kk753 12/13/2026 - away players keep their place but cannot pick until they
    // return
    /**
     * Reject picks from a player who is marked away.
     * 
     * @param sender the requesting player
     * @throws AwayException when the player is away
     */
    private void checkNotAway(User sender) throws AwayException {
        if (sender.isAway()) {
            throw new AwayException();
        }
    }

    // kk753 12/07/2026 - adds a user to the ready check, opening it if needed
    /**
     * Apply a READY request forwarded by Server. A newcomer during play waits for
     * the next session.
     *
     * @param sender the requesting user
     */
    void handleReady(User sender) {
        // kk753 12/13/2026 - an away user must return before readying up
        if (sender.isAway()) {
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "Return from Away before marking ready"));
            return;
        }
        //the rest of handleReady stays the same
        if (isSessionActive()) {
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "A game is in progress; wait for the next ready check"));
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
            // kk753 12/13/2026 - the first /ready opens the check and makes this user the
            // session creator
            creatorId = sender.getClientId();
            rps5Enabled = false;
            cooldownEnabled = false;
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    sender.getDisplayName() + " started the ready check and is the session creator"));
            broadcastSettings();
            phase = Phase.READY;
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "Ready check started; type /ready within " + ((READY_MS + 999) / 1000) + " seconds"));
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendGamePhase(phase));
            schedule(READY_MS);
        }
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendReadyStatus(sender.getClientId(), true));
    }

    // kk753 12/13/2026 - saves the away flag, tells everyone, and applies the Rock
    // Paper Scissors away rules
    /**
     * Broadcast accepted presence and update eligibility for this connected user.
     * During a ready check, going away withdraws readiness. During a round, an away
     * player
     * stays in the session but is skipped: no missed-pick penalty and no battles
     * that round.
     *
     * @param sender the user belonging to the requesting connection
     * @param away   true to step away, false to return
     */
    void handleAway(User sender, boolean away) {
        if (sender.isAway() == away) {
            return;
        }
        long id = sender.getClientId();
        sender.setAway(away);
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendAwayStatus(id, away));
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                sender.getDisplayName() + (away ? " is away" : " is back")));
        if (phase == Phase.READY && away && players.remove(id) != null) {
            sender.setReady(false);
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendReadyStatus(id, false));
            reassignCreatorIfNeeded();
        }
        if (phase == Phase.CHOOSING && away && players.containsKey(id) && allPicked()) {
            onRoundEnd();
        }
    }

    // kk753 12/07/2026 - lets a participant end the session and clear readiness
    /**
     * Apply a RESET request forwarded by Server; only a participant may restart
     * readiness.
     *
     * @param sender the requesting user
     */
    void handleReset(User sender) {
        // kk753 12/13/2026 - an away player cannot reset either
        if (sender.isAway() || !players.containsKey(sender.getClientId())) {
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "Only an active participant can reset"));
            return;
        }
        resetSession("Session reset; type /ready to join again");
    }


    // kk753 12/13/2026 - only the session creator may change settings, and only
    // during the ready check
    /**
     * Apply a settings request forwarded by Server after checking the sender is the
     * creator.
     * 
     * @param sender   the requesting user
     * @param rps5     requested RPS-5 value
     * @param cooldown requested cooldown value
     */
    void handleSettings(User sender, boolean rps5, boolean cooldown) {
        if (phase != Phase.READY) {
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "Settings can only change during the ready check"));
            return;
        }
        if (sender.getClientId() != creatorId) {
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "Only the session creator can change settings"));
            return;
        }
        rps5Enabled = rps5;
        cooldownEnabled = cooldown;
        broadcastSettings();
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                "Settings: RPS-5 " + (rps5 ? "on (Lizard and Spock from round " + RPS5_FROM_ROUND + ")" : "off")
                        + ", cooldown " + (cooldown ? "on" : "off")));
    }

    // kk753 12/13/2026 - sends every client the current creator and settings
    /** Broadcast the session creator and settings to all connected clients. */
    private void broadcastSettings() {
        long creator = creatorId;
        boolean rps5 = rps5Enabled;
        boolean cooldown = cooldownEnabled;
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendSettings(creator, rps5, cooldown));
    }

    // kk753 12/13/2026 - if the creator leaves or goes away during the ready check,
    // the next ready player takes over
    /**
     * Hand the creator role to the next ready player when the creator is no longer
     * in the group.
     */
    private void reassignCreatorIfNeeded() {
        if (players.containsKey(creatorId) || players.isEmpty()) {
            return;
        }
        User next = players.values().iterator().next();
        creatorId = next.getClientId();
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                next.getDisplayName() + " is now the session creator"));
        broadcastSettings();
    }

    // kk753 12/07/2026 - validates and records a pick, confirms it privately,
    // announces it publicly
    /**
     * Handle a /pick forwarded by Server. All checks run before anything is
     * recorded;
     * a failed check sends its reason only to the sender.
     *
     * @param sender the user who entered /pick
     * @param choice the requested pick
     */
    void handlePick(User sender, String choice) {
        try {
            String normalized = choice == null ? "" : choice.trim().toLowerCase();
            checkChoosing();
            checkIsParticipant(sender);
            checkNotEliminated(sender);
            checkNotAway(sender);
            checkNotSubmitted(sender);
            checkChoice(sender, normalized);

            sender.setChoice(normalized);
            sender.setSubmitted(true);
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendPickConfirmation(normalized));
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendPickStatus(sender.getClientId(), true));
            if (allPicked()) {
                onRoundEnd();
            }
        } catch (IT114CustomException exception) {
            Server.INSTANCE.sendTo(sender.getClientId(), recipient -> recipient.sendMessage(
                    Constants.DEFAULT_CLIENT_ID, exception.getMessage()));
        }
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
        // kk753 12/12/2026 - also clears the stored deadline
        cancelDeadline();
        switch (phase) {
            case READY:
                onReadyExpire();
                break;
            case CHOOSING:
                onRoundEnd();
                break;
            default:
                break;
        }
    }

    // kk753 12/07/2026 - starts the game with 2+ ready players, otherwise resets
    /** Handle expiration of the ready window after onTimer validates its task. */
    private void onReadyExpire() {
        if (players.size() < 2) {
            resetSession("At least two ready players are needed");
        } else {
            onSessionStart();
        }
    }

    // kk753 12/07/2026 - zeroes scores and eliminations for the ready players, then
    // opens round 1
    /**
     * Begin the session after readiness closes; clear prior points and open round
     * one.
     */
    private void onSessionStart() {
        roundNumber = 0;
        for (User player : players.values()) {
            player.setPoints(0);
            player.setEliminated(false);
            player.setLastChoice(null);
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendPoints(player.getClientId(), 0));
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendEliminated(player.getClientId(), false));
        }
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                "Rock Paper Scissors started with " + players.size() + " players"));
        onRoundStart();
    }

    // kk753 12/07/2026 - clears remaining players' picks, enters CHOOSING and
    // starts the round timer
    /** Open a simultaneous round; only remaining players' picks are cleared. */
    private void onRoundStart() {
        roundNumber++;
        for (User player : players.values()) {
            if (!player.isEliminated()) {
                // kk753 12/13/2026 - remember last round's confirmed pick for the cooldown
                player.setLastChoice(player.getChoice());
                player.setSubmitted(false);
                player.setChoice(null);
                Server.INSTANCE.sendGameAction(recipient -> recipient.sendPickStatus(player.getClientId(), false));
            }
        }
        phase = Phase.CHOOSING;
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendGamePhase(phase));
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendRound(roundNumber));
        // kk753 12/13/2026 - from round 3 with RPS-5 on, Lizard and Spock are allowed
        // too
        boolean extras = rps5Enabled && roundNumber >= RPS5_FROM_ROUND;
        if (rps5Enabled && roundNumber == RPS5_FROM_ROUND) {
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "RPS-5 unlocked: Lizard (l) and Spock (k) are now available"));
        }
        String options = extras ? "r, p, s, l or k" : "r, p or s";
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                "Round " + roundNumber + ": type /pick " + options + " within " + ((ROUND_MS + 999) / 1000)
                        + " seconds"));
        schedule(ROUND_MS);
    }

    // kk753 12/07/2026 - eliminates missed picks, runs ring battles from one
    // snapshot, then applies results
    /**
     * Close the round once: eliminate players who missed their pick, evaluate every
     * battle in the ring from the same picks, then apply points and defense losses.
     */
    private void onRoundEnd() {
        if (phase != Phase.CHOOSING) {
            return;
        }
        cancelDeadline();
        phase = Phase.EVALUATION;
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendGamePhase(phase));

        // Players who did not pick are eliminated before battles.
        List<User> battlers = new ArrayList<>();
        for (User player : players.values()) {
            // kk753 12/13/2026 - away players are skipped: no missed-pick penalty and no
            // battles this round
            if (player.isEliminated() || player.isAway()) {
                continue;
            }
            if (!player.isSubmitted()) {
                player.setEliminated(true);
                Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                        player.getDisplayName() + " did not pick and is eliminated"));
                Server.INSTANCE.sendGameAction(recipient -> recipient.sendEliminated(player.getClientId(), true));
            } else {
                battlers.add(player);
            }
        }

        // Each battler attacks the next one in the ring (A-B, B-C, C-A). All results
        // use this
        // round's picks and are applied afterward, so the loop order cannot change any
        // result.
        Map<Long, Integer> earned = new HashMap<>();
        Set<User> defeated = new LinkedHashSet<>();
        if (battlers.size() >= 2) {
            for (int i = 0; i < battlers.size(); i++) {
                User attacker = battlers.get(i);
                User defender = battlers.get((i + 1) % battlers.size());
                int result = compare(attacker.getChoice(), defender.getChoice());
                String outcome;
                if (result > 0) {
                    earned.merge(attacker.getClientId(), 1, Integer::sum);
                    defeated.add(defender);
                    outcome = attacker.getDisplayName() + " wins the attack (+1 point); "
                            + defender.getDisplayName() + " loses on defense and is eliminated";
                } else if (result < 0) {
                    earned.merge(defender.getClientId(), 1, Integer::sum);
                    outcome = defender.getDisplayName() + " wins the defense (+1 point)";
                } else {
                    outcome = "tie, no points";
                }
                String line = "Battle: " + attacker.getDisplayName() + " (" + name(attacker.getChoice()) + ") attacks "
                        + defender.getDisplayName() + " (" + name(defender.getChoice()) + ") -> " + outcome;
                Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID, line));
            }
        }

        // Apply the snapshot results: points first, then defense eliminations.
        for (Map.Entry<Long, Integer> entry : earned.entrySet()) {
            User player = players.get(entry.getKey());
            player.setPoints(player.getPoints() + entry.getValue());
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendPoints(player.getClientId(), player.getPoints()));
        }
        for (User loser : defeated) {
            loser.setEliminated(true);
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendEliminated(loser.getClientId(), true));
        }
        checkSurvivors();
    }

    // kk753 12/07/2026 - one survivor wins, zero is a tie, more than one plays
    // another round
    /** Decide whether the session ends or another round starts. */
    private void checkSurvivors() {
        List<User> survivors = new ArrayList<>();
        for (User player : players.values()) {
            if (!player.isEliminated()) {
                survivors.add(player);
            }
        }
        if (survivors.size() == 1) {
            onSessionEnd(survivors.get(0).getDisplayName() + " wins!");
        } else if (survivors.isEmpty()) {
            onSessionEnd("No survivors; the game is a tie");
        } else {
            onRoundStart();
        }
    }

    // kk753 12/07/2026 - announces the result and a score-sorted final board, then
    // resets to the ready check
    /**
     * Report the result and a final scoreboard sorted by points (ties by ID), then
     * reset.
     * 
     * @param result the winner or tie announcement
     */
    private void onSessionEnd(String result) {
        cancelDeadline();
        List<User> board = new ArrayList<>(players.values());
        board.sort(Comparator.comparingInt(User::getPoints).reversed()
                .thenComparingLong(User::getClientId));
        StringBuilder text = new StringBuilder("Game over: " + result + "\nFinal scoreboard:");
        int place = 1;
        for (User player : board) {
            text.append("\n").append(place++).append(". ").append(player.getDisplayName())
                    .append(" - ").append(player.getPoints()).append(" points")
                    .append(player.isEliminated() ? " (eliminated)" : " (survivor)");
        }
        String finalBoard = text.toString();
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID, finalBoard));
        resetSession("Game reset; type /ready to start a new ready check");
    }

    // kk753 12/07/2026 - removes a departed player; ends or advances the game when
    // needed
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
        client.setSubmitted(false);
        client.setChoice(null);
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendReadyStatus(client.getClientId(), false));
        reassignCreatorIfNeeded();
        if (players.isEmpty()) {
            resetSession("Session ended because all players left");
        } else if (isSessionActive()) {
            long remaining = players.values().stream().filter(player -> !player.isEliminated()).count();
            if (remaining <= 1) {
                checkSurvivors();
            } else if (phase == Phase.CHOOSING && allPicked()) {
                onRoundEnd();
            }
        }
    }

    // kk753 12/07/2026 - catches a newcomer up on public state only; other players'
    // picks stay private
    /**
     * Replay the phase, round, readiness, pick status, points and eliminations to a
     * newcomer.
     *
     * @param recipientId the newly registered connection
     */
    void syncTo(long recipientId) {
        Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendGamePhase(phase));
        // kk753 12/13/2026 - a late joiner also gets the session creator and enabled
        // settings
        long creator = creatorId;
        boolean rps5 = rps5Enabled;
        boolean cooldown = cooldownEnabled;
        Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendSettings(creator, rps5, cooldown));
        if (roundNumber > 0) {
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendRound(roundNumber));
        }
        // kk753 12/12/2026 - a late joiner also gets the time left on the current
        // deadline
        int remaining = remainingMillis();
        if (remaining > 0) {
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendTimerSync(remaining));
        }
        for (User player : players.values()) {
            long id = player.getClientId();
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendReadyStatus(id, true));
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendPickStatus(id, player.isSubmitted()));
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendPoints(id, player.getPoints()));
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendEliminated(id, player.isEliminated()));
        }
        if (isSessionActive()) {
            Server.INSTANCE.sendTo(recipientId, recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    "A game is in progress; you are spectating until the next ready check"));
        }
    }

    // kk753 12/07/2026 - clears picks, scores, eliminations and readiness, then
    // returns to INACTIVE
    /**
     * Invalidate old deadlines, clear all session state and broadcast the reset.
     *
     * @param message the reason broadcast to all connected users
     */
    private void resetSession(String message) {
        cancelDeadline();
        for (User user : players.values()) {
            user.setReady(false);
            user.setSubmitted(false);
            user.setChoice(null);
            user.setLastChoice(null);
            user.setPoints(0);
            user.setEliminated(false);
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendReadyStatus(user.getClientId(), false));
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendPickStatus(user.getClientId(), false));
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendPoints(user.getClientId(), 0));
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendEliminated(user.getClientId(), false));
        }
        players.clear();
        roundNumber = 0;
        // kk753 12/13/2026 - the next ready check picks a new creator with default
        // settings
        creatorId = Constants.DEFAULT_CLIENT_ID;
        rps5Enabled = false;
        cooldownEnabled = false;
        phase = Phase.INACTIVE;
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendGamePhase(phase));
        broadcastSettings();
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID, message));
    }

    // kk753 12/07/2026 - small helpers for rules and display
    /** @return true while a game (choosing or evaluating) is running */
    private boolean isSessionActive() {
        return phase == Phase.CHOOSING || phase == Phase.EVALUATION;
    }

    // kk753 12/13/2026 - a spectator is connected during an active game but is not
    // one of its players
    /**
     * Report whether this user is watching the current game without playing.
     * 
     * @param user a connected user
     * @return true during CHOOSING/EVALUATION for anyone outside the ready group
     */
    boolean isSpectator(User user) {
        return isSessionActive() && !players.containsKey(user.getClientId());
    }

    // kk753 12/13/2026 - announces a newcomer who arrives mid-game in Game Events
    /**
     * Announce a spectator arrival to every client when someone joins an active
     * game.
     * 
     * @param newcomer the user who just connected
     */
    void onSpectatorJoined(User newcomer) {
        if (isSpectator(newcomer)) {
            Server.INSTANCE.sendGameAction(recipient -> recipient.sendMessage(Constants.DEFAULT_CLIENT_ID,
                    newcomer.getDisplayName() + " joined as a spectator"));
        }
    }

    /** @return true when every remaining (non-eliminated) player has picked */
    private boolean allPicked() {
        // kk753 12/13/2026 - away players are left out of the "everyone picked" check
        List<User> remaining = players.values().stream()
                .filter(player -> !player.isEliminated() && !player.isAway()).toList();
        return !remaining.isEmpty() && remaining.stream().allMatch(User::isSubmitted);
    }

    /**
     * Compare two picks: rock beats scissors, scissors beats paper, paper beats
     * rock.
     * 
     * @return 1 if the first pick wins, -1 if it loses, 0 for a tie
     */
    // kk753 12/13/2026 - RPS-5 rules: each pick beats two others and loses to two
    private int compare(String first, String second) {
        if (first.equals(second)) {
            return 0;
        }
        return beats(first, second) ? 1 : -1;
    }

    /**
     * Rock crushes scissors and lizard; paper covers rock and disproves Spock;
     * scissors cut paper
     * and decapitate lizard; lizard eats paper and poisons Spock; Spock smashes
     * scissors and vaporizes rock.
     * 
     * @return true when the first pick beats the second
     */
    private boolean beats(String first, String second) {
        switch (first) {
            case "r":
                return "s".equals(second) || "l".equals(second);
            case "p":
                return "r".equals(second) || "k".equals(second);
            case "s":
                return "p".equals(second) || "l".equals(second);
            case "l":
                return "p".equals(second) || "k".equals(second);
            default:
                return "s".equals(second) || "r".equals(second);
        }
    }

    /** @return the full name of a pick for announcements */
    private String name(String choice) {
        switch (choice) {
            case "r":
                return "rock";
            case "p":
                return "paper";
            case "s":
                return "scissors";
            case "l":
                return "lizard";
            default:
                return "Spock";
        }
    }

    // kk753 12/07/2026 - stops the current timer so it can't fire later
    /** Cancel the active deadline before a reset or phase replacement. */
    private void cancelDeadline() {
        // kk753 12/12/2026 - no deadline means no countdown
        deadlineAtMillis = 0;
        if (activeDeadline != null) {
            activeDeadline.cancel();
            activeDeadline = null;
        }
    }

    // kk753 12/12/2026 - time left on the current deadline, for late joiners'
    // countdown
    /**
     * Return a bounded approximate countdown for a newcomer; expiry stays
     * server-owned.
     * 
     * @return remaining milliseconds, or zero without a deadline
     */
    private int remainingMillis() {
        if (deadlineAtMillis == 0) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE,
                Math.max(0, deadlineAtMillis - System.currentTimeMillis()));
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
        // kk753 12/12/2026 - remember the deadline and send every client the countdown
        deadlineAtMillis = System.currentTimeMillis() + delayMs;
        Server.INSTANCE.sendGameAction(recipient -> recipient.sendTimerSync((int) Math.min(Integer.MAX_VALUE, delayMs)));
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