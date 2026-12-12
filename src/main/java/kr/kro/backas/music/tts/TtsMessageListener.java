package kr.kro.backas.music.tts;

import kr.kro.backas.config.Config;
import kr.kro.backas.music.MusicPlayerClient;
import kr.kro.backas.music.MusicPlayerController;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.entities.channel.unions.AudioChannelUnion;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;

public class TtsMessageListener extends ListenerAdapter {
    private static final Logger LOGGER = LoggerFactory.getLogger(TtsMessageListener.class);

    private final MusicPlayerController controller;
    private final TtsService tts;

    public TtsMessageListener(MusicPlayerController controller) {
        this.controller = controller;
        this.tts = controller.getTts();
    }

    @Override
    public void onMessageReceived(@NotNull MessageReceivedEvent event) {
        TtsChannelStore store = tts.store();
        if (!tts.isEnabled() || store == null) return;
        if (!event.isFromGuild() || event.isWebhookMessage()) return;
        if (event.getAuthor().isBot() || event.getAuthor().isSystem() || event.getMessage().getType().isSystem()) return;
        long guildId = event.getGuild().getIdLong();
        if (!Config.get().isServiceGuild(guildId)) return;
        Optional<Long> channel = store.channelOf(guildId);
        if (channel.isEmpty() || channel.get() != event.getChannel().getIdLong()) return;
        Member member = event.getMember();
        if (member == null) return;
        GuildVoiceState state = member.getVoiceState();
        AudioChannelUnion joined = state == null ? null : state.getChannel();
        if (!(joined instanceof VoiceChannel voiceChannel)) return;
        String text = TtsText.speakable(event.getMessage().getContentDisplay(), tts.maxChars());
        if (text.isEmpty()) return;
        try {
            MusicPlayerClient client = controller.findSpeechClient(voiceChannel);
            if (client == null) {
                LOGGER.debug("TTS 를 보낼 수 있는 노래봇이 없어 건너뜁니다: {}", voiceChannel.getName());
                return;
            }
            if (!client.hasJoinedToVoiceChannel() && client.getConnectingChannelId() != voiceChannel.getIdLong()) {
                client.connectToVoiceChannel(voiceChannel);
            }
            client.tts().speak(text, tts.voiceFor(event.getAuthor().getIdLong()));
        } catch (RuntimeException e) {
            LOGGER.debug("TTS 메시지를 처리하지 못했습니다", e);
        }
    }
}
