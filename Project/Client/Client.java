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
import Project.Common.BoolPayload;
import Project.Common.PointsPayload;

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
    private long clientId = Constants.DEFAULT_CLIENT_ID;
    private final java.util.concurrent.ConcurrentHashMap<Long, User> knownUsers = new java.util.concurrent.ConcurrentHashMap<>();

    private enum Command {
        USERS("/users"), REVERSE("/reverse"), SET_NAME("/name"), CONNECT("/connect"), DISCONNECT("/disconnect"),
        QUIT("/quit"),
        //kk753 12/07/2026 - ready check 
        READY("/ready"), 
        RESET("/reset"),
        PICK("/pick");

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

    /** Open streams in header-safe order and start a background receiver. */
    private synchronized boolean connect(String host, int port) {
        if (isConnected()) {
            // System.out.println("Already connected; use /disconnect first");
            LoggerUtil.INSTANCE.info("Already connected; use /disconnect first");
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
            // System.out.println("Connection opened");
            LoggerUtil.INSTANCE.info("Connection opened");
            return true;
        } catch (IOException e) {
            // System.out.println("Connection failed: " + e.getMessage());
            LoggerUtil.INSTANCE.info("Connection failed: " + e.getMessage());
            try {
                candidate.close();
            } catch (IOException closeError) {
                // System.out.println("Could not close failed connection: " +
                // closeError.getMessage());
                LoggerUtil.INSTANCE.info("Could not close failed connection: " + closeError.getMessage());
            }
            return false;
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
            case CONNECT:
                if (clientName == null || clientName.isBlank()) {
                    LoggerUtil.INSTANCE.info("Set a name with /name <name> before connecting");
                    return true;
                }
                String[] endpoint = arguments.split(":", -1);
                if (endpoint.length != 2 || endpoint[0].isBlank()) {
                    LoggerUtil.INSTANCE.info("Use /connect <host>:<port>");
                    return true;
                }
                try {
                    int port = Integer.parseInt(endpoint[1]);
                    if (port < 1 || port > 65535) {
                        LoggerUtil.INSTANCE.info("Port must be between 1 and 65535");
                    } else if (connect(endpoint[0], port)) {
                        sendConnectionName();
                    }
                } catch (NumberFormatException e) {
                    LoggerUtil.INSTANCE.info("Port must be a whole number");
                }
                return true;
            case SET_NAME:
                if (isConnected()) {
                    // System.out.println("Disconnect before changing your name");
                    LoggerUtil.INSTANCE.info("Disconnect before changing your name");
                } else if (arguments.isBlank()) {
                    // System.out.println("Use /name <name>");
                    LoggerUtil.INSTANCE.info("Use /name <name>");
                } else {
                    clientName = arguments;
                    // System.out.println("Name set to " + arguments);
                    LoggerUtil.INSTANCE.info("Name set to " + arguments);
                }
                return true;

            case USERS:
                // kk753 12/07/2026 - one log entry listing each known user and their readiness
                StringBuilder builder = new StringBuilder("Known clients:\n");
                knownUsers.values().forEach(user -> builder.append(
                        user.getDisplayName() + (user.isReady() ? " [ready]" : " [not ready]")
                                + (user.isSubmitted() ? " [picked]" : " [not picked]")
                                + (user.isEliminated() ? " [eliminated]" : "")
                                + " points: " + user.getPoints() + "\n"));
                LoggerUtil.INSTANCE.info(builder.toString());
                return true;
            case READY:
                sendReady();
                return true;
            case RESET:
                sendReset();
                return true;
            case PICK:
                String choice = arguments.trim().toLowerCase();
                if (choice.equals("r") || choice.equals("p") || choice.equals("s")){
                    sendPick(choice);
                } else {
                    LoggerUtil.INSTANCE.info("Use /pick r, p, or s");
                } 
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
    private void sendReady() throws IOException {
        sendAction(PayloadType.READY, null);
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

    //kk753 12/07/2026 - sends a pick; GameServer deicdes whether it is accepted
    /**
     * Send this client's pick; GameServer checks the phase, eligibility and value.
     * @param payload
     * @throws IOException
     */
    private void sendPick(String choice) throws IOException{
        sendAction(PayloadType.PICK, choice);
    }
    /** Write through the current connection while preventing interleaved sends. */
    private synchronized void sendToServer(Payload payload) throws IOException {
        if (!isConnected()) {
            LoggerUtil.INSTANCE.info("Not connected; use /connect <host>:<port>");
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
        if(Constants.LOG_PAYLOADS){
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
                processServerSync((UserListPayload) payload );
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
            default:
                break;
        }
    }

    // kk753 12/07/2026 - shows the phase the server announced
    /**
     * Display the authoritative phase received by processPayload().
     * 
     * @param payload the public phase update
     */
    private void processGamePhase(Payload payload) {
        LoggerUtil.INSTANCE.info("Game phase: " + payload.getMessage());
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
                LoggerUtil.INSTANCE.info(user.getDisplayName() + " has picked");
            }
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
        String name = "r".equals(choice) ? "rock" : "p".equals(choice) ? "paper" : "scissors";
        LoggerUtil.INSTANCE.info(TextFX.colorize("You picked " + name, TextFX.Color.GREEN));
    }

    // kk753 12/07/2026 - shows the current round number
    /**
     * Display the server's round number.
     * 
     * @param payload the current round, carried in the message
     */
    private void processRound(Payload payload) {
        LoggerUtil.INSTANCE.info("Round " + payload.getMessage());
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
        }
    }

    /** Fill the local list with users who were already connected. */
    private void processServerSync(UserListPayload userList) {
        for (User user : userList.getUsers()) {
            knownUsers.put(user.getClientId(), user);
        }
    }

    /** Save the ID the server gave this client. */
    private void processClientId(ConnectionPayload confirmation) {
        clientId = confirmation.getClientId();
        knownUsers.put(clientId, new User(clientId, confirmation.getClientName()));
        LoggerUtil.INSTANCE.info(TextFX.colorize(
                "Connected as " + confirmation.getClientName() + "#" + clientId, TextFX.Color.GREEN));
    }

    /** Add a newcomer to the local list. */
    private void processServerJoin(ConnectionPayload connection) {
        User user = new User(connection.getClientId(), connection.getClientName());
        knownUsers.putIfAbsent(user.getClientId(), user);
        LoggerUtil.INSTANCE.info(TextFX.colorize(user.getDisplayName() + " joined", TextFX.Color.GREEN));
    }

    /** Remove someone who left from the local list. */
    private void processServerLeave(Payload payload) {
        User user = knownUsers.remove(payload.getClientId());
        if (user != null) {
            LoggerUtil.INSTANCE.info(TextFX.colorize(user.getDisplayName() + " left", TextFX.Color.YELLOW));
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
    private void processMessage(Payload payload) {
        String message = payload.getMessage();
        if (payload.getClientId() == Constants.DEFAULT_CLIENT_ID) {
            message = TextFX.colorize(message, TextFX.Color.CYAN);
        }
        LoggerUtil.INSTANCE.info(message);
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