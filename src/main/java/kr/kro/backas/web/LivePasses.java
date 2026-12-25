package kr.kro.backas.web;

import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class LivePasses {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TOKEN_BYTES = 16;

    private final Map<Long, LivePass> byMember = new ConcurrentHashMap<>();

    public LivePass issue(long memberId, IReplyCallback interaction) {
        LivePass pass = byMember.computeIfAbsent(memberId, id -> new LivePass(newToken(), id, interaction));
        pass.reopenedBy(interaction);
        return pass;
    }

    @Nullable
    public LivePass find(String token) {
        byte[] candidate = token.getBytes(StandardCharsets.UTF_8);
        for (LivePass pass : byMember.values()) {
            if (MessageDigest.isEqual(pass.token().getBytes(StandardCharsets.UTF_8), candidate)) return pass;
        }
        return null;
    }

    public void clear() {
        byMember.clear();
    }

    private static String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
