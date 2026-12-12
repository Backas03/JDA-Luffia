package kr.kro.backas.music.tts;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

public final class TtsVoiceStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(TtsVoiceStore.class);
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    static final String PROFILE = "profile.json";
    static final String REFERENCE = "reference.wav";
    static final String WITHDRAWN = "withdrawn";
    static final String PENDING_DELETES = "pending-deletes.json";

    interface FileDeleter {
        void delete(Path path) throws IOException;
    }

    static final int TRANSCRIPT_ATTEMPTS = 2;
    static final double MIN_TRANSCRIBED_SECONDS = 4.0;

    record SegmentInfo(String file, double seconds, double score, long addedAt, @Nullable String transcript, int transcriptAttempts) {
    }

    public record Untranscribed(long epoch, String file, byte[] wav, double seconds) {
    }

    public record Registration(String key, byte[] wav, @Nullable String transcript) {
    }

    record ProfileFile(long consentedAt, boolean prefersOwn, List<SegmentInfo> segments) {
    }

    private static final class Kept {
        final VoiceSegments.Segment segment;
        final String file;
        @Nullable
        String transcript;
        int attempts;

        Kept(VoiceSegments.Segment segment, String file, @Nullable String transcript, int attempts) {
            this.segment = segment;
            this.file = file;
            this.transcript = transcript;
            this.attempts = attempts;
        }
    }

    private static final class Profile {
        final long consentedAt;
        final long epoch;
        volatile boolean prefersOwn;
        volatile double learnedSeconds;
        List<Kept> kept = new ArrayList<>();

        Profile(long consentedAt, long epoch) {
            this.consentedAt = consentedAt;
            this.epoch = epoch;
        }
    }

    private final Path root;
    private final FileDeleter deleter;
    private final Map<Long, Profile> profiles = new ConcurrentHashMap<>();
    private final Set<Long> pendingDeletes = new TreeSet<>();
    private long lastEpoch;
    private int fileCounter;

    private TtsVoiceStore(Path root, FileDeleter deleter) {
        this.root = root.toAbsolutePath().normalize();
        this.deleter = deleter;
    }

    public static TtsVoiceStore open(Path root) {
        return open(root, Files::deleteIfExists);
    }

    static TtsVoiceStore open(Path root, FileDeleter deleter) {
        TtsVoiceStore store = new TtsVoiceStore(root, deleter);
        store.load();
        return store;
    }

    private void load() {
        if (!Files.isDirectory(root)) return;
        loadPendingDeletes();
        List<Path> folders;
        try (Stream<Path> listed = Files.list(root)) {
            folders = listed.filter(Files::isDirectory).toList();
        } catch (IOException e) {
            LOGGER.warn("TTS 목소리 폴더를 읽지 못했습니다 {}: {}", root, e.toString());
            return;
        }
        for (Path folder : folders) {
            long userId;
            try {
                userId = Long.parseLong(folder.getFileName().toString());
            } catch (NumberFormatException e) {
                continue;
            }
            if (Files.exists(folder.resolve(WITHDRAWN))) {
                LOGGER.info("철회한 사용자의 남은 목소리 자료를 지웁니다 {}", folder);
                addPendingDelete(userId);
                deleteTree(folder);
                continue;
            }
            ProfileFile saved;
            try {
                saved = MAPPER.readValue(folder.resolve(PROFILE).toFile(), ProfileFile.class);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("TTS 목소리 프로필을 읽지 못해 그 사용자의 목소리 자료를 지웁니다 {}: {}", folder, e.toString());
                addPendingDelete(userId);
                deleteTree(folder);
                continue;
            }
            Profile profile = new Profile(saved.consentedAt(), nextEpoch());
            profile.prefersOwn = saved.prefersOwn();
            boolean dropped = false;
            if (saved.segments() != null) {
                for (SegmentInfo info : saved.segments()) {
                    Kept kept = readSegment(folder, info);
                    if (kept == null) {
                        dropped = true;
                        continue;
                    }
                    profile.kept.add(kept);
                }
            }
            profile.learnedSeconds = VoiceSegments.totalSeconds(segments(profile.kept));
            profiles.put(userId, profile);
            if (Files.exists(folder.resolve(REFERENCE))) quietDelete(folder.resolve(REFERENCE));
            if (dropped) writeProfile(userId, profile);
        }
        if (!profiles.isEmpty()) LOGGER.info("목소리 학습에 동의한 사용자 {}명을 불러왔습니다", profiles.size());
    }

    @Nullable
    private Kept readSegment(Path folder, SegmentInfo info) {
        try {
            if (info == null || info.file() == null) return null;
            Path file = folder.resolve(info.file()).normalize();
            if (!file.startsWith(folder) || !Files.isRegularFile(file)) return null;
            short[] pcm = VoiceSegments.readWav(Files.readAllBytes(file));
            if (pcm == null || pcm.length == 0) {
                LOGGER.warn("읽을 수 없는 목소리 조각을 버립니다 {}", file);
                quietDelete(file);
                return null;
            }
            String transcript = info.transcript() == null || info.transcript().isBlank() ? null : info.transcript();
            return new Kept(new VoiceSegments.Segment(pcm, info.seconds(), info.score(), info.addedAt()), info.file(),
                    transcript, Math.max(0, info.transcriptAttempts()));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("목소리 조각을 읽지 못해 버립니다 {}: {}", folder, e.toString());
            return null;
        }
    }

    public boolean isConsenting(long userId) {
        return profiles.containsKey(userId);
    }

    public Set<Long> consentingUsers() {
        return Set.copyOf(profiles.keySet());
    }

    public boolean hasConsenting() {
        return !profiles.isEmpty();
    }

    public long epoch(long userId) {
        Profile profile = profiles.get(userId);
        return profile == null ? 0 : profile.epoch;
    }

    public boolean prefersOwn(long userId) {
        Profile profile = profiles.get(userId);
        return profile != null && profile.prefersOwn;
    }

    public double learnedSeconds(long userId) {
        Profile profile = profiles.get(userId);
        return profile == null ? 0 : profile.learnedSeconds;
    }

    public boolean isUsable(long userId) {
        Profile profile = profiles.get(userId);
        return profile != null && !profile.kept.isEmpty() && VoiceSegments.usable(profile.learnedSeconds);
    }

    public synchronized boolean consent(long userId) {
        if (profiles.containsKey(userId)) return true;
        Profile profile = new Profile(System.currentTimeMillis(), nextEpoch());
        profiles.put(userId, profile);
        if (writeProfile(userId, profile)) return true;
        profiles.remove(userId);
        deleteTree(folder(userId));
        return false;
    }

    public synchronized boolean withdraw(long userId) {
        profiles.remove(userId);
        Path folder = folder(userId);
        if (!Files.exists(folder)) return true;
        try {
            Files.write(folder.resolve(WITHDRAWN), new byte[0]);
        } catch (IOException e) {
            LOGGER.warn("철회 표시를 남기지 못했습니다 {}: {}", folder, e.toString());
        }
        boolean profileGone = quietDelete(folder.resolve(PROFILE));
        boolean rest = deleteTree(folder);
        return profileGone && rest;
    }

    public synchronized boolean setPrefersOwn(long userId, boolean own) {
        Profile profile = profiles.get(userId);
        if (profile == null) return !own;
        profile.prefersOwn = own;
        return writeProfile(userId, profile);
    }

    @Nullable
    public synchronized Registration registration(long userId) {
        Profile profile = profiles.get(userId);
        if (profile == null || profile.kept.isEmpty()) return null;
        Kept best = null;
        for (Kept kept : profile.kept) {
            if (kept.transcript == null || kept.segment.seconds() < MIN_TRANSCRIBED_SECONDS) continue;
            if (best == null || better(kept, best)) best = kept;
        }
        if (best == null) {
            for (Kept kept : profile.kept) {
                if (best == null || better(kept, best)) best = kept;
            }
        }
        String key = best.file + (best.transcript == null ? "" : "+text");
        return new Registration(key, VoiceSegments.wav(best.segment.pcm()), best.transcript);
    }

    private static boolean better(Kept candidate, Kept current) {
        if (candidate.segment.score() != current.segment.score()) return candidate.segment.score() > current.segment.score();
        return candidate.segment.addedAt() > current.segment.addedAt();
    }

    @Nullable
    public Untranscribed untranscribed(long userId) {
        return untranscribed(userId, Set.of());
    }

    @Nullable
    public synchronized Untranscribed untranscribed(long userId, Set<String> skipped) {
        Profile profile = profiles.get(userId);
        if (profile == null) return null;
        for (Kept kept : profile.kept) {
            if (kept.transcript == null && kept.attempts < TRANSCRIPT_ATTEMPTS && !skipped.contains(kept.file)) {
                return new Untranscribed(profile.epoch, kept.file, VoiceSegments.wav(kept.segment.pcm()), kept.segment.seconds());
            }
        }
        return null;
    }

    public synchronized boolean transcribed(long userId, long epoch, String file, @Nullable String text) {
        Profile profile = profiles.get(userId);
        if (profile == null || profile.epoch != epoch) return false;
        for (Kept kept : profile.kept) {
            if (!kept.file.equals(file)) continue;
            if (VoiceTranscripts.plausible(text, kept.segment.seconds())) kept.transcript = text.strip();
            else kept.attempts++;
            writeProfile(userId, profile);
            return kept.transcript != null;
        }
        return false;
    }

    public synchronized boolean offer(long userId, long epoch, VoiceSegments.Segment segment) {
        Profile profile = profiles.get(userId);
        if (profile == null || profile.epoch != epoch) return false;
        List<VoiceSegments.Segment> pooled = VoiceSegments.pool(segments(profile.kept), segment);
        if (!pooled.contains(segment)) return false;
        Path folder = folder(userId);
        String name = "seg-" + segment.addedAt() + "-" + (fileCounter++) + ".wav";
        List<Kept> next = new ArrayList<>();
        try {
            Files.createDirectories(folder);
            write(folder.resolve(name), VoiceSegments.wav(segment.pcm()));
            for (VoiceSegments.Segment kept : pooled) {
                if (kept == segment) next.add(new Kept(segment, name, null, 0));
                else profile.kept.stream().filter(k -> k.segment == kept).findFirst().ifPresent(next::add);
            }
        } catch (IOException e) {
            LOGGER.warn("목소리 자료를 저장하지 못했습니다 {}: {}", userId, e.toString());
            return false;
        }
        for (Kept old : profile.kept) {
            if (!next.contains(old)) quietDelete(folder.resolve(old.file));
        }
        profile.kept = next;
        profile.learnedSeconds = VoiceSegments.totalSeconds(pooled);
        writeProfile(userId, profile);
        return true;
    }

    public synchronized Set<Long> pendingDeletes() {
        return new TreeSet<>(pendingDeletes);
    }

    public synchronized boolean addPendingDelete(long userId) {
        pendingDeletes.add(userId);
        return savePendingDeletes();
    }

    public synchronized void removePendingDelete(long userId) {
        if (pendingDeletes.remove(userId)) savePendingDeletes();
    }

    private void loadPendingDeletes() {
        Path file = root.resolve(PENDING_DELETES);
        if (!Files.isRegularFile(file)) return;
        try {
            List<Long> saved = MAPPER.readValue(file.toFile(), new TypeReference<List<Long>>() {
            });
            if (saved != null) for (Long id : saved) if (id != null) pendingDeletes.add(id);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("TTS 서버에서 지울 목소리 목록을 읽지 못했습니다 {}: {}", file, e.toString());
        }
    }

    private boolean savePendingDeletes() {
        try {
            Files.createDirectories(root);
            write(root.resolve(PENDING_DELETES), MAPPER.writeValueAsBytes(new ArrayList<>(pendingDeletes)));
            return true;
        } catch (IOException e) {
            LOGGER.warn("TTS 서버에서 지울 목소리 목록을 저장하지 못했습니다: {}", e.toString());
            return false;
        }
    }

    Path folder(long userId) {
        return root.resolve(Long.toString(userId));
    }

    private long nextEpoch() {
        lastEpoch = Math.max(lastEpoch + 1, System.nanoTime());
        return lastEpoch;
    }

    private static List<VoiceSegments.Segment> segments(List<Kept> kept) {
        List<VoiceSegments.Segment> out = new ArrayList<>(kept.size());
        for (Kept k : kept) out.add(k.segment);
        return out;
    }

    private boolean writeProfile(long userId, Profile profile) {
        List<SegmentInfo> infos = new ArrayList<>();
        for (Kept k : profile.kept) {
            VoiceSegments.Segment s = k.segment;
            infos.add(new SegmentInfo(k.file, s.seconds(), s.score(), s.addedAt(), k.transcript, k.attempts));
        }
        try {
            Path folder = folder(userId);
            Files.createDirectories(folder);
            write(folder.resolve(PROFILE), MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValueAsBytes(new ProfileFile(profile.consentedAt, profile.prefersOwn, infos)));
            return true;
        } catch (IOException e) {
            LOGGER.warn("목소리 프로필을 저장하지 못했습니다 {}: {}", userId, e.toString());
            return false;
        }
    }

    private static void write(Path file, byte[] data) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temporary, data);
        try {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private boolean quietDelete(Path path) {
        try {
            deleter.delete(path);
            return true;
        } catch (IOException e) {
            LOGGER.warn("목소리 파일을 지우지 못했습니다 {}: {}", path, e.toString());
            return false;
        }
    }

    private boolean deleteTree(Path folder) {
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(folder)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        } catch (IOException e) {
            LOGGER.warn("목소리 자료를 지우지 못했습니다 {}: {}", folder, e.toString());
            return false;
        }
        Path marker = folder.resolve(WITHDRAWN);
        boolean all = true;
        for (Path path : paths) {
            if (path.equals(folder) || path.equals(marker)) continue;
            if (!quietDelete(path)) all = false;
        }
        if (!all) return false;
        return quietDelete(marker) && quietDelete(folder);
    }
}
