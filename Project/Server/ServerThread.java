package Project.Server;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.util.List;
import java.util.Objects;

import Project.Common.Constants;
import Project.Common.Payload;
import Project.Common.PayloadType;
import Project.Common.ConnectionPayload;
import Project.Common.User;
import Project.Common.UserListPayload;
import Project.Common.LoggerUtil;
import Project.Common.BoolPayload;
import Project.Common.Phase;

/** Owns one socket, its object streams, read loop, and resource cleanup. */
public class ServerThread extends Thread {
    private final Socket client;
    private final long clientId = threadId();
    private final java.util.function.Consumer<ServerThread> onInitializationComplete;
    private volatile ObjectOutputStream out;
    private volatile boolean isRunning;
    private volatile User user;

    /** Keep the accepted socket and the server callback for this one client. */
    /**
     * Called by Server when accepting a connection; retain its socket and setup
     * callback.
     * 
     * @param client                   the accepted client socket
     * @param onInitializationComplete callback after streams open and a valid name
     *                                 is received
     *                                 Server assigns the ID and registers the
     *                                 connection when invoked
     */
    protected ServerThread(Socket client,
            java.util.function.Consumer<ServerThread> onInitializationComplete) {
        this.client = Objects.requireNonNull(client, "Client socket is required");
        this.onInitializationComplete = Objects.requireNonNull(onInitializationComplete, "Callback is required");
    }

    /** Report whether this connection has completed setup and remains active. */
    public boolean isRunning() {
        return isRunning;
    }

    /** Return this handler's stable, process-local thread identifier. */
    public long getClientId() {
        return clientId;
    }

    /**
     * Build the temporary display label used before named clients are introduced.
     */
    public String getDisplayName() {
        return user == null ? "User[" + clientId + "]" : user.getDisplayName();
    }

    public User getUser() {
        if (user == null) {
            user = new User(clientId, null);
        }
        return user;
    }

    /** True once this connection has sent its name and been registered. */
    private boolean isRegistered() {
        return user != null && user.getClientName() != null;
    }

    /** Write a diagnostic labeled with this client's identity. */
    private void info(String message) {
        LoggerUtil.INSTANCE.info(getDisplayName() + ": " + message);
    }

    /** Notify the server that the streams are ready for communication. */
    private void onInitialized() {
        onInitializationComplete.accept(this);
    }

    /** Notify the server after closing this client connection. */
    /**
     * Called when this handler's receive loop ends.
     * Closes its connection and reports the lifecycle event to Server so the
     * registry and other clients can be updated.
     */
    private void onDisconnected() {
        Server.INSTANCE.onServerThreadDisconnected(this);
    }

    /** Interpret wire commands or delegate ordinary text to the server. */
    /**
     * Called by this connection's receive loop after reading a Payload.
     * Routes the request to one process method; that method passes ordinary data
     * to Server.handle*() when the client requests an application action.
     *
     * @param payload the request received from this handler's client
     */
    private void processPayload(Payload payload) {
        if (Constants.LOG_PAYLOADS) {
            LoggerUtil.INSTANCE.info(payload);
        }

        if (payload == null || payload.getPayloadType() == null) {
            info("Ignoring an invalid payload");
            return;
        }
        switch (payload.getPayloadType()) {
            case MESSAGE:
                processMessage(payload);
                break;
            case REVERSE:
                processReverse(payload);
                break;
            case USERS:
                processGetUserList();
                break;
            case CLIENT_CONNECT:
                if (payload instanceof Project.Common.ConnectionPayload connection) {
                    setUserName(connection.getClientName());
                    onInitialized();
                }
                break;
            case DISCONNECT:
                processDisconnect();
                break;
            // kk753 12/07/2026 - ready check requests
            case READY:
                processReady();
                break;
            case RESET:
                processReset();
                break;
            default:
                info("Unsupported client message: " + payload.getPayloadType());
                break;
        }
    }

