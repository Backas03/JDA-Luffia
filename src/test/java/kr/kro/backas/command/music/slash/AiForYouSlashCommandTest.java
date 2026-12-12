package kr.kro.backas.command.music.slash;

import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiForYouSlashCommandTest {

    @Test
    void buildsACommandWithoutOptions() {
        AiForYouSlashCommand command = new AiForYouSlashCommand();
        SlashCommandData data = command.buildCommand();
        assertEquals("ai맞춤재생", data.getName());
        assertTrue(data.getOptions().isEmpty());
        assertEquals(command.getDescription(), data.getDescription());
        assertEquals("/ai맞춤재생", command.getUsage());
    }
}
