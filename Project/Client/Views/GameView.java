package Project.Client.Views;

import Project.Client.Interfaces.IGameFlowEvents;
import Project.Client.Interfaces.IGameSettingsEvents;
import Project.Client.Interfaces.IPlayerEvents;
import Project.Common.Constants;
import Project.Common.Phase;
import Project.Common.User;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;

// kk753 12/12/2026 - game screen: a ready card before play, and pick buttons during play
// kk753 12/13/2026 - ready card also shows the session creator and the settings only they can change
/** Pick the ready or play controls from the current server phase. */
public final class GameView extends JPanel implements IGameFlowEvents, IPlayerEvents, IGameSettingsEvents {
    private static final String READY_CARD = "ready";
    private static final String PLAY_CARD = "play";
    // kk753 12/13/2026 - matches GameServer.RPS5_FROM_ROUND
    private static final int RPS5_FROM_ROUND = 3;

    private final Consumer<Runnable> updateView;
    private final CardLayout phaseLayout = new CardLayout();
    private final JPanel phaseCards = new JPanel(phaseLayout);
    private final JLabel phaseLabel = new JLabel("Phase: INACTIVE");
    private final JLabel roundLabel = new JLabel("Round: 0");
    private final JLabel readyLabel = new JLabel("0 / 0 ready");
    private final JButton readyButton = new JButton("Mark Ready");
    private final JButton rockButton = new JButton("Rock");
    private final JButton paperButton = new JButton("Paper");
    private final JButton scissorsButton = new JButton("Scissors");
    // kk753 12/13/2026 - RPS-5 extra picks, shown only when the creator turned
    // RPS-5 on
    private final JButton lizardButton = new JButton("Lizard");
    private final JButton spockButton = new JButton("Spock");
    private final JLabel statusLabel = new JLabel(" ");
    // kk753 12/13/2026 - creator name and the two settings checkboxes
    private final JLabel creatorLabel = new JLabel("Creator: none yet (first to Mark Ready)");
    private final JCheckBox rps5Box = new JCheckBox("RPS-5 (Lizard & Spock from round 3)");
    private final JCheckBox cooldownBox = new JCheckBox("Cooldown (no repeat picks)");

    private boolean ready;
    private boolean picked;
    private boolean eliminated;
    // kk753 12/13/2026 - true while this client is marked away
    private boolean away;
    private Phase phase = Phase.INACTIVE;
    // kk753 12/13/2026 - settings state; updatingBoxes stops server updates from
    // re-sending a request
    private long myId = Constants.DEFAULT_CLIENT_ID;
    private long creatorId = Constants.DEFAULT_CLIENT_ID;
    private String creatorName = "";
    private boolean rps5;
    private boolean cooldown;
    private boolean updatingBoxes;
    private int round;
    private String currentPick;
    private String lastPick;