    /**
     * Called by processPayload() for a MESSAGE request.
     * Extracts its text and asks Server.handleMessage() to apply the client's
     * intent.
     *
     * @param payload the client's chat request
     */
    private void processMessage(Payload payload) {
        if (payload.getMessage() != null) {
            Server.INSTANCE.handleMessage(this, payload.getMessage());
        }
    }

    /**
     * Called by processPayload() for a REVERSE request.
     * Passes text to Server.handleReverseText(), using an empty string when absent.
     *
     * @param payload the client's reversal request
     */
    private void processReverse(Payload payload) {
        Server.INSTANCE.handleReverseText(this, payload.getMessage() == null ? "" : payload.getMessage());
    }

    // kk753 12/07/2026 - passes /ready to Server once this client is registered
    /**
     * Pass this connection's READY request to Server.handleReady() after
     * registration.
     */
    private void processReady() {
        if (isRegistered()) {
            Server.INSTANCE.handleReady(this);
        }
    }

    // kk753 12/07/2026 - passes /reset to Server once this client is registered
    /**
     * Pass this connection's RESET request to Server.handleReset() after
     * registration.
     */
    private void processReset() {
        if (isRegistered()) {
            Server.INSTANCE.handleReset(this);
        }
    }

    /**
     * Called by processPayload() for a USERS request.
     * Passes this connection to Server.handleGetUserList() so only its client
     * receives the requested snapshot.
     */
    private void processGetUserList() {
        Server.INSTANCE.handleGetUserList(this);
    }

    /**
     * Called by processPayload() for a DISCONNECT request.
     * Forwards the client's intent to Server.handleDisconnect(); an unexpected
     * connection close uses the onDisconnected() lifecycle callback instead.
     */
    private void processDisconnect() {
        Server.INSTANCE.handleDisconnect(this);
    }

    /**
     * Called by Server to send display text to this handler's client.
     * Builds the MESSAGE payload here, keeping payload construction out of Server.
     *
     * @param clientId the message sender's ID, not the recipient's ID
     * @param message  the display text for the recipient
     * @return true if sendToClient() completed the local write
     */
    protected boolean sendMessage(long clientId, String message) {
        Payload payload = new Payload();
        payload.setPayloadType(PayloadType.MESSAGE);
        payload.setClientId(clientId);
        payload.setMessage(message);
        return sendToClient(payload);
    }

    /**
     * Called by Server.handleGetUserList() on the requesting client's handler.
     * Bundles the User records and this recipient's ID for the client's "you"
     * label.
     *
     * @param users the current user records collected by Server
     * @return true if sendToClient() completed the local write
     */
    protected boolean sendUserList(List<User> users) {
        UserListPayload payload = new UserListPayload(users);
        payload.setPayloadType(PayloadType.USERS);
        payload.setClientId(getClientId());
        return sendToClient(payload);
    }

    /** Confirm this client's ID and name to it, as CLIENT_ID. */
    protected boolean sendClientId() {
        ConnectionPayload payload = new ConnectionPayload();
        payload.setPayloadType(PayloadType.CLIENT_ID);
        payload.setClientId(getClientId());
        payload.setClientName(getUser().getClientName());
        return sendToClient(payload);
    }

    /** Send the list of users already connected, as SERVER_SYNC. */
    protected boolean sendServerSync(List<User> users) {
        UserListPayload payload = new UserListPayload(users);
        payload.setPayloadType(PayloadType.SERVER_SYNC);
        return sendToClient(payload);
    }

    /** Tell this client that someone joined, as SERVER_JOIN. */
    protected boolean sendServerJoin(User user) {
        ConnectionPayload payload = new ConnectionPayload();
        payload.setPayloadType(PayloadType.SERVER_JOIN);
        payload.setClientId(user.getClientId());
        payload.setClientName(user.getClientName());
        return sendToClient(payload);
    }

    /**
     * Called by Server on each remaining recipient's handler after a departure.
     * Uses sendMessage() to bundle the departure as display text at this stage.
     *
     * @param user the user who left, not this handler's recipient
     * @return true if sendMessage() completed the local write
     */
    protected boolean sendLeaveNotice(User user) {
        Payload payload = new Payload();
        payload.setPayloadType(PayloadType.SERVER_LEAVE);
        payload.setClientId(user.getClientId());
        return sendToClient(payload);
    }

