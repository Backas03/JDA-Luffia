package kr.kro.backas.music.tts;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

public final class TtsChannelStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(TtsChannelStore.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Change(boolean enabled, boolean saved) {
    }

    private final Path file;
    private final Map<Long, Long> channels = new HashMap<>();

    private TtsChannelStore(Path file) {
        this.file = file.toAbsolutePath().normalize();
    }

    public static TtsChannelStore open(Path file) {
        TtsChannelStore store = new TtsChannelStore(file);
        store.load();
        return store;
    }

    private void load() {
        if (!Files.isRegularFile(file)) return;
        try {
            Map<String, Long> saved = MAPPER.readValue(file.toFile(), new TypeReference<Map<String, Long>>() {
            });
            if (saved == null) return;
            for (Map.Entry<String, Long> entry : saved.entrySet()) {
                if (entry.getValue() == null) continue;
                channels.put(Long.parseLong(entry.getKey()), entry.getValue());
            }
            LOGGER.info("TTS 채널 {}개를 불러왔습니다: {}", channels.size(), file);
        } catch (IOException | RuntimeException e) {
            channels.clear();
            LOGGER.warn("TTS 채널 파일을 읽지 못해 빈 상태로 시작합니다 {}: {}", file, e.toString());
        }
    }

    public synchronized Optional<Long> channelOf(long guildId) {
        return Optional.ofNullable(channels.get(guildId));
    }

    public synchronized boolean set(long guildId, long channelId) {
        channels.put(guildId, channelId);
        return save();
    }

    public synchronized boolean clear(long guildId) {
        if (channels.remove(guildId) == null) return false;
        save();
        return true;
    }

    public synchronized Change toggle(long guildId, long channelId) {
        Long current = channels.get(guildId);
        if (current != null && current == channelId) {
            channels.remove(guildId);
            return new Change(false, save());
        }
        return new Change(true, set(guildId, channelId));
    }

    private boolean save() {
        Map<String, Long> snapshot = new TreeMap<>();
        channels.forEach((guild, channel) -> snapshot.put(Long.toString(guild), channel));
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), snapshot);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            LOGGER.warn("TTS 채널 파일을 저장하지 못했습니다 {}: {}", file, e.toString());
            return false;
        }
    }
}
