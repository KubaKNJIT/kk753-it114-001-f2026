package Project.Server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import Project.Common.Constants;
import Project.Common.LoggerUtil;
import Project.Common.Payload;
import Project.Common.PayloadType;
import Project.Common.User;

/** Accepts connections and selects the recipients of each message. */
public enum Server {
    INSTANCE;

    static {
        LoggerUtil.LoggerConfig config = new LoggerUtil.LoggerConfig();
        config.setFileSizeLimit(2048 * 1024);
        config.setFileCount(1);
        config.setLogLocation("server.log");
        LoggerUtil.INSTANCE.setConfig(config);
    }

    private final ConcurrentHashMap<Long, ServerThread> connectedClients = new ConcurrentHashMap<>();
    private final List<ServerThread> disconnectedBuffer = new ArrayList<>();
    private volatile boolean isRunning = true;
    private volatile ServerSocket listener;
    // kk753 12/07/2026 - the one game session; Server's lock guards all game
    // changes
    private final GameServer gameServer = new GameServer();

    /** Register resource cleanup for JVM shutdown. */
    private Server() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown));
    }

    /** Accept connections and give each socket its own handler thread. */
    private void start(int port) {
        try (ServerSocket serverSocket = new ServerSocket(port)) {
            listener = serverSocket;
            LoggerUtil.INSTANCE.info("Server listening on " + port);
            while (isRunning) {
                Socket client = serverSocket.accept();
                // new ServerThread(client, this, this::onServerThreadInitialized).start();
                new ServerThread(client, this::onServerThreadInitialized).start();
            }
        } catch (IOException e) {
            if (isRunning) {
                // System.out.println("Server error: " + e.getMessage());
                LoggerUtil.INSTANCE.info("Server error: " + e.getMessage());
            }
        } finally {
            shutdown();
        }
    }

    /**
     * Stop acceptance and close current connections without holding the registry
     * lock.
     */
    private void shutdown() {
        isRunning = false;
        try {
            if (listener != null) {
                listener.close();
            }
        } catch (IOException e) {
            // System.out.println("Could not close listener: " + e.getMessage());
            LoggerUtil.INSTANCE.info("Could not close listener: " + e.getMessage());
        }
        // Socket close does not wait for a handler's callback or hold the registry
        // lock.
        for (ServerThread client : connectedClients.values()) {
            client.disconnect();
        }
    }

    /** Register a handler only after its object streams are ready. */
    private synchronized void onServerThreadInitialized(ServerThread client) {
        if (!client.isRunning()) {
            return;
        }
        if (!client.sendClientId()) {
            client.disconnect();
            return;
        }
        if (!syncExistingUsersTo(client) || !client.isRunning()){
            return;
        }

        connectedClients.put(client.getClientId(), client);
        // kk753 12/07/2026 - send the newcomer the current game phase and readiness
        try {
            gameServer.syncTo(client.getClientId());
            // kk753 12/13/2026 - announce a mid-game arrival as a spectator
            gameServer.onSpectatorJoined(client.getUser());
        } finally {
            processDisconnectedBuffer();
        }
        if (connectedClients.get(client.getClientId()) != client || !client.isRunning()) {
            return;
        }
        sendServerJoin(client);
    }

    /** Send the newcomer everyone who is already connected. */
    private boolean syncExistingUsersTo(ServerThread recipient) {
        List<User> users = new ArrayList<>();
        for (ServerThread existing : connectedClients.values()) {
            users.add(existing.getUser());
        }
        if (!recipient.sendServerSync(users)) {
            recipient.disconnect();
            return false;
        }
        return true;
    }

    /** Tell every client, including the newcomer, that this user joined. */
    private void sendServerJoin(ServerThread client) {
        sendOrDisconnect(recipient -> recipient.sendServerJoin(client.getUser()));
    }

    /** Close this connection and queue one leave event on its first removal. */
    private void removeClient(ServerThread client) {
        client.disconnect();
        if (connectedClients.remove(client.getClientId(), client)) {
            disconnectedBuffer.add(client);
        }
    }

    /**
     * Handles an explicit client disconnect request from
     * {@code ServerThread.processDisconnect()}. Uses the same cleanup as a lost
     * connection.
     *
     * @param client the connection that requested disconnection
     */
    protected synchronized void handleDisconnect(ServerThread client) {
        onServerThreadDisconnected(client);
    }

    /**
     * Cleans up after ServerThread reports a closed connection or
     * handleDisconnect()
     * handles a client request. Repeated calls do not produce duplicate leave
     * notices.
     *
     * @param client the connection to remove
     */
    protected synchronized void onServerThreadDisconnected(ServerThread client) {
        removeClient(client);
        processDisconnectedBuffer();
    }

    // kk753 12/07/2026 - forwards a registered client's /ready to GameServer
    /**
     * Forward a registered client's READY request to GameServer under the shared
     * monitor.
     */
    protected synchronized void handleReady(ServerThread sender) {
        if (connectedClients.get(sender.getClientId()) == sender) {
            try {
                gameServer.handleReady(sender.getUser());
            } finally {
                processDisconnectedBuffer();
            }
        }
    }

    // kk753 12/13/2026 - forwards a registered client's away request to GameServer
    /**
     * Forward this registered connection's Away intent under the server lock.
     * 
     * @param sender the requesting connection
     * @param away   the requested participation status
     */
    protected synchronized void handleAway(ServerThread sender, boolean away) {
        if (connectedClients.get(sender.getClientId()) == sender) {
            try {
                gameServer.handleAway(sender.getUser(), away);
            } finally {
                processDisconnectedBuffer();
            }
        }
    }


    // kk753 12/13/2026 - forwards a settings change request to GameServer
    /**
     * Forward this registered connection's settings request under the server lock.
     * 
     * @param sender   the requesting connection
     * @param rps5     requested RPS-5 value
     * @param cooldown requested cooldown value
     */
    protected synchronized void handleSettings(ServerThread sender, boolean rps5, boolean cooldown) {
        if (connectedClients.get(sender.getClientId()) == sender) {
            try {
                gameServer.handleSettings(sender.getUser(), rps5, cooldown);
            } finally {
                processDisconnectedBuffer();
            }
        }
    }

    // kk753 12/07/2026 - forwards a registered client's /reset to GameServer
    /**
     * Forward a registered client's RESET request; GameServer decides eligibility.
     */
    protected synchronized void handleReset(ServerThread sender) {
        if (connectedClients.get(sender.getClientId()) == sender) {
            try {
                gameServer.handleReset(sender.getUser());
            } finally {
                processDisconnectedBuffer();
            }
        }
    }

    // kk753 12/07/2026 - forwards a registered client's /pick to GameServer
    /**
     * Forward a registered client's PICK request; GameServer validates the pick.
     */
    protected synchronized void handlePick(ServerThread sender, String choice) {
        if (connectedClients.get(sender.getClientId()) == sender) {
            try {
                gameServer.handlePick(sender.getUser(), choice);
            } finally {
                processDisconnectedBuffer();
            }
        }
    }

    /**
     * Handles a /users request from ServerThread.processGetUserList().
     * Collects User records and asks that requester's handler to bundle the reply.
     *
     * @param requester the only connection that should receive this list
     */
    protected synchronized void handleGetUserList(ServerThread requester) {
        List<User> users = new ArrayList<>();
        for (ServerThread client : connectedClients.values()) {
            users.add(client.getUser());
        }
        if (!requester.sendUserList(users)) {
            removeClient(requester);
            processDisconnectedBuffer();
        }
    }

    /**
     * Handles a client's intent to send chat, passed here by
     * {@code ServerThread.processMessage()} after it reads the payload.
     * Formats ordinary text and asks each recipient's ServerThread to send it.
     *
     * @param sender the connection that requested the action
     * @param text   the chat text supplied by that client
     */
    protected synchronized void handleMessage(ServerThread sender, String text) {
        // kk753 12/13/2026 - spectator chat only reaches other spectators; players
        // never see it
        if (gameServer.isSpectator(sender.getUser())) {
            sendToSpectators(sender.getClientId(), "[Spectator] " + sender.getDisplayName() + ": " + text);
            return;
        }
        String message = sender.getDisplayName() + ": " + text;
        sendBroadcast(sender.getClientId(), message);
    }

    // kk753 12/13/2026 - multicast: sends a message only to the users GameServer
    // says are spectators
    /**
     * Send a chat message to every current spectator and none of the players.
     * 
     * @param clientId the sender's ID
     * @param message  the text to deliver
     */
    private void sendToSpectators(long clientId, String message) {
        for (ServerThread recipient : List.copyOf(connectedClients.values())) {
            if (gameServer.isSpectator(recipient.getUser()) && !recipient.sendMessage(clientId, message)) {
                removeClient(recipient);
            }
        }
        processDisconnectedBuffer();
    }

    /**
     * Handles a client's reverse request, passed here by
     * {@code ServerThread.processReverse()} as ordinary text.
     * Broadcasts the reversed result using the requesting client's identity.
     *
     * @pa ram sender the connection that requested the reversal
     * @pa ram text the text to reverse
     */
    protected synchronized void handleReverseText(ServerThread sender, String text) {
        String message = sender.getDisplayName() + ": " + new StringBuilder(text).reverse();
        sendOrDisconnect(recipient -> recipient.sendReverse(sender.getClientId(), message));
    }

    /**
     * Routes chat or a server notice to all connected clients.
     * ServerThread.sendMessage() creates the payload for each recipient.
     *
     * @param clientId the sender's ID, or DEFAULT_CLIENT_ID for a server notice
     * @param message  the display text to send
     */
    private void sendBroadcast(long clientId, String message) {
        sendOrDisconnect(recipient -> recipient.sendMessage(clientId, message));
    }

    /** Try each current recipient and queue failed connections for removal. */
    private void sendPass(Function<ServerThread, Boolean> sendAction) {
        for (ServerThread client : List.copyOf(connectedClients.values())) {
            if (!sendAction.apply(client)) {
                removeClient(client);
            }
        }
    }

    /** Complete a send pass before processing its disconnect notices. */
    private void sendOrDisconnect(Function<ServerThread, Boolean> sendAction) {
        sendPass(sendAction);
        processDisconnectedBuffer();
    }

    // kk753 12/07/2026 - GameServer's way to send an update to every client
    /**
     * Called by GameServer under the Server lock to send an update to all clients.
     * Failed connections enter the existing buffer, drained after the full game
     * event.
     *
     * @param sendAction the ServerThread send method to invoke for each recipient
     */
    void sendGameAction(Function<ServerThread, Boolean> sendAction) {
        sendPass(sendAction);
    }

    // kk753 12/07/2026 - GameServer's way to send an update to one client
    /**
     * Run a ServerThread send for one current connection; ignore a departed ID.
     * A failed write removes the connection and queues its departure.
     *
     * @param recipientId the connection selected by GameServer
     * @param sendAction  the endpoint send method with ordinary values
     */
    void sendTo(long recipientId, Function<ServerThread, Boolean> sendAction) {
        ServerThread recipient = connectedClients.get(recipientId);
        if (recipient != null && !sendAction.apply(recipient)) {
            removeClient(recipient);
        }
    }

    /**
     * Finishes cleanup after a send pass or a connection-close callback.
     * Drains queued departures, including any further failures found while sending
     * leave notices, instead of starting a recursive cleanup call.
     */
    void processDisconnectedBuffer() {
        while (!disconnectedBuffer.isEmpty()) {
            ServerThread departed = disconnectedBuffer.remove(0);
            gameServer.onClientLeft(departed.getUser());
            LoggerUtil.INSTANCE.info("Removed " + departed.getDisplayName());
            sendLeaveNotice(departed);
        }
    }

    /**
     * Called by processDisconnectedBuffer() for each removed connection.
     * Asks the remaining ServerThreads to send the departure; sendPass() queues
     * any further failures for the existing cleanup loop.
     *
     * @param departed the removed connection whose User identifies the departure
     */
    private void sendLeaveNotice(ServerThread departed) {
        sendPass(recipient -> recipient.sendLeaveNotice(departed.getUser()));
    }

    // kk753 12/12/2026 - uses the shared port settings from Constants
    /** Validate the optional port argument and start the server. */
    public static void main(String[] args) {
        int port = Constants.DEFAULT_PORT;
        try {
            if (args.length > 0) {
                port = Integer.parseInt(args[0]);
            }
            if (port < Constants.MIN_PORT || port > Constants.MAX_PORT) {
                LoggerUtil.INSTANCE.info("Port must be between " + Constants.MIN_PORT + " and " + Constants.MAX_PORT);
                return;
            }
        } catch (NumberFormatException e) {
            LoggerUtil.INSTANCE.info("Port must be a whole number");
            return;
        }
        Server.INSTANCE.start(port);
    }
}