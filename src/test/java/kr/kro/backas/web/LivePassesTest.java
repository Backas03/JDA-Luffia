package kr.kro.backas.web;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LivePassesTest {

    private final LivePasses passes = new LivePasses();

    @Test
    void eachMemberGetsOneLinkThatOpensOnlyTheirOwnPass() {
        LivePass mine = passes.issue(1, null);
        LivePass yours = passes.issue(2, null);
        assertNotEquals(mine.token(), yours.token());
        assertTrue(mine.token().matches("[A-Za-z0-9_-]{22}"), mine.token());
        assertSame(mine, passes.find(mine.token()));
        assertEquals(2, passes.find(yours.token()).memberId());
        assertNull(passes.find("nobody"));
        assertNull(passes.find(""));
    }

    @Test
    void openingThePanelAgainKeepsTheLinkAndUsesTheLatestInteraction() {
        IReplyCallback first = stub(IReplyCallback.class);
        IReplyCallback second = stub(IReplyCallback.class);
        LivePass pass = passes.issue(1, first);
        assertSame(first, pass.interaction());
        assertSame(pass, passes.issue(1, second));
        assertSame(second, pass.interaction());
    }

    @Test
    void linksStopWorkingWhenTheSessionEnds() {
        String old = passes.issue(1, null).token();
        passes.clear();
        assertNull(passes.find(old));
        assertNotEquals(old, passes.issue(1, null).token());
    }

    @Test
    void tooManyCommandsInARowAreHeldBack() throws InterruptedException {
        LivePass pass = passes.issue(1, null);
        for (int i = 0; i < LivePass.BURST; i++) assertTrue(pass.spend(1), "command " + i);
        assertFalse(pass.spend(LivePass.BURST));
        Thread.sleep((long) (2_000 / LivePass.PER_SECOND));
        assertTrue(pass.spend(1));
    }

    @Test
    void onlyTracksFromTheLastSearchCanBeAdded() {
        LivePass pass = passes.issue(1, null);
        AudioTrack old = stub(AudioTrack.class);
        AudioTrack latest = stub(AudioTrack.class);
        assertNull(pass.found(LiveTrack.queueId(old)));
        pass.remember(List.of(old));
        assertSame(old, pass.found(LiveTrack.queueId(old)));
        pass.remember(List.of(latest));
        assertNull(pass.found(LiveTrack.queueId(old)));
        assertSame(latest, pass.found(LiveTrack.queueId(latest)));
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, arguments) -> switch (method.getName()) {
            case "equals" -> proxy == arguments[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> type.getSimpleName();
            default -> null;
        });
    }
}
