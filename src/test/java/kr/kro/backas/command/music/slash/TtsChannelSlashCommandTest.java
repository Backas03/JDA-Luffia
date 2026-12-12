package kr.kro.backas.command.music.slash;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsChannelSlashCommandTest {

    @Test
    void buildsAValidCommandRestrictedToChannelManagers() {
        SlashCommandData data = new TtsChannelSlashCommand().buildCommand();
        assertEquals("tts-채널지정", data.getName());
        assertTrue(data.getOptions().isEmpty());
        assertEquals(Permission.MANAGE_CHANNEL.getRawValue(), data.getDefaultPermissions().getPermissionsRaw());
    }
}