    // kk753 12/12/2026 - builds both cards; each pick button sends its letter to
    // ClientUI
    /**
     * Build the phase status, ready screen, settings and pick buttons on the EDT.
     *
     * @param updateView     runs short Swing updates on the EDT
     * @param markReady      action for the Mark Ready button
     * @param pick           action that sends "r", "p", "s", "l" or "k"
     * @param changeSettings action that sends the creator's RPS-5 and cooldown
     *                       choices
     */
    public GameView(Consumer<Runnable> updateView, Runnable markReady, Consumer<String> pick,
            BiConsumer<Boolean, Boolean> changeSettings) {
        super(new BorderLayout(6, 6));
        this.updateView = updateView;
        setBorder(BorderFactory.createTitledBorder("Game"));
        JPanel status = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 4));
        status.add(phaseLabel);
        status.add(roundLabel);
        status.add(readyLabel);
        add(status, BorderLayout.NORTH);

        // kk753 12/13/2026 - ready card: Mark Ready, then the creator and settings
        JPanel readyView = new JPanel();
        readyView.setLayout(new BoxLayout(readyView, BoxLayout.Y_AXIS));
        JPanel readyRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        readyRow.add(readyButton);
        readyRow.add(creatorLabel);
        JPanel settingsRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        settingsRow.setBorder(BorderFactory.createTitledBorder("Session settings (creator only)"));
        settingsRow.add(rps5Box);
        settingsRow.add(cooldownBox);
        readyView.add(readyRow);
        readyView.add(settingsRow);
        phaseCards.add(readyView, READY_CARD);

        JPanel playView = new JPanel(new BorderLayout(6, 6));
        JPanel choices = new JPanel(new GridLayout(1, 5, 8, 8));
        choices.setPreferredSize(new java.awt.Dimension(520, 60));
        choices.add(rockButton);
        choices.add(paperButton);
        choices.add(scissorsButton);
        choices.add(lizardButton);
        choices.add(spockButton);
        playView.add(choices, BorderLayout.NORTH);
        playView.add(statusLabel, BorderLayout.SOUTH);
        phaseCards.add(playView, PLAY_CARD);
        add(phaseCards, BorderLayout.CENTER);

        readyButton.addActionListener(event -> markReady.run());
        rockButton.addActionListener(event -> pick.accept("r"));
        paperButton.addActionListener(event -> pick.accept("p"));
        scissorsButton.addActionListener(event -> pick.accept("s"));
        lizardButton.addActionListener(event -> pick.accept("l"));
        spockButton.addActionListener(event -> pick.accept("k"));
        // kk753 12/13/2026 - a click sends both values; the boxes only change when the
        // server syncs back
        rps5Box.addActionListener(event -> requestSettings(changeSettings));
        cooldownBox.addActionListener(event -> requestSettings(changeSettings));
        showPhase(Phase.INACTIVE);
    }

    /** Update the game card and controls on the EDT. */
    @Override
    public void onPhaseChanged(Phase phase) {
        updateView.accept(() -> showPhase(phase));
    }

    /** Show the current round on the EDT. */
    @Override
    public void onRoundChanged(int round) {
        updateView.accept(() -> showRound(round));
    }

    /** Refresh the controls using the local player's status. */
    @Override
    public void onPlayersChanged(long clientId, List<User> players) {
        updateView.accept(() -> showPlayers(clientId, players));
    }

    // kk753 12/13/2026 - server-confirmed creator and settings
    /** Show the session creator and settings on the EDT. */
    @Override
    public void onSettingsChanged(long creatorId, String creatorName, boolean rps5, boolean cooldown) {
        updateView.accept(() -> showSettings(creatorId, creatorName, rps5, cooldown));
    }

    // kk753 12/13/2026 - remembers the accepted pick so the cooldown can disable it
    // next round
    /** Save this client's accepted pick on the EDT. */
    @Override
    public void onPickConfirmed(String choice) {
        updateView.accept(() -> currentPick = choice);
    }

    // kk753 12/12/2026 - INACTIVE/READY show the ready card; CHOOSING/EVALUATION
    // show the pick buttons
    /** Display the server phase and clear session widgets when the session ends. */
    public void showPhase(Phase phase) {
        this.phase = phase;
        phaseLabel.setText("Phase: " + phase);
        if (phase == Phase.INACTIVE) {
            ready = false;
            picked = false;
            eliminated = false;
            away = false;
            currentPick = null;
            lastPick = null;
            showRound(0);
        }
        phaseLayout.show(phaseCards, phase == Phase.INACTIVE || phase == Phase.READY ? READY_CARD : PLAY_CARD);
        updateControls();
    }

    // kk753 12/13/2026 - a new round moves this round's pick into lastPick for the
    // cooldown
    /** Show the current round in the game status. */
    private void showRound(int round) {
        if (round > this.round) {
            lastPick = currentPick;
            currentPick = null;
        }
        this.round = round;
        roundLabel.setText("Round: " + round);
        updateControls();
    }

    // kk753 12/12/2026 - reads this client's ready/picked/eliminated state and
    // shows "X / Y ready"
    /** Update status labels and play controls from the public User copies. */
    private void showPlayers(long clientId, List<User> players) {
        myId = clientId;
        ready = false;
        picked = false;
        eliminated = false;
        away = false;
        int readyCount = 0;
        for (User player : players) {
            if (player.isReady()) {
                readyCount++;
            }
            if (player.getClientId() == clientId) {
                ready = player.isReady();
                picked = player.isSubmitted();
                eliminated = player.isEliminated();
                away = player.isAway();
            }
        }
        readyLabel.setText(readyCount + " / " + players.size() + " ready");
        updateControls();
    }

    // kk753 12/13/2026 - stores the server's settings and ticks the boxes without
    // sending anything
    /** Display the creator and settings received from the server. */
    private void showSettings(long creatorId, String creatorName, boolean rps5, boolean cooldown) {
        this.creatorId = creatorId;
        this.creatorName = creatorName;
        this.rps5 = rps5;
        this.cooldown = cooldown;
        updatingBoxes = true;
        rps5Box.setSelected(rps5);
        cooldownBox.setSelected(cooldown);
        updatingBoxes = false;
        updateControls();
    }

    /**
     * Send both checkbox values, then show the server's values until it confirms.
     */
    private void requestSettings(BiConsumer<Boolean, Boolean> changeSettings) {
        if (updatingBoxes) {
            return;
        }
        changeSettings.accept(rps5Box.isSelected(), cooldownBox.isSelected());
        updatingBoxes = true;
        rps5Box.setSelected(rps5);
        cooldownBox.setSelected(cooldown);
        updatingBoxes = false;
    }

    // kk753 12/12/2026 - enables buttons from the latest state; the server still
    // validates every request
    /** Enable local controls from the latest event values. */
    private void updateControls() {
        readyButton.setEnabled(!away && !ready && (phase == Phase.INACTIVE || phase == Phase.READY));
        // kk753 12/13/2026 - shows "Creator: Name#id (you)"; only the creator can edit,
        // only during the ready check
        if (creatorId == Constants.DEFAULT_CLIENT_ID || creatorName.isEmpty()) {
            creatorLabel.setText("Creator: none yet (first to Mark Ready)");
        } else {
            creatorLabel.setText("Creator: " + creatorName + (creatorId == myId ? " (you)" : ""));
        }
        boolean canEdit = phase == Phase.READY && creatorId != Constants.DEFAULT_CLIENT_ID && creatorId == myId;
        rps5Box.setEnabled(canEdit);
        cooldownBox.setEnabled(canEdit);
        boolean canPick = canPick();
        boolean extrasOpen = rps5 && round >= RPS5_FROM_ROUND;
        lizardButton.setVisible(rps5);
        spockButton.setVisible(rps5);
        enablePick(rockButton, "r", canPick);
        enablePick(paperButton, "p", canPick);
        enablePick(scissorsButton, "s", canPick);
        enablePick(lizardButton, "l", canPick && extrasOpen);
        enablePick(spockButton, "k", canPick && extrasOpen);
        if (phase == Phase.CHOOSING || phase == Phase.EVALUATION) {
            if (away) {
                statusLabel.setText("You are away; click Return to play again");
            } else if (!ready) {
                statusLabel.setText("Spectating until the next ready check");
            } else if (eliminated) {
                statusLabel.setText("You are eliminated; watching the rest of the game");
            } else if (picked) {
                statusLabel.setText("Pick locked in; waiting for the round to end");
            } else if (rps5 && !extrasOpen) {
                statusLabel.setText("Choose Rock, Paper or Scissors (Lizard and Spock unlock in round "
                        + RPS5_FROM_ROUND + ")");
            } else {
                statusLabel.setText("Make your pick" + (cooldown && lastPick != null ? " (cooldown: no repeat)" : ""));
            }
        } else {
            statusLabel.setText(" ");
        }
    }

    // kk753 12/13/2026 - with cooldown on, last round's pick stays disabled
    /** Enable one pick button unless the cooldown blocks that pick. */
    private void enablePick(JButton button, String choice, boolean allowed) {
        button.setEnabled(allowed && !(cooldown && choice.equals(lastPick)));
    }

    /**
     * @return true when this player may pick: choosing phase, participating, not
     *         eliminated, not yet picked
     */
    private boolean canPick() {
        return !away && phase == Phase.CHOOSING && ready && !eliminated && !picked;
    }
}