package kr.kro.backas.music.listening.summary;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PeriodTest {

    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 11, 15, 0, 0, 0, Period.ZONE);

    private static long day(int year, int month, int day) {
        return LocalDate.of(year, month, day).atStartOfDay(Period.ZONE).toInstant().toEpochMilli();
    }

    @Test
    void lastMonthCoversTheWholePreviousMonth() {
        Period.Range range = Period.LAST_MONTH.range(NOW);
        assertEquals(day(2026, 11, 1), range.from());
        assertEquals(day(2026, 12, 1), range.to());
        assertEquals("11월", range.title());
        assertEquals("2026.11.01 – 11.30", range.dates());
    }

    @Test
    void recentDaysIncludeToday() {
        Period.Range range = Period.WEEK.range(NOW);
        assertEquals(day(2026, 12, 5), range.from());
        assertEquals(day(2026, 12, 12), range.to());
    }

    @Test
    void lastMonthInJanuaryIsDecemberOfThePreviousYear() {
        Period.Range range = Period.LAST_MONTH.range(ZonedDateTime.of(2027, 1, 3, 0, 0, 0, 0, Period.ZONE));
        assertEquals(day(2026, 12, 1), range.from());
        assertEquals(day(2027, 1, 1), range.to());
    }

    @Test
    void todayIsJustToday() {
        Period.Range range = Period.TODAY.range(NOW);
        assertEquals(day(2026, 12, 11), range.from());
        assertEquals(day(2026, 12, 12), range.to());
        assertEquals("2026.12.11", range.dates());
    }

    @Test
    void unknownKeysFallBackToTheDefault() {
        assertEquals(Period.DEFAULT, Period.of(null));
        assertEquals(Period.DEFAULT, Period.of("nope"));
        assertEquals(Period.THIS_YEAR, Period.of("year"));
    }
}
