package Project.Client;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Scanner;

import Project.Common.Constants;
import Project.Common.LoggerUtil;
import Project.Common.Payload;
import Project.Common.ConnectionPayload;
import Project.Common.PayloadType;
import Project.Common.User;
import Project.Common.UserListPayload;
import Project.Common.TextFX;
import Project.Common.Phase;
// kk753 12/12/2026 - UI event interfaces and helpers for notifying registered views
import Project.Client.Interfaces.IClientEvents;
import Project.Client.Interfaces.IConnectionEvents;
import Project.Client.Interfaces.IMessageEvents;
import Project.Client.Interfaces.IPlayerEvents;
import Project.Client.Interfaces.IGameFlowEvents;
import Project.Client.Interfaces.IGameSettingsEvents;
import Project.Client.Interfaces.IGameTimerEvents;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import Project.Common.BoolPayload;
import Project.Common.PointsPayload;
import Project.Common.SettingsPayload;

/**
 * Terminal input stays on the main thread; one background thread receives
 * messages.
 */
public enum Client {
    INSTANCE;

    static {
        LoggerUtil.LoggerConfig config = new LoggerUtil.LoggerConfig();
        config.setFileSizeLimit(2048 * 1024);
        config.setFileCount(1);
        config.setLogLocation("client.log");
        LoggerUtil.INSTANCE.setConfig(config);
    }

    private volatile Socket server;
    private ObjectOutputStream out;
    private boolean isRunning = true;
    private String clientName;
    // kk753 12/12/2026 - last round number received, used to clear picks when a new
    // round starts
    private int roundNumber;
    // kk753 12/13/2026 - latest phase from the server, used to mark spectators in
    // the roster
    private Phase currentPhase = Phase.INACTIVE;
    // kk753 12/13/2026 - last settings received from the server
    private volatile boolean rps5Enabled;
    private volatile boolean cooldownEnabled;
    private long clientId = Constants.DEFAULT_CLIENT_ID;
    private final java.util.concurrent.ConcurrentHashMap<Long, User> knownUsers = new java.util.concurrent.ConcurrentHashMap<>();
    // kk753 12/12/2026 - views registered by the Swing UI; CopyOnWriteArrayList is
    // safe to loop while views are added or removed
    private final CopyOnWriteArrayList<IClientEvents> listeners = new CopyOnWriteArrayList<>();

    private enum Command {
        USERS("/users"), REVERSE("/reverse"), SET_NAME("/name"), CONNECT("/connect"), DISCONNECT("/disconnect"),
        QUIT("/quit"),
        // kk753 12/07/2026 - ready check
        READY("/ready"),
        RESET("/reset"),
        PICK("/pick"),
        // kk753 12/13/2026 - terminal versions of the Mark Away / Return button
        AWAY("/away"), BACK("/back"),
        // kk753 12/13/2026 - terminal versions of the creator's settings checkboxes
        RPS5("/rps5"), COOLDOWN("/cooldown");


        private final String trigger;

        /** Store the slash command spelling without changing argument text. */
        Command(String trigger) {
            this.trigger = trigger;
        }

        /** Match a command token without requiring a particular letter case. */
        static Command fromText(String token) {
            for (Command command : values()) {
                if (command.trigger.equalsIgnoreCase(token)) {
                    return command;
                }
            }
            return null;
        }
    }

    /** Check whether the current socket and output stream are available. */
    public synchronized boolean isConnected() {
        return server != null && !server.isClosed() && out != null;
    }

    // kk753 12/12/2026 - lets the Swing UI connect with a name, host and port using
    // the same socket code as the terminal
    /**
     * Use the terminal socket path for a Swing connection after validating its
     * endpoint.
     * 
     * @param name chosen player name
     * @param host server hostname
     * @param port server port
     * @return true when the local connection request was sent
     * @throws IOException if the connection cannot be opened or the name cannot be
     *                     sent
     */
    public synchronized boolean connectToServer(String name, String host, int port) throws IOException {
        if (isConnected() || name == null || name.isBlank()
                || host == null || host.isBlank() || port < Constants.MIN_PORT || port > Constants.MAX_PORT) {
            return false;
        }
        clientName = name.trim();
        if (!connect(host.trim(), port)) {
            return false;
        }
        try {
            sendConnectionName();
            return true;
        } catch (IOException e) {
            closeServerConnection(server);
            throw e;
        }
    }

