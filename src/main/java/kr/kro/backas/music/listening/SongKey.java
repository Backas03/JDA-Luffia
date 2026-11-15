package kr.kro.backas.music.listening;

import kr.kro.backas.music.lyrics.LrcLibClient;
import org.jetbrains.annotations.Nullable;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SongKey {

    private static final Pattern BRACKET_TITLE = Pattern.compile("^(.*?)[「『](.+?)[」』].*$");
    private static final Pattern DASH = Pattern.compile("\\s[-–—]\\s");
    private static final Pattern PARENTHETICAL = Pattern.compile("\\([^)]*\\)|（[^）]*）|\\[[^\\]]*\\]|【[^】]*】");
    private static final Pattern FEAT = Pattern.compile("(?i)\\s+(feat\\.?|ft\\.?)\\s.*$");
    private static final Pattern TOPIC = Pattern.compile("(?i)\\s-\\s*topic\\s*$");

    private SongKey() {
    }

    public static String of(@Nullable String title, @Nullable String author, boolean catalog) {
        String cleaned = LrcLibClient.cleanTitle(withoutParentheticals(title == null ? "" : title));
        String artist = LrcLibClient.firstArtist(author);
        String song = cleaned;
        if (!catalog && (author == null || !TOPIC.matcher(author).find())) {
            Matcher bracket = BRACKET_TITLE.matcher(cleaned);
            Matcher dash = DASH.matcher(cleaned);
            if (bracket.matches()) {
                song = bracket.group(2);
                if (!bracket.group(1).isBlank()) artist = bracket.group(1);
            } else if (dash.find() && dash.start() > 0 && dash.end() < cleaned.length()) {
                artist = cleaned.substring(0, dash.start());
                song = cleaned.substring(dash.end());
            }
        }
        return normalize(core(artist)) + "|" + normalize(core(song));
    }

    private static String withoutParentheticals(String text) {
        String stripped = PARENTHETICAL.matcher(text).replaceAll(" ").strip();
        return stripped.isEmpty() ? text : stripped;
    }

    private static String core(String text) {
        String plain = withoutParentheticals(text);
        String stripped = FEAT.matcher(plain).replaceAll("").strip();
        return stripped.isEmpty() ? plain : stripped;
    }

    static String normalize(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < folded.length(); i++) {
            char c = folded.charAt(i);
            if (Character.isLetterOrDigit(c)) key.append(c);
        }
        return key.toString();
    }
}
