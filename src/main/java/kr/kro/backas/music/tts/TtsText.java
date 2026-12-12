package kr.kro.backas.music.tts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TtsText {
    static final int MIN_CHUNK_CHARS = 12;

    private static final Pattern CODE_BLOCK = Pattern.compile("```.*?(```|$)", Pattern.DOTALL);
    private static final Pattern INLINE_CODE = Pattern.compile("`+");
    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+");
    private static final Pattern CUSTOM_EMOJI = Pattern.compile("<a?:[A-Za-z0-9_~]+:\\d+>");
    private static final Pattern EMOJI_NAME = Pattern.compile(":[A-Za-z0-9_~]*[A-Za-z_][A-Za-z0-9_~]*:");
    private static final Pattern SPOILER = Pattern.compile("\\|\\|.*?\\|\\|", Pattern.DOTALL);
    private static final Pattern TIMESTAMP = Pattern.compile("<t:-?\\d+(?::[A-Za-z])?>");
    private static final Pattern MARKDOWN = Pattern.compile("[*~|]+|(?m)^\\s*(?:>+|#+|-#)\\s*");
    private static final Pattern SLANG = Pattern.compile("ㅎㅇ|ㅇㅋ|ㄱㅅ|ㅈㅅ|ㅊㅋ|ㅂㅇ|ㅋ+|ㅎ+|ㅇ{2,}|ㄴ{2,}|ㄱ{2,}|ㅂ{2,}");
    private static final Map<String, String> PAIRS = Map.of(
            "ㅎㅇ", "하이",
            "ㅇㅋ", "오케이",
            "ㄱㅅ", "감사",
            "ㅈㅅ", "죄송",
            "ㅊㅋ", "축하",
            "ㅂㅇ", "바이");
    private static final Pattern JAMO = Pattern.compile("[\\u3131-\\u3163]+");
    private static final Pattern SPACES = Pattern.compile("[ \\t\\x0B\\f\\r\\u00A0]+");
    private static final Pattern LINE_BREAKS = Pattern.compile(" ?\\n[\\s]*");
    private static final Pattern SPACE_BEFORE_PUNCTUATION = Pattern.compile(" +([.,!?…~])");
    private static final Pattern REPEATED_PUNCTUATION = Pattern.compile("([.,!?~…])\\1{3,}");
    private static final Pattern MIXED_PUNCTUATION = Pattern.compile("[!?]{4,}");

    private TtsText() {
    }

    public static String speakable(String content, int maxChars) {
        if (content == null || content.isBlank()) return "";
        String text = CODE_BLOCK.matcher(content).replaceAll(" ");
        text = SPOILER.matcher(text).replaceAll(" ");
        text = INLINE_CODE.matcher(text).replaceAll("");
        text = URL.matcher(text).replaceAll(" 링크 ");
        text = CUSTOM_EMOJI.matcher(text).replaceAll(" ");
        text = TIMESTAMP.matcher(text).replaceAll(" ");
        text = EMOJI_NAME.matcher(text).replaceAll(" ");
        text = MARKDOWN.matcher(text).replaceAll(" ");
        text = dropSymbols(text);
        text = expandSlang(text);
        text = JAMO.matcher(text).replaceAll(" ");
        text = SPACES.matcher(text).replaceAll(" ");
        text = LINE_BREAKS.matcher(text).replaceAll("\n");
        text = SPACE_BEFORE_PUNCTUATION.matcher(text).replaceAll("$1");
        text = REPEATED_PUNCTUATION.matcher(text).replaceAll("$1$1$1");
        text = MIXED_PUNCTUATION.matcher(text).replaceAll(m -> m.group().substring(0, 3));
        text = text.strip();
        if (!hasWords(text)) return "";
        return truncate(text, Math.max(1, maxChars));
    }

    public static List<String> chunks(String text) {
        List<String> sentences = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                flush(sentences, current);
                continue;
            }
            current.append(c);
            if (endsSentence(text, i)) flush(sentences, current);
        }
        flush(sentences, current);
        List<String> merged = new ArrayList<>();
        StringBuilder pending = new StringBuilder();
        for (String sentence : sentences) {
            if (!pending.isEmpty()) pending.append(' ');
            pending.append(sentence);
            if (pending.length() >= MIN_CHUNK_CHARS) {
                merged.add(pending.toString());
                pending.setLength(0);
            }
        }
        if (!pending.isEmpty()) {
            if (merged.isEmpty()) merged.add(pending.toString());
            else merged.set(merged.size() - 1, merged.getLast() + " " + pending);
        }
        return merged;
    }

    private static boolean endsSentence(String text, int index) {
        char c = text.charAt(index);
        if (c != '.' && c != '?' && c != '!' && c != '…') return false;
        if (index + 1 < text.length()) {
            char next = text.charAt(index + 1);
            if (next == '.' || next == '?' || next == '!' || next == '…') return false;
            if (c == '.' && index > 0 && Character.isDigit(text.charAt(index - 1)) && Character.isDigit(next)) return false;
        }
        return true;
    }

    private static void flush(List<String> sentences, StringBuilder current) {
        String sentence = current.toString().strip();
        current.setLength(0);
        if (hasWords(sentence)) sentences.add(sentence);
        else if (!sentence.isEmpty() && !sentences.isEmpty()) sentences.set(sentences.size() - 1, sentences.getLast() + sentence);
    }

    private static String dropSymbols(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(cp -> {
            int type = Character.getType(cp);
            boolean emoji = type == Character.OTHER_SYMBOL || type == Character.SURROGATE || type == Character.PRIVATE_USE
                    || cp == 0x200D || (cp >= 0xFE00 && cp <= 0xFE0F) || (cp >= 0x1F3FB && cp <= 0x1F3FF);
            if (emoji) out.append(' ');
            else out.appendCodePoint(cp);
        });
        return out.toString();
    }

    private static String expandSlang(String text) {
        Matcher matcher = SLANG.matcher(text);
        return matcher.replaceAll(m -> " " + Matcher.quoteReplacement(slang(m.group())) + " ");
    }

    private static String slang(String token) {
        String pair = PAIRS.get(token);
        if (pair != null) return pair;
        return switch (token.charAt(0)) {
            case 'ㅋ' -> "크크";
            case 'ㅎ' -> "흐흐";
            case 'ㅇ' -> "응응";
            case 'ㄴ' -> "노노";
            case 'ㄱ' -> "고고";
            case 'ㅂ' -> "바이";
            default -> "";
        };
    }

    private static boolean hasWords(String text) {
        return text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    private static String truncate(String text, int maxChars) {
        if (text.codePointCount(0, text.length()) <= maxChars) return text;
        int end = text.offsetByCodePoints(0, maxChars);
        int space = Math.max(text.lastIndexOf(' ', end), text.lastIndexOf('\n', end));
        if (space >= end / 2) end = space;
        return text.substring(0, end).strip();
    }
}