    // kk753 12/12/2026 - closes this client's socket when the window closes
    /** Close only this client's current socket; Server observes its departure. */
    public synchronized void disconnectClient() {
        closeServerConnection(server);
    }

    // kk753 12/12/2026 - Observer pattern: views register to receive events
    /**
     * Register a view before connecting so it receives the server's events as they
     * arrive.
     * 
     * @param listener subscriber whose callbacks should return quickly
     */
    public void registerCallback(IClientEvents listener) {
        listeners.addIfAbsent(Objects.requireNonNull(listener));
    }

    /**
     * Remove this subscriber without closing the connection.
     * 
     * @param listener subscriber to remove
     * @return whether the subscriber was registered
     */
    public boolean unregisterCallback(IClientEvents listener) {
        return listeners.remove(listener);
    }

    /**
     * Capture the socket this window observed so a deferred close cannot affect a
     * newer socket.
     * 
     * @param listener window being closed
     * @param views    event subscribers owned by that window
     * @return cleanup for that socket, or a no-op if already detached
     */
    synchronized Runnable unregisterForClose(IClientEvents listener, IClientEvents... views) {
        for (IClientEvents view : views) {
            unregisterCallback(view);
        }
        if (!unregisterCallback(listener)) {
            return () -> {
            };
        }
        Socket connection = server;
        return () -> closeServerConnection(connection);
    }

    // kk753 12/12/2026 - copies the roster for the views, sorted by points (highest
    // first), ties by ID
    /**
     * Copy the public roster before Swing queues its update on the EDT.
     * 
     * @return detached users sorted by points, then client ID
     */
    private List<User> playerRows() {
        return knownUsers.values().stream()
                .sorted(Comparator.comparingInt(User::getPoints).reversed()
                        .thenComparingLong(User::getClientId))
                .map(user -> {
                    User copy = new User(user.getClientId(), user.getClientName());
                    copy.setReady(user.isReady());
                    // kk753 12/13/2026 - views also need the away flag
                    copy.setAway(user.isAway());
                    // kk753 12/13/2026 - during a running game, anyone not in the ready group is
                    // spectating
                    copy.setSpectator((currentPhase == Phase.CHOOSING || currentPhase == Phase.EVALUATION)
                            && !user.isReady());
                    copy.setSubmitted(user.isSubmitted());
                    copy.setEliminated(user.isEliminated());
                    copy.setPoints(user.getPoints());
                    return copy;
                })
                .toList();
    }

    // kk753 12/12/2026 - delivers an event to every registered view that implements
    // its interface
    /**
     * Deliver an event to objects implementing its interface.
     * 
     * @param eventType interface for this event
     * @param callback  method to call on each matching object
     */
    private <T extends IClientEvents> void passToUICallback(Class<T> eventType, Consumer<T> callback) {
        for (IClientEvents listener : listeners) {
            if (eventType.isInstance(listener)) {
                callback.accept(eventType.cast(listener));
            }
        }
    }

    // kk753 12/12/2026 - sends the views a fresh roster copy
    /** Give the views detached User copies for this roster update. */
    private void emitPlayers() {
        if (!listeners.isEmpty()) {
            List<User> players = playerRows();
            passToUICallback(IPlayerEvents.class, listener -> listener.onPlayersChanged(clientId, players));
        }
    }

    // kk753 12/12/2026 - sends a command reply to the terminal and the Swing chat
    /** Send a local slash command reply to the terminal and Swing chat. */
    private void showCommandReply(String message) {
        LoggerUtil.INSTANCE.info(message);
        passToUICallback(IMessageEvents.class, listener -> listener.onMessage(message, true));
    }

