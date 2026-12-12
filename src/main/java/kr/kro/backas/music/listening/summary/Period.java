package kr.kro.backas.music.listening.summary;

import org.jetbrains.annotations.Nullable;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

public enum Period {
    TODAY("today", "오늘"),
    WEEK("7d", "최근 7일"),
    DAYS_30("30d", "최근 30일"),
    THIS_MONTH("month", "이번 달"),
    LAST_MONTH("lastmonth", "지난달"),
    THIS_YEAR("year", "올해"),
    ALL("all", "전체");

    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    public static final Period DEFAULT = DAYS_30;
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("yyyy.MM.dd");
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("MM.dd");

    public record Range(long from, long to, String title, String dates) {
    }

    private final String key;
    private final String label;

    Period(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public String key() {
        return key;
    }

    public String label() {
        return label;
    }

    public static Period of(@Nullable String key) {
        if (key != null) {
            for (Period period : values()) {
                if (period.key.equals(key) || period.label.equals(key)) return period;
            }
        }
        return DEFAULT;
    }

    public String optionLabel(ZonedDateTime now) {
        return switch (this) {
            case THIS_MONTH -> label + " (" + now.getMonthValue() + "월)";
            case LAST_MONTH -> label + " (" + now.minusMonths(1).getMonthValue() + "월)";
            case THIS_YEAR -> label + " (" + now.getYear() + "년)";
            default -> label;
        };
    }

    public Range range(ZonedDateTime now) {
        LocalDate today = now.withZoneSameInstant(ZONE).toLocalDate();
        LocalDate start;
        LocalDate endExclusive = today.plusDays(1);
        String title;
        switch (this) {
            case TODAY -> {
                return new Range(millis(today), millis(endExclusive), label, today.format(FULL));
            }
            case WEEK -> {
                start = today.minusDays(6);
                title = label;
            }
            case DAYS_30 -> {
                start = today.minusDays(29);
                title = label;
            }
            case THIS_MONTH -> {
                start = today.withDayOfMonth(1);
                title = today.getMonthValue() + "월";
            }
            case LAST_MONTH -> {
                start = today.withDayOfMonth(1).minusMonths(1);
                endExclusive = today.withDayOfMonth(1);
                title = start.getMonthValue() + "월";
            }
            case THIS_YEAR -> {
                start = today.withDayOfYear(1);
                title = today.getYear() + "년";
            }
            default -> {
                return new Range(0, Long.MAX_VALUE, "전체 기간", "처음부터 " + today.format(FULL) + "까지");
            }
        }
        LocalDate last = endExclusive.minusDays(1);
        String dates = start.format(FULL) + " – " + (last.getYear() == start.getYear() ? last.format(SHORT) : last.format(FULL));
        return new Range(millis(start), millis(endExclusive), title, dates);
    }

    private static long millis(LocalDate date) {
        return date.atStartOfDay(ZONE).toInstant().toEpochMilli();
    }
}
