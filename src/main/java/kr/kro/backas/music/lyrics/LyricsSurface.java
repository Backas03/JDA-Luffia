package kr.kro.backas.music.lyrics;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import kr.kro.backas.music.AgingMessage;
import kr.kro.backas.music.TrackCard;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.entities.Message;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;

interface LyricsSurface {

    long channelId();

    long botId();

    boolean showsSong();

    Container frame(TextDisplay body, @Nullable ActionRow actions);

    default Container frame(TextDisplay body) {
        return frame(body, null);
    }

    @Nullable
    default TrackCard card() {
        return null;
    }

    CompletableFuture<?> edit(Container view, long deadlineAt);

    void dismiss();

    static LyricsSurface ofMessage(Message message, AudioTrack track) {
        return new MessageSurface(message, track);
    }

    static LyricsSurface ofCard(TrackCard card) {
        return new CardSurface(card);
    }

    final class MessageSurface implements LyricsSurface {
        private final AgingMessage message;
        private final long channelId;
        private final long botId;
        private final AudioTrack track;

        private MessageSurface(Message message, AudioTrack track) {
            this.message = new AgingMessage(CompletableFuture.completedFuture(message));
            this.channelId = message.getChannel().getIdLong();
            this.botId = message.getAuthor().getIdLong();
            this.track = track;
        }

        @Override
        public long channelId() {
            return channelId;
        }

        @Override
        public long botId() {
            return botId;
        }

        @Override
        public boolean showsSong() {
            return true;
        }

        @Override
        public Container frame(TextDisplay body, @Nullable ActionRow actions) {
            return LyricsSession.hookFrame(track, body);
        }

        @Override
        public CompletableFuture<?> edit(Container view, long deadlineAt) {
            return message.edit(view, deadlineAt);
        }

        @Override
        public void dismiss() {
            message.current().thenAccept(LyricsSession::deleteMessage);
        }
    }

    final class CardSurface implements LyricsSurface {
        private final TrackCard card;

        private CardSurface(TrackCard card) {
            this.card = card;
        }

        @Override
        public long channelId() {
            return card.channelId();
        }

        @Override
        public long botId() {
            return card.botId();
        }

        @Override
        public boolean showsSong() {
            return false;
        }

        @Override
        public Container frame(TextDisplay body, @Nullable ActionRow actions) {
            return card.frame(actions == null ? List.of(body) : List.of(body, actions));
        }

        @Override
        public TrackCard card() {
            return card;
        }

        @Override
        public CompletableFuture<?> edit(Container view, long deadlineAt) {
            if (card.isClosed()) return CompletableFuture.completedFuture(null);
            return card.edit(view, deadlineAt);
        }

        @Override
        public void dismiss() {
            card.close();
        }
    }
}