    // kk753 12/12/2026 - now throws the connection error so the UI can show it
    /** Open streams in header-safe order and start a background receiver. */
    private synchronized boolean connect(String host, int port) throws IOException {
        if (isConnected()) {
            showCommandReply("Already connected; use /disconnect first");
            return false;
        }
        Socket candidate = new Socket();
        try {
            candidate.connect(new InetSocketAddress(host, port), Constants.SETUP_TIMEOUT_MS);
            candidate.setSoTimeout(Constants.SETUP_TIMEOUT_MS);
            ObjectOutputStream output = new ObjectOutputStream(candidate.getOutputStream());
            output.flush();
            ObjectInputStream input = new ObjectInputStream(candidate.getInputStream());
            candidate.setSoTimeout(0);
            server = candidate;
            out = output;
            new Thread(() -> listenToServer(candidate, input)).start();
            LoggerUtil.INSTANCE.info("Connection opened");
            return true;
        } catch (IOException e) {
            try {
                candidate.close();
            } catch (IOException closeError) {
                LoggerUtil.INSTANCE.info("Could not close failed connection: " + closeError.getMessage());
            }
            throw e;
        }
    }

    /**
     * Handle a recognized slash command and leave ordinary chat text to the caller.
     */
    private boolean processClientCommand(String text) throws IOException {
        String[] parts = text.strip().split("\\s+", 2);
        Command command = Command.fromText(parts[0]);
        if (command == null) {
            return false;
        }
        String arguments = parts.length == 2 ? parts[1] : "";
        switch (command) {
            // kk753 12/12/2026 - replies now also go to the Swing chat; connection errors
            // are caught here
            case CONNECT:
                if (clientName == null || clientName.isBlank()) {
                    showCommandReply("Set a name with /name <name> before connecting");
                    return true;
                }
                String[] endpoint = arguments.split(":", -1);
                if (endpoint.length != 2 || endpoint[0].isBlank()) {
                    showCommandReply("Use /connect <host>:<port>");
                    return true;
                }
                try {
                    int port = Integer.parseInt(endpoint[1]);
                    if (port < Constants.MIN_PORT || port > Constants.MAX_PORT) {
                        showCommandReply("Port must be between " + Constants.MIN_PORT + " and " + Constants.MAX_PORT);
                    } else if (connect(endpoint[0], port)) {
                        sendConnectionName();
                    }
                } catch (NumberFormatException e) {
                    showCommandReply("Port must be a whole number");
                } catch (IOException e) {
                    showCommandReply("Connection failed: " + e.getMessage());
                    closeServerConnection(server);
                }
                return true;
            case SET_NAME:
                if (isConnected()) {
                    showCommandReply("Disconnect before changing your name");
                } else if (arguments.isBlank()) {
                    showCommandReply("Use /name <name>");
                } else {
                    clientName = arguments;
                    showCommandReply("Name set to " + arguments);
                }
                return true;
            case USERS:
                StringBuilder builder = new StringBuilder("Known clients:\n");
                playerRows().forEach(user -> builder.append(
                        user.getDisplayName() + (user.isReady() ? " [ready]" : " [not ready]")
                                + (user.isSubmitted() ? " [picked]" : " [not picked]")
                                + (user.isEliminated() ? " [eliminated]" : "")
                                + (user.isEliminated() ? " [eliminated]" : "")
                                + (user.isAway() ? " [away]" : "")
                                + (user.isSpectator() ? " [spectator]" : "")
                                + " points: " + user.getPoints() + "\n"));
                showCommandReply(builder.toString());
                return true;
            case READY:
                sendReady();
                return true;
            case RESET:
                sendReset();
                return true;
            case PICK:
                String choice = arguments.trim().toLowerCase();
                // kk753 12/13/2026 - l (lizard) and k (Spock) are sent too; the server decides
                // if they're allowed yet
                if (choice.matches("[rpslk]")) {
                    sendPick(choice);
                } else {
                    showCommandReply("Use /pick r, p, s, l (lizard) or k (Spock)");
                }
                return true;
            // kk753 12/13/2026 - /away and /back send the same request as the roster button
            case AWAY:
                sendAway(true);
                return true;
            case BACK:
                sendAway(false);
                return true;
            // kk753 12/13/2026 - /rps5 on|off and /cooldown on|off keep the other setting
            // as it is
            case RPS5:
            case COOLDOWN:
                String value = arguments.trim().toLowerCase();
                if (!value.equals("on") && !value.equals("off")) {
                    showCommandReply("Use " + command.trigger + " on or " + command.trigger + " off");
                    return true;
                }
                boolean on = value.equals("on");
                sendSettings(command == Command.RPS5 ? on : rps5Enabled,
                        command == Command.COOLDOWN ? on : cooldownEnabled);
                return true;
            case REVERSE:
                sendReverse(arguments);
                return true;
            case DISCONNECT:
                sendDisconnect();
                return true;
            case QUIT:
                isRunning = false;
                closeServerConnection(server);
                return true;
            default:
                return false;
        }
    }

