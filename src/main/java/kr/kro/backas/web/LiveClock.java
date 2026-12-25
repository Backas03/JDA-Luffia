package kr.kro.backas.web;

public record LiveClock(long positionMs, long shiftMs, long nudgeMs, double speed, boolean paused) {

    static final long TOLERANCE_MS = 120;
    public static final LiveClock STOPPED = new LiveClock(0, 0, 0, 1.0, true);

    boolean continues(LiveClock earlier, long elapsedMs) {
        if (paused != earlier.paused || shiftMs != earlier.shiftMs || nudgeMs != earlier.nudgeMs || speed != earlier.speed) return false;
        double expected = earlier.positionMs + (paused ? 0 : elapsedMs * speed);
        return Math.abs(positionMs - expected) <= TOLERANCE_MS;
    }
}
