package Project.Client.Views;

import Project.Client.Interfaces.IGameFlowEvents;
import Project.Client.Interfaces.IPlayerEvents;
import Project.Common.Phase;
import Project.Common.User;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;

// kk753 12/12/2026 - game screen: a ready card before play, and Rock/Paper/Scissors buttons during play
/** Pick the ready or play controls from the current server phase. */
public final class GameView extends JPanel implements IGameFlowEvents, IPlayerEvents {
    private static final String READY_CARD = "ready";
    private static final String PLAY_CARD = "play";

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
    private final JLabel statusLabel = new JLabel(" ");

    private boolean ready;
    private boolean picked;
    private boolean eliminated;
    // kk753 12/13/2026 - true while this client is marked away
    private boolean away;
    private Phase phase = Phase.INACTIVE;

    // kk753 12/12/2026 - builds both cards; each R/P/S button sends its letter to
    // ClientUI
    /**
     * Build the phase status, ready screen, and pick buttons on the EDT.
     * 
     * @param updateView runs short Swing updates on the EDT
     * @param markReady  action for the Mark Ready button
     * @param pick       action that sends "r", "p" or "s"
     */
    public GameView(Consumer<Runnable> updateView, Runnable markReady, Consumer<String> pick) {
        super(new BorderLayout(6, 6));
        this.updateView = updateView;
        setBorder(BorderFactory.createTitledBorder("Game"));
        JPanel status = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 4));
        status.add(phaseLabel);
        status.add(roundLabel);
        status.add(readyLabel);
        add(status, BorderLayout.NORTH);

        JPanel readyView = new JPanel(new FlowLayout(FlowLayout.LEFT));
        readyView.add(readyButton);
        phaseCards.add(readyView, READY_CARD);

        JPanel playView = new JPanel(new BorderLayout(6, 6));
        JPanel choices = new JPanel(new GridLayout(1, 3, 8, 8));
        choices.setPreferredSize(new java.awt.Dimension(360, 60));
        choices.add(rockButton);
        choices.add(paperButton);
        choices.add(scissorsButton);
        playView.add(choices, BorderLayout.NORTH);
        playView.add(statusLabel, BorderLayout.SOUTH);
        phaseCards.add(playView, PLAY_CARD);
        add(phaseCards, BorderLayout.CENTER);

        readyButton.addActionListener(event -> markReady.run());
        rockButton.addActionListener(event -> pick.accept("r"));
        paperButton.addActionListener(event -> pick.accept("p"));
        scissorsButton.addActionListener(event -> pick.accept("s"));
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
            showRound(0);
        }
        phaseLayout.show(phaseCards, phase == Phase.INACTIVE || phase == Phase.READY ? READY_CARD : PLAY_CARD);
        updateControls();
    }

    /** Show the current round in the game status. */
    private void showRound(int round) {
        roundLabel.setText("Round: " + round);
    }

    // kk753 12/12/2026 - reads this client's ready/picked/eliminated state and
    // shows "X / Y ready"
    /** Update status labels and play controls from the public User copies. */
    private void showPlayers(long clientId, List<User> players) {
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

    // kk753 12/12/2026 - enables buttons from the latest state; the server still
    // validates every request
    /** Enable local controls from the latest event values. */
    private void updateControls() {
        readyButton.setEnabled(!away && !ready && (phase == Phase.INACTIVE || phase == Phase.READY));
        boolean canPick = canPick();
        rockButton.setEnabled(canPick);
        paperButton.setEnabled(canPick);
        scissorsButton.setEnabled(canPick);
        if (phase == Phase.CHOOSING || phase == Phase.EVALUATION) {
            if(away){
                statusLabel.setText("You are away; click Return to play again");
            } else if (!ready) {
                statusLabel.setText("Spectating until the next ready check");
            } else if (eliminated) {
                statusLabel.setText("You are eliminated; watching the rest of the game");
            } else if (picked) {
                statusLabel.setText("Pick locked in; waiting for the round to end");
            } else {
                statusLabel.setText("Choose Rock, Paper or Scissors");
            }
        } else {
            statusLabel.setText(" ");
        }
    }

    /**
     * @return true when this player may pick: choosing phase, participating, not
     *         eliminated, not yet picked
     */
    private boolean canPick() {
        return !away && phase == Phase.CHOOSING && ready && !eliminated && !picked;
    }
}