    private void sendConnectionName() throws IOException {
        ConnectionPayload payload = new ConnectionPayload();
        payload.setPayloadType(PayloadType.CLIENT_CONNECT);
        payload.setClientId(clientId);
        payload.setClientName(clientName);
        sendToServer(payload);
    }

    /** Send ordinary chat text to the server. */
    private void sendMessage(String message) throws IOException {
        Payload payload = new Payload();
        payload.setPayloadType(PayloadType.MESSAGE);
        payload.setClientId(clientId);
        payload.setMessage(message);
        sendToServer(payload);
    }

    /** Request server-side text reversal. */
    private void sendReverse(String message) throws IOException {
        Payload payload = new Payload();
        payload.setPayloadType(PayloadType.REVERSE);
        payload.setClientId(clientId);
        payload.setMessage(message);
        sendToServer(payload);
    }

    /**
     * Ask the server to close this connection while keeping keyboard input
     * available.
     */
    private void sendDisconnect() throws IOException {
        Payload payload = new Payload();
        payload.setPayloadType(PayloadType.DISCONNECT);
        payload.setClientId(clientId);
        sendToServer(payload);
    }

    /** Send a simple request with an optional message. */
    private void sendAction(PayloadType type, String message) throws IOException {
        Payload payload = new Payload();
        payload.setPayloadType(type);
        payload.setClientId(clientId);
        payload.setMessage(message);
        sendToServer(payload);
    }

    // kk753 12/07/2026 - asks to join the ready check; only the server confirms it
    /**
     * Send this client's READY intent; only the server confirms readiness.
     * 
     * @throws IOException if the request cannot be written to the server
     */
    public void sendReady() throws IOException {
        sendAction(PayloadType.READY, null);
    }

    // kk753 12/13/2026 - asks the server to mark this user away or back; the server
    // confirms it
    /**
     * Send the value requested from the roster button. The server confirms the
     * change.
     * 
     * @param away true to go away, false to return
     * @throws IOException if the request cannot be written
     */
    public void sendAway(boolean away) throws IOException {
        BoolPayload payload = new BoolPayload();
        payload.setPayloadType(PayloadType.AWAY);
        payload.setValue(away);
        sendToServer(payload);
    }


    // kk753 12/13/2026 - asks to change the session settings; the server only
    // accepts it from the creator
    /**
     * Send the creator's requested settings. The server checks the sender and
     * phase.
     *
     * @param rps5     true to allow Lizard and Spock from round 3
     * @param cooldown true to block repeating last round's pick
     * @throws IOException if the request cannot be written
     */
    public void sendSettings(boolean rps5, boolean cooldown) throws IOException {
        SettingsPayload payload = new SettingsPayload();
        payload.setPayloadType(PayloadType.SETTINGS);
        payload.setRps5(rps5);
        payload.setCooldown(cooldown);
        sendToServer(payload);
    }

    // kk753 12/07/2026 - asks to reset the session; GameServer checks eligibility
    /**
     * Send this client's RESET intent; GameServer checks participant eligibility.
     * 
     * @throws IOException if the request cannot be written to the server
     */
    private void sendReset() throws IOException {
        sendAction(PayloadType.RESET, null);
    }

    // kk753 12/07/2026 - sends a pick; GameServer deicdes whether it is accepted
    /**
     * Send this client's pick; GameServer checks the phase, eligibility and value.
     * 
     * @param payload
     * @throws IOException
     */
    public void sendPick(String choice) throws IOException {
        sendAction(PayloadType.PICK, choice);
    }

    // kk753 12/12/2026 - Swing chat box input goes through the same command parser
    // as the terminal
    /**
     * Process a Swing chat entry through the same parser as terminal input.
     * 
     * @param text chat or slash command
     * @throws IOException when a local write fails
     */
    public void sendChat(String text) throws IOException {
        if (text == null || text.isBlank()) {
            return;
        }
        if (!processClientCommand(text)) {
            sendMessage(text);
        }
    }

