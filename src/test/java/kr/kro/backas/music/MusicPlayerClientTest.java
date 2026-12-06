package kr.kro.backas.music;

import net.dv8tion.jda.api.Permission;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MusicPlayerClientTest {

    private static final EnumSet<Permission> CARD = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND,
            Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_ATTACH_FILES);

    private static EnumSet<Permission> with(EnumSet<Permission> base, Permission... extra) {
        EnumSet<Permission> granted = EnumSet.copyOf(base);
        granted.addAll(List.of(extra));
        return granted;
    }

    @Test
    void cardNeedsTalkEmbedAndAttach() {
        assertTrue(MusicPlayerClient.canPostCard(true, CARD, false, false));
        assertFalse(MusicPlayerClient.canPostCard(false, CARD, false, false));
        for (Permission missing : EnumSet.of(Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_ATTACH_FILES)) {
            EnumSet<Permission> granted = EnumSet.copyOf(CARD);
            granted.remove(missing);
            assertFalse(MusicPlayerClient.canPostCard(true, granted, false, false), "without " + missing);
        }
    }

    @Test
    void voiceChatAlsoNeedsViewAndConnect() {
        assertFalse(MusicPlayerClient.canPostCard(true, CARD, true, false));
        assertTrue(MusicPlayerClient.canPostCard(true, with(CARD, Permission.VOICE_CONNECT), true, false));
        EnumSet<Permission> noView = with(CARD, Permission.VOICE_CONNECT);
        noView.remove(Permission.VIEW_CHANNEL);
        assertFalse(MusicPlayerClient.canPostCard(true, noView, true, false));
    }

    @Test
    void lockedThreadNeedsManageThreads() {
        EnumSet<Permission> thread = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND_IN_THREADS,
                Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_ATTACH_FILES);
        assertTrue(MusicPlayerClient.canPostCard(true, thread, false, false));
        assertFalse(MusicPlayerClient.canPostCard(true, thread, false, true));
        assertTrue(MusicPlayerClient.canPostCard(true, with(thread, Permission.MANAGE_THREADS), false, true));
    }

    @Test
    void ownerOrAdministratorPermissionsPassEverywhere() {
        EnumSet<Permission> all = EnumSet.allOf(Permission.class);
        assertTrue(MusicPlayerClient.canPostCard(true, all, false, false));
        assertTrue(MusicPlayerClient.canPostCard(true, all, true, false));
        assertTrue(MusicPlayerClient.canPostCard(true, all, false, true));
    }
}
