package app.f1rth.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class SessionPhaseTest {
    @Test public void phasePredicatesAreMutuallyConsistent() {
        assertTrue(SessionPhase.HOME.isHome());
        assertFalse(SessionPhase.HOME.isActiveSession());
        assertFalse(SessionPhase.HOME.isPendingSession());
        assertFalse(SessionPhase.HOME.isChatting());

        for (SessionPhase pending : new SessionPhase[]{
                SessionPhase.OUTGOING_REQUEST,
                SessionPhase.INCOMING_CONSENT,
                SessionPhase.HANDSHAKING,
                SessionPhase.VERIFYING}) {
            assertFalse(pending.isHome());
            assertTrue(pending.isActiveSession());
            assertTrue(pending.isPendingSession());
            assertFalse(pending.isChatting());
        }

        assertFalse(SessionPhase.CHATTING.isHome());
        assertTrue(SessionPhase.CHATTING.isActiveSession());
        assertFalse(SessionPhase.CHATTING.isPendingSession());
        assertTrue(SessionPhase.CHATTING.isChatting());
    }
}
