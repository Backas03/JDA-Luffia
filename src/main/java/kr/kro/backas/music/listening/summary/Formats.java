package kr.kro.backas.music.listening.summary;

final class Formats {

    private Formats() {
    }

    static String duration(long ms) {
        long minutes = ms / 60_000;
        if (minutes < 60) return minutes + "분";
        return minutes / 60 + "시간 " + String.format("%02d", minutes % 60) + "분";
    }

    static String seconds(long ms) {
        long seconds = Math.round(ms / 1000.0);
        return seconds < 60 ? seconds + "초" : seconds / 60 + "분 " + seconds % 60 + "초";
    }

    static String hour(int hour) {
        if (hour < 6) return "새벽 " + hour + "시";
        if (hour < 12) return "오전 " + hour + "시";
        if (hour == 12) return "낮 12시";
        if (hour < 18) return "오후 " + (hour - 12) + "시";
        if (hour < 21) return "저녁 " + (hour - 12) + "시";
        return "밤 " + (hour - 12) + "시";
    }

    static String timeOfDay(int hour) {
        if (hour < 6) return "새벽";
        if (hour < 12) return "아침";
        if (hour < 18) return "낮";
        if (hour < 21) return "저녁";
        return "밤";
    }

    static String count(long value) {
        return String.format("%,d", value);
    }
}
