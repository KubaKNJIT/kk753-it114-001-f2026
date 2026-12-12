package Project.Common;

public abstract class Constants {
    public static final String COMMAND_TRIGGER = "[cmd]";
    public static final long DEFAULT_CLIENT_ID = -1L;
    public static final int SETUP_TIMEOUT_MS = 3000;
    public static final boolean LOG_PAYLOADS = true;
    //kk753 12/12/2026 - degault port and allowed range, shared by the serverand the connection screen
    public static final int DEFAULT_PORT = 3000;
    public static final int MIN_PORT = 1;
    public static final int MAX_PORT = 65_535;
}