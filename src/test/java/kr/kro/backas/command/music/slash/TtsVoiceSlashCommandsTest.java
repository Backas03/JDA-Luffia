package kr.kro.backas.command.music.slash;

import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtsVoiceSlashCommandsTest {

    @Test
    void consentCommandHasNoOptions() {
        SlashCommandData data = new TtsVoiceConsentSlashCommand().buildCommand();
        assertEquals("tts-목소리학습동의", data.getName());
        assertTrue(data.getOptions().isEmpty());
    }

    @Test
    void voiceCommandOffersOwnAndDefault() {
        SlashCommandData data = new TtsVoiceSelectSlashCommand().buildCommand();
        assertEquals("tts-목소리변경", data.getName());
        assertEquals(1, data.getOptions().size());
        OptionData option = data.getOptions().get(0);
        assertEquals("목소리", option.getName());
        assertEquals(OptionType.STRING, option.getType());
        assertTrue(option.isRequired());
        assertEquals(List.of("내목소리", "기본"), option.getChoices().stream().map(Command.Choice::getName).toList());
    }

    @Test
    void progressShowsLearnedSecondsOutOfSix() {
        assertTrue(TtsVoiceSelectSlashCommand.progress(2.34).contains("2.3초 / 6초"));
        assertTrue(TtsVoiceSelectSlashCommand.progress(9).contains("6.0초 / 6초"));
    }

    @Test
    void consentAndWithdrawalTextsAreTruthful() {
        assertTrue(TtsVoiceConsentSlashCommand.CONSENT_TEXT.contains("TTS 서버"), "TTS 서버에도 올린다는 것을 알려야 합니다");
        String deleted = TtsVoiceConsentSlashCommand.withdrawnText(true);
        assertTrue(deleted.contains("봇 서버에 저장해 둔 목소리를 지웠습니다"));
        assertTrue(deleted.contains("연결되는 대로 지웁니다"));
        assertTrue(TtsVoiceConsentSlashCommand.withdrawnText(false).contains("일부를 지우지 못했습니다"));
    }
}