    /** Write through the current connection while preventing interleaved sends. */
    private synchronized void sendToServer(Payload payload) throws IOException {
        if (!isConnected()) {
            showCommandReply("Not connected; use /connect <host>:<port>");
            return;
        }
        out.writeObject(payload);
        out.flush();
        out.reset();
    }

    /** Receive data for this socket until it closes or reading fails. */
    private void listenToServer(Socket connection, ObjectInputStream input) {
        try (input) {
            while (!connection.isClosed()) {
                try {
                    Payload payload = (Payload) input.readObject();
                    synchronized (this) {
                        if (server == connection && !connection.isClosed()) {
                            processPayload(payload);
                        }
                    }
                } catch (ClassCastException e) {
                    LoggerUtil.INSTANCE.info("Ignoring an invalid server payload");
                }
            }
        } catch (IOException | ClassNotFoundException e) {
            if (!connection.isClosed()) {
                // System.out.println("Connection ended: " + e.getMessage());
                LoggerUtil.INSTANCE.info("Connection ended: " + e.getMessage());
            }
        } finally {
            // A finished old receiver cannot clear a subsequently opened connection.
            closeServerConnection(connection);
        }
    }

    /**
     * Called by the receive loop for a payload from the current server connection.
     * Dispatches by type; the selected process method displays data or updates
     * state.
     *
     * @param payload the server response or event to process
     * @throws ClassCastException if the type and payload subclass disagree;
     *                            the receive loop catches and reports it
     */
    private void processPayload(Payload payload) {
        // kk753 12/12/2026 - skip logging the repetitive countdown updates
        if (Constants.LOG_PAYLOADS && payload != null
                && payload.getPayloadType() != PayloadType.TIMER_SYNC) {
            LoggerUtil.INSTANCE.info(payload);
        }
        if (payload == null || payload.getPayloadType() == null) {
            LoggerUtil.INSTANCE.info("Ignoring an invalid server payload");
            return;
        }
        switch (payload.getPayloadType()) {
            case USERS:
                processUsers((UserListPayload) payload);
                break;
            case MESSAGE:
                processMessage(payload);
                break;
            case DISCONNECT:
                processDisconnect();
                break;
            case REVERSE:
                processReverse(payload);
                break;
            case SERVER_SYNC:
                processServerSync((UserListPayload) payload);
                break;
            case CLIENT_ID:
                processClientId((ConnectionPayload) payload);
                break;
            case SERVER_JOIN:
                processServerJoin((ConnectionPayload) payload);
                break;
            case SERVER_LEAVE:
                processServerLeave(payload);
                break;
            // kk753 12/07/2026 - game phase and readiness updates
            case GAME_PHASE_SYNC:
                processGamePhase(payload);
                break;
            case PLAYER_READY_STATUS:
                processPlayerReadyStatus((BoolPayload) payload);
                break;
            // kk753 12/13/2026 - accepted away status for a user
            case PLAYER_AWAY_STATUS:
                processPlayerAwayStatus((BoolPayload) payload);
                break;
            // kk753 12/13/2026 - session creator and settings
            case SETTINGS_SYNC:
                processSettings((SettingsPayload) payload);
                break;
            case POINTS:
                processPoints((PointsPayload) payload);
                break;
            case PICK_STATUS:
                processPickStatus((BoolPayload) payload);
                break;
            case PICK_CONFIRM:
                processPickConfirmation(payload);
                break;
            case ROUND_SYNC:
                processRound(payload);
                break;
            case ELIMINATED:
                processEliminated((BoolPayload) payload);
                break;
            // kk753 12/12/2026 - countdown for the UI
            case TIMER_SYNC:
                processTimerSync(payload);
                break;
            default:
                break;
        }
    }

