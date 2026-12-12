package kr.kro.backas.music.lyrics;

import org.jetbrains.annotations.Nullable;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class LyricsComparison {

    public record Line(String marked, int errors, int length, int totalErrors, int totalLength) {
        public String score() {
            return "CER " + percent(errors, length) + " · 누적 " + percent(totalErrors, totalLength);
        }
    }

    private record Symbol(int codePoint, String glyph, boolean spaced, int line) {
    }

    private record Piece(byte kind, String glyph, boolean spaced) {
    }

    static final long MAX_CELLS = 25_000_000L;
    static final int MAX_MARKED = 100;
    static final String WRONG_OPEN = "__**";
    static final String WRONG_CLOSE = "**__";
    static final String MISSING_MARK = "~~";
    static final String CUT = "…";
    static final String NO_SCORE = "-";
    private static final String KEPT_PUNCTUATION = "'’,?!、。？！";
    private static final byte SAME = 0;
    private static final byte WRONG = 1;
    private static final byte MISSING = 2;
    private static final byte EXTRA = 3;

    private final List<Line> lines;

    private LyricsComparison(List<Line> lines) {
        this.lines = lines;
    }

    @Nullable
    public static LyricsComparison of(List<LyricLine> reference, List<LyricLine> generated) {
        List<Symbol> expected = symbols(reference);
        List<Symbol> heard = symbols(generated);
        if (expected.isEmpty() || (expected.size() + 1L) * (heard.size() + 1L) > MAX_CELLS) return null;
        byte[] steps = align(expected, heard);
        List<List<Piece>> pieces = new ArrayList<>(reference.size());
        int[] errors = new int[reference.size()];
        int[] lengths = new int[reference.size()];
        for (int i = 0; i < reference.size(); i++) pieces.add(new ArrayList<>());
        int owner = expected.getFirst().line();
        int e = 0;
        int h = 0;
        List<Symbol> extras = new ArrayList<>();
        for (byte step : steps) {
            if (step == EXTRA) {
                extras.add(heard.get(h++));
                continue;
            }
            Symbol wanted = expected.get(e++);
            int kept = wanted.line() == owner || step == MISSING || heard.get(h).spaced() ? extras.size() : lastWordStart(extras);
            for (int k = 0; k < extras.size(); k++) {
                int line = k < kept ? owner : wanted.line();
                pieces.get(line).add(new Piece(EXTRA, extras.get(k).glyph(), extras.get(k).spaced()));
                errors[line]++;
            }
            extras.clear();
            owner = wanted.line();
            lengths[owner]++;
            if (step == MISSING) {
                pieces.get(owner).add(new Piece(MISSING, wanted.glyph(), wanted.spaced()));
                errors[owner]++;
                continue;
            }
            Symbol symbol = heard.get(h++);
            pieces.get(owner).add(new Piece(step, symbol.glyph(), symbol.spaced()));
            if (step == WRONG) errors[owner]++;
        }
        for (Symbol symbol : extras) {
            pieces.get(owner).add(new Piece(EXTRA, symbol.glyph(), symbol.spaced()));
            errors[owner]++;
        }
        List<Line> lines = new ArrayList<>(reference.size());
        int totalErrors = 0;
        int totalLength = 0;
        for (int i = 0; i < reference.size(); i++) {
            totalErrors += errors[i];
            totalLength += lengths[i];
            lines.add(new Line(marked(pieces.get(i)), errors[i], lengths[i], totalErrors, totalLength));
        }
        return new LyricsComparison(List.copyOf(lines));
    }

    @Nullable
    public Line line(int index) {
        return index < 0 || index >= lines.size() ? null : lines.get(index);
    }

    public int totalErrors() {
        return lines.isEmpty() ? 0 : lines.getLast().totalErrors();
    }

    public int totalLength() {
        return lines.isEmpty() ? 0 : lines.getLast().totalLength();
    }

    public String total() {
        return percent(totalErrors(), totalLength());
    }

    static String percent(int errors, int length) {
        if (length <= 0) return NO_SCORE;
        return String.format(Locale.ROOT, "%.1f%%", 100.0 * errors / length);
    }

    private static int lastWordStart(List<Symbol> extras) {
        for (int k = extras.size() - 1; k >= 0; k--) {
            if (extras.get(k).spaced()) return k;
        }
        return extras.size();
    }

    private static List<Symbol> symbols(List<LyricLine> lines) {
        List<Symbol> symbols = new ArrayList<>();
        for (int line = 0; line < lines.size(); line++) {
            String text = Normalizer.normalize(lines.get(line).text(), Normalizer.Form.NFKC);
            boolean spaced = true;
            int first = symbols.size();
            for (int i = 0; i < text.length(); ) {
                int raw = text.codePointAt(i);
                i += Character.charCount(raw);
                if (counts(raw)) {
                    symbols.add(new Symbol(Character.toLowerCase(raw), Character.toString(raw), spaced, line));
                    spaced = false;
                } else if (KEPT_PUNCTUATION.indexOf(raw) >= 0 && symbols.size() > first && !spaced) {
                    Symbol last = symbols.removeLast();
                    symbols.add(new Symbol(last.codePoint(), last.glyph() + Character.toString(raw), last.spaced(), line));
                } else {
                    spaced = true;
                }
            }
        }
        return symbols;
    }

    private static boolean counts(int codePoint) {
        if (Character.isLetterOrDigit(codePoint)) return true;
        int type = Character.getType(codePoint);
        return type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER;
    }

    private static byte[] align(List<Symbol> expected, List<Symbol> heard) {
        int rows = expected.size();
        int columns = heard.size();
        int width = columns + 1;
        byte[] chosen = new byte[(rows + 1) * width];
        int[] previous = new int[width];
        int[] current = new int[width];
        for (int j = 1; j <= columns; j++) {
            previous[j] = j;
            chosen[j] = EXTRA;
        }
        for (int i = 1; i <= rows; i++) {
            int wanted = expected.get(i - 1).codePoint();
            current[0] = i;
            chosen[i * width] = MISSING;
            for (int j = 1; j <= columns; j++) {
                boolean same = wanted == heard.get(j - 1).codePoint();
                int best = previous[j - 1] + (same ? 0 : 1);
                byte step = same ? SAME : WRONG;
                if (previous[j] + 1 < best) {
                    best = previous[j] + 1;
                    step = MISSING;
                }
                if (current[j - 1] + 1 < best) {
                    best = current[j - 1] + 1;
                    step = EXTRA;
                }
                current[j] = best;
                chosen[i * width + j] = step;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        byte[] reversed = new byte[rows + columns];
        int count = 0;
        int i = rows;
        int j = columns;
        while (i > 0 || j > 0) {
            byte step = chosen[i * width + j];
            reversed[count++] = step;
            if (step != EXTRA) i--;
            if (step != MISSING) j--;
        }
        byte[] steps = new byte[count];
        for (int k = 0; k < count; k++) steps[k] = reversed[count - 1 - k];
        return steps;
    }

    private static String marked(List<Piece> pieces) {
        StringBuilder text = new StringBuilder();
        byte style = SAME;
        int shown = 0;
        for (Piece piece : pieces) {
            if (piece.glyph().isEmpty()) continue;
            if (shown == MAX_MARKED) {
                text.append(closing(style)).append(CUT);
                return text.toString();
            }
            byte wanted = piece.kind() == EXTRA ? WRONG : piece.kind();
            boolean gap = piece.spaced() && shown > 0;
            if (gap || wanted != style) {
                text.append(closing(style));
                if (gap) text.append(' ');
                text.append(opening(wanted));
                style = wanted;
            }
            text.append(piece.glyph());
            shown++;
        }
        return text.append(closing(style)).toString();
    }

    private static String opening(byte style) {
        if (style == WRONG) return WRONG_OPEN;
        return style == MISSING ? MISSING_MARK : "";
    }

    private static String closing(byte style) {
        if (style == WRONG) return WRONG_CLOSE;
        return style == MISSING ? MISSING_MARK : "";
    }
}
