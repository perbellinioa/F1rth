package app.f1rth.core;

/** Explicit UI/session phase replacing overlapping boolean flags. */
public enum SessionPhase {
    HOME,
    OUTGOING_REQUEST,
    INCOMING_CONSENT,
    HANDSHAKING,
    VERIFYING,
    CHATTING;

    public boolean isHome() { return this == HOME; }
    public boolean isChatting() { return this == CHATTING; }
    public boolean isPendingSession() { return this != HOME && this != CHATTING; }
    public boolean isActiveSession() { return this != HOME; }
}