    // kk753 12/07/2026 - shows the phase the server announced
    // kk753 12/12/2026 - INACTIVE clears the finished game; the views are told
    // about every phase
    /**
     * Apply the authoritative phase before notifying views. INACTIVE clears the
     * session.
     *
     * @param payload the public phase update
     */
    private void processGamePhase(Payload payload) {
        Phase phase = Phase.valueOf(payload.getMessage());
        currentPhase = phase;
        if (phase == Phase.INACTIVE) {
            clearSession();
        }
        LoggerUtil.INSTANCE.info("Game phase: " + phase);
        passToUICallback(IGameFlowEvents.class, listener -> listener.onPhaseChanged(phase));
        // kk753 12/13/2026 - refresh the roster on every phase so spectator markers
        // appear and clear
        emitPlayers();
    }

    // kk753 12/12/2026 - clears game data but keeps connected users for chat and
    // the roster
    /**
     * Clear game data while keeping connected users and their identities available
     * for chat.
     */
    private void clearSession() {
        roundNumber = 0;
        for (User user : knownUsers.values()) {
            user.setReady(false);
            user.setSubmitted(false);
            user.setPoints(0);
            user.setEliminated(false);
        }
    }

    // kk753 12/07/2026 - updates a user's readiness in the local list
    /**
     * Apply the server's readiness update to the local User used by /users.
     * 
     * @param payload the participant ID and authoritative readiness value
     */
    private void processPlayerReadyStatus(BoolPayload payload) {
        User user = knownUsers.get(payload.getClientId());
        if (user != null) {
            user.setReady(payload.getValue());
            LoggerUtil.INSTANCE.info(user.getDisplayName()
                    + (user.isReady() ? " ready" : " not ready"));
            emitPlayers();
        }
    }

    // kk753 12/13/2026 - applies a user's away status and refreshes the views
    /**
     * Apply the server's accepted Away status and refresh the views.
     * 
     * @param payload the affected user ID and accepted status
     */
    private void processPlayerAwayStatus(BoolPayload payload) {
        User user = knownUsers.get(payload.getClientId());
        if (user != null) {
            user.setAway(payload.getValue());
            emitPlayers();
        }
    }

    // kk753 12/07/2026 - updates a player's score in the local list
    /**
     * Apply a GameServer-owned score to the local User.
     * 
     * @param payload the player ID and authoritative total
     */
    private void processPoints(PointsPayload payload) {
        User user = knownUsers.get(payload.getClientId());
        if (user != null) {
            user.setPoints(payload.getPoints());
            LoggerUtil.INSTANCE.info(user.getDisplayName() + " points: " + user.getPoints());
            emitPlayers();
        }
    }

    // kk753 12/07/2026 - updates whether a player has picked, without knowing the
    // pick
    /**
     * Apply public pick status to the local User.
     * 
     * @param payload the player ID and whether they picked
     */
    private void processPickStatus(BoolPayload payload) {
        User user = knownUsers.get(payload.getClientId());
        if (user != null) {
            user.setSubmitted(payload.getValue());
            if (user.isSubmitted()) {
                String message = user.getDisplayName() + " has picked";
                LoggerUtil.INSTANCE.info(message);
                passToUICallback(IMessageEvents.class, listener -> listener.onMessage(message, false));
            }
            emitPlayers();
        }
    }

    // kk753 12/07/2026 - shows this client its own confirmed pick
    /**
     * Display only this client's privately confirmed pick.
     * 
     * @param payload the confirmation sent to this client alone
     */
        private void processPickConfirmation(Payload payload) {
        String choice = payload.getMessage();
        // kk753 12/13/2026 - includes the RPS-5 picks and tells the game view which pick was accepted
        String name = switch (choice) {
            case "r" -> "rock";
            case "p" -> "paper";
            case "s" -> "scissors";
            case "l" -> "lizard";
            default -> "Spock";
        };
        LoggerUtil.INSTANCE.info(TextFX.colorize("You picked " + name, TextFX.Color.GREEN));
        passToUICallback(IMessageEvents.class, listener -> listener.onMessage("You picked " + name, false));
        passToUICallback(IGameSettingsEvents.class, listener -> listener.onPickConfirmed(choice));
    }