    /**
     * Write a message; success reports a completed write, not a delivery receipt.
     */
    /**
     * Shared transport method used by this handler's action-specific send methods.
     * Writes the payload unchanged and prevents concurrent sends from interleaving.
     * A successful write does not confirm that the client processed the message.
     *
     * @param payload the already bundled outgoing message
     * @return true if the local write completed; false if unavailable or it failed
     */
    protected synchronized boolean sendToClient(Payload payload) {
        if (!isRunning || out == null || client.isClosed()) {
            return false;
        }
        try {
            out.writeObject(payload);
            out.flush();
            out.reset(); // Release previously written objects from the stream's cache.
            return true;
        } catch (IOException e) {
            info("Send failed: " + e.getMessage());
            return false;
        }
    }

    // kk753 12/07/2026 - tells this client the current game phase
    /**
     * Bundle GameServer's public phase for this recipient.
     * 
     * @param phase the authoritative session phase
     * @return true after a local write, not client acknowledgment
     */
    protected boolean sendGamePhase(Phase phase) {
        Payload payload = new Payload();
        payload.setPayloadType(PayloadType.GAME_PHASE_SYNC);
        payload.setMessage(phase.name());
        return sendToClient(payload);
    }

    // kk753 12/07/2026 - tells this client whether one player is ready
    /**
     * Bundle one participant's public readiness for this recipient.
     * 
     * @param clientId the participant whose status changed
     * @param ready    whether that participant is ready
     * @return true after a local write, not client acknowledgment
     */
    protected boolean sendReadyStatus(long clientId, boolean ready) {
        BoolPayload payload = new BoolPayload();
        payload.setPayloadType(PayloadType.PLAYER_READY_STATUS);
        payload.setClientId(clientId);
        payload.setValue(ready);
        return sendToClient(payload);
    }

    /**
     * Called by Server to bundle a reverse-command result for this recipient.
     * 
     * @param clientId the user who requested the reverse operation
     * @param message  the completed display text
     * @return true after a local write, not a client acknowledgment
     */
    protected boolean sendReverse(long clientId, String message) {
        Payload payload = new Payload();
        payload.setPayloadType(PayloadType.REVERSE);
        payload.setClientId(clientId);
        payload.setMessage(message);
        return sendToClient(payload);
    }

    /** Close the classic socket to release blocked platform-thread I/O. */
    protected void disconnect() {
        isRunning = false;
        try {
            client.close();
        } catch (IOException e) {
            info("Could not close the socket: " + e.getMessage());
        }
    }

    /**
     * Initialize both object streams, receive this client's data, and always clean
     * up.
     */
    @Override
    public void run() {
        // Both endpoints send and flush their stream header before waiting for input.
        try (Socket connection = client) {
            connection.setSoTimeout(Constants.SETUP_TIMEOUT_MS);
            try (ObjectOutputStream output = new ObjectOutputStream(connection.getOutputStream())) {
                out = output;
                output.flush();
                try (ObjectInputStream input = new ObjectInputStream(connection.getInputStream())) {
                    connection.setSoTimeout(0);
                    isRunning = true;
                    while (isRunning) {
                        try {
                            processPayload((Payload) input.readObject());
                        } catch (ClassCastException e) {
                            info("Ignoring an invalid payload");
                        } catch (ClassNotFoundException e) {
                            info("Unknown message class: " + e.getMessage());
                        }

                    }
                }
            }
        } catch (IOException e) {
            if (isRunning) {
                info("Connection ended: " + e.getMessage());
            } else {
                info("Connection closed during setup or cleanup");
            }
        } finally {
            disconnect();
            // Notify the server after this handler closes its connection.
            onDisconnected();
        }
    }

    public void setUserName(String clientName) {
        user = new User(clientId, clientName);
    }
}