    // kk753 12/13/2026 - stores the settings and shows the creator in the terminal and the UI
    /**
     * Save and display the session creator and settings sent by the server.
     *
     * @param payload the creator ID and both settings
     */
    private void processSettings(SettingsPayload payload) {
        rps5Enabled = payload.isRps5();
        cooldownEnabled = payload.isCooldown();
        long creatorId = payload.getClientId();
        User creator = knownUsers.get(creatorId);
        String creatorName = creator == null ? "" : creator.getDisplayName();
        if (creator != null) {
            LoggerUtil.INSTANCE.info(TextFX.colorize("Creator: " + creatorName + " | RPS-5: "
                    + (rps5Enabled ? "on" : "off") + " | Cooldown: " + (cooldownEnabled ? "on" : "off"),
                    TextFX.Color.CYAN));
        }
        boolean rps5 = rps5Enabled;
        boolean cooldown = cooldownEnabled;
        passToUICallback(IGameSettingsEvents.class,
                listener -> listener.onSettingsChanged(creatorId, creatorName, rps5, cooldown));
    }

    // kk753 12/07/2026 - shows the current round number
    /**
     * Display the server's round number.
     * 
     * @param payload the current round, carried in the message
     */
    // kk753 12/12/2026 - a new round clears everyone's "picked" flag and tells the
    // views
    private void processRound(Payload payload) {
        int round = Integer.parseInt(payload.getMessage());
        boolean nextRound = roundNumber > 0 && round > roundNumber;
        roundNumber = round;
        if (nextRound) {
            knownUsers.values().forEach(user -> user.setSubmitted(false));
            emitPlayers();
        }
        LoggerUtil.INSTANCE.info("Round " + round);
        passToUICallback(IGameFlowEvents.class, listener -> listener.onRoundChanged(round));
    }

    // kk753 12/12/2026 - passes the server's remaining round time to the countdown
    // view
    /**
     * Store approximate remaining time for display; only the server ends a round.
     * 
     * @param payload remaining milliseconds, carried in the message
     */
    private void processTimerSync(Payload payload) {
        int milliseconds = Math.max(0, Integer.parseInt(payload.getMessage()));
        passToUICallback(IGameTimerEvents.class, listener -> listener.onTimerChanged(milliseconds));
    }

    // kk753 12/07/2026 - updates whether a player is eliminated in the local list
    /**
     * Apply a player's elimination status to the local User.
     * 
     * @param payload the player ID and whether they are eliminated
     */
    private void processEliminated(BoolPayload payload) {
        User user = knownUsers.get(payload.getClientId());
        if (user != null) {
            boolean changed = user.isEliminated() != payload.getValue();
            user.setEliminated(payload.getValue());
            if (changed && user.isEliminated()) {
                LoggerUtil.INSTANCE
                        .info(TextFX.colorize(user.getDisplayName() + " is eliminated", TextFX.Color.YELLOW));
            }
            emitPlayers();
        }
    }

    /** Fill the local list with users who were already connected. */
    private void processServerSync(UserListPayload userList) {
        for (User user : userList.getUsers()) {
            knownUsers.put(user.getClientId(), user);
        }
        emitPlayers();
    }

    /** Save the ID the server gave this client. */
    private void processClientId(ConnectionPayload confirmation) {
        clientId = confirmation.getClientId();
        knownUsers.put(clientId, new User(clientId, confirmation.getClientName()));
        LoggerUtil.INSTANCE.info(TextFX.colorize(
                "Connected as " + confirmation.getClientName() + "#" + clientId, TextFX.Color.GREEN));
        // kk753 12/12/2026 - tells the window the accepted name so it can switch to the
        // game screen
        passToUICallback(IConnectionEvents.class,
                listener -> listener.onConnectionChanged(true, confirmation.getClientName()));
        emitPlayers();
    }

    /** Add a newcomer to the local list. */
    private void processServerJoin(ConnectionPayload connection) {
        User user = new User(connection.getClientId(), connection.getClientName());
        knownUsers.putIfAbsent(user.getClientId(), user);
        // kk753 12/12/2026 - join notice also goes to the Swing chat, and the roster
        // refreshes
        String message = user.getDisplayName() + " joined";
        LoggerUtil.INSTANCE.info(TextFX.colorize(message, TextFX.Color.GREEN));
        passToUICallback(IMessageEvents.class, listener -> listener.onMessage(message, true));
        emitPlayers();
    }

    /** Remove someone who left from the local list. */
    private void processServerLeave(Payload payload) {
        User user = knownUsers.remove(payload.getClientId());
        if (user != null) {
            // kk753 12/12/2026 - leave notice also goes to the Swing chat, and the roster
            // refreshes
            String message = user.getDisplayName() + " left";
            LoggerUtil.INSTANCE.info(TextFX.colorize(message, TextFX.Color.YELLOW));
            passToUICallback(IMessageEvents.class, listener -> listener.onMessage(message, true));
            emitPlayers();
        }
    }

    /**
     * Called by processPayload() for the server's USERS reply.
     * Reads User records and marks the recipient's own entry with "you".
     *
     * @param userList the requested user snapshot and recipient ID
     */
    private void processUsers(UserListPayload userList) {
        LoggerUtil.INSTANCE.info("Connected users:");
        for (User user : userList.getUsers()) {
            String suffix = user.getClientId() == userList.getClientId() ? " (you)" : "";
            // System.out.println(user.getDisplayName() + suffix);
            LoggerUtil.INSTANCE.info(user.getDisplayName() + suffix);
        }
    }

    /**
     * Called by processPayload() for MESSAGE responses.
     * Displays ordinary chat or a server-authored notice; reverse results have
     * their own handler.
     *
     * @param payload the server message containing display text
     */
    // kk753 12/12/2026 - player chat goes to the Chat panel; server notices
    // (battles, rounds, results) go to Game Events
    private void processMessage(Payload payload) {
        String message = payload.getMessage();
        if (message == null) {
            return;
        }
        boolean chat = payload.getClientId() != Constants.DEFAULT_CLIENT_ID;
        LoggerUtil.INSTANCE.info(chat ? message : TextFX.colorize(message, TextFX.Color.CYAN));
        passToUICallback(IMessageEvents.class, listener -> listener.onMessage(message, chat));
    }

    /**
     * Called by processPayload() if the server sends a DISCONNECT response.
     * Closes this connection while leaving keyboard input available for reconnect.
     */
    private void processDisconnect() {
        closeServerConnection(server);
    }

    /** Close this socket and clear shared fields only if it is still current. */
    private synchronized void closeServerConnection(Socket connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (IOException e) {
            // System.out.println("Could not close connection: " + e.getMessage());
            LoggerUtil.INSTANCE.info("Could not close connection: " + e.getMessage());
        }
        if (server == connection) {
            server = null;
            out = null;
            clientId = Constants.DEFAULT_CLIENT_ID;
            knownUsers.clear();
            // kk753 12/12/2026 - forget the old round and tell the window it disconnected
            roundNumber = 0;
            currentPhase = Phase.INACTIVE;
            rps5Enabled = false;
            cooldownEnabled = false;
            passToUICallback(IConnectionEvents.class, listener -> listener.onConnectionChanged(false, ""));
            // System.out.println("Disconnected");
            LoggerUtil.INSTANCE.info(TextFX.colorize("Disconnected", TextFX.Color.YELLOW));
        }
    }

    /**
     * Called by processPayload() to display a REVERSE response in cyan.
     * 
     * @param payload the completed reverse-command result
     */
    private void processReverse(Payload payload) {
        LoggerUtil.INSTANCE.info(TextFX.colorize(payload.getMessage(), TextFX.Color.CYAN));
        // kk753 12/12/2026 - /reverse replies also show in the Swing chat
        String message = payload.getMessage();
        if (message != null) {
            passToUICallback(IMessageEvents.class, listener -> listener.onMessage(message, true));
        }
    }

    /**
     * Read keyboard input until quit or end-of-input, then close the connection.
     */
    public void start() {
        try (Scanner input = new Scanner(System.in)) {
            while (isRunning && input.hasNextLine()) {
                try {
                    String text = input.nextLine();
                    if (!processClientCommand(text)) {
                        sendMessage(text);
                    }
                } catch (IOException e) {
                    // System.out.println("Send failed: " + e.getMessage());
                    LoggerUtil.INSTANCE.info("Send failed: " + e.getMessage());
                    closeServerConnection(server);
                }
            }
        } finally {
            closeServerConnection(server);
        }
    }

    /** Start the course's terminal client. */
    public static void main(String[] args) {
        Client.INSTANCE.start();
    }
}