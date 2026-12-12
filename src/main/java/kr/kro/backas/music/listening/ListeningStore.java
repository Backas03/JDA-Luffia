package kr.kro.backas.music.listening;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

public final class ListeningStore implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ListeningStore.class);
    static final String FILE_NAME = "listening.db";
    private static final long CLOSE_TIMEOUT_SECONDS = 3;
    private static final List<String> SCHEMA = List.of(
            "CREATE TABLE IF NOT EXISTS track ("
                    + "id INTEGER PRIMARY KEY, source TEXT NOT NULL, identifier TEXT NOT NULL, title TEXT NOT NULL,"
                    + " author TEXT NOT NULL, duration_ms INTEGER NOT NULL, uri TEXT, isrc TEXT, song_key TEXT NOT NULL,"
                    + " UNIQUE(source, identifier))",
            "CREATE INDEX IF NOT EXISTS track_song_key ON track(song_key)",
            "CREATE TABLE IF NOT EXISTS request ("
                    + "id INTEGER PRIMARY KEY, track_id INTEGER NOT NULL REFERENCES track(id), guild_id INTEGER NOT NULL,"
                    + " user_id INTEGER NOT NULL, origin TEXT NOT NULL, requested_at INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS request_user ON request(user_id)",
            "CREATE TABLE IF NOT EXISTS play ("
                    + "id INTEGER PRIMARY KEY, track_id INTEGER NOT NULL REFERENCES track(id), guild_id INTEGER NOT NULL,"
                    + " origin TEXT NOT NULL, requester_id INTEGER, started_at INTEGER NOT NULL, played_ms INTEGER NOT NULL,"
                    + " outcome TEXT NOT NULL, ended_by INTEGER, listener_count INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS play_requester ON play(requester_id)",
            "CREATE INDEX IF NOT EXISTS play_started ON play(started_at)",
            "CREATE TABLE IF NOT EXISTS play_listener ("
                    + "play_id INTEGER NOT NULL REFERENCES play(id) ON DELETE CASCADE, user_id INTEGER NOT NULL,"
                    + " listened_ms INTEGER NOT NULL, PRIMARY KEY (play_id, user_id)) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS play_listener_user ON play_listener(user_id)",
            "CREATE TABLE IF NOT EXISTS opt_out (user_id INTEGER PRIMARY KEY, since INTEGER NOT NULL)");
    private static final String TRACK_COLUMNS = "t.source, t.identifier, t.title, t.author, t.duration_ms, t.uri, t.isrc, t.song_key";

    public record Summary(boolean optedOut, int requests, int listens, long listenedMs) {
    }

    public record ListenRow(long startedAt, long listenedMs, long playedMs, String outcome, @Nullable Long endedBy,
                            String songKey, String title, String author, String source, String identifier,
                            @Nullable String uri, @Nullable String artworkUrl) {
    }

    public record Total(long userId, long listenedMs) {
    }

    public record ReportSource(List<ListenRow> rows, int requests, Set<String> newSongKeys, List<Total> guild,
                               List<Total> global) {
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    @Nullable
    private final Connection connection;
    @Nullable
    private final ExecutorService writer;
    private final Set<Long> optedOut = ConcurrentHashMap.newKeySet();

    private ListeningStore(@Nullable Connection connection) {
        this.connection = connection;
        this.writer = connection == null ? null : Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "listening-store");
            thread.setDaemon(true);
            return thread;
        });
    }

    public static ListeningStore disabled() {
        return new ListeningStore(null);
    }

    public static ListeningStore open(Path directory) {
        Path file = directory.toAbsolutePath().normalize().resolve(FILE_NAME);
        try {
            Files.createDirectories(file.getParent());
            SQLiteConfig config = new SQLiteConfig();
            config.setJournalMode(SQLiteConfig.JournalMode.WAL);
            config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
            config.enforceForeignKeys(true);
            config.setBusyTimeout(5_000);
            Connection connection = config.createConnection("jdbc:sqlite:" + file.toString().replace('\\', '/'));
            ListeningStore store = new ListeningStore(connection);
            store.prepare();
            LOGGER.info("청취 기록 저장소를 열었습니다: {} (수집 거부 {}명)", file, store.optedOut.size());
            return store;
        } catch (IOException | SQLException | RuntimeException | LinkageError e) {
            LOGGER.warn("청취 기록 저장소를 열 수 없어 수집을 끕니다: {}", file, e);
            return disabled();
        }
    }

    private void prepare() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String sql : SCHEMA) statement.execute(sql);
            if (!hasColumn(statement, "track", "artwork_url")) statement.execute("ALTER TABLE track ADD COLUMN artwork_url TEXT");
            try (ResultSet rows = statement.executeQuery("SELECT user_id FROM opt_out")) {
                while (rows.next()) optedOut.add(rows.getLong(1));
            }
        }
        connection.setAutoCommit(false);
    }

    public boolean isEnabled() {
        return connection != null;
    }

    public boolean isOptedOut(long userId) {
        return optedOut.contains(userId);
    }

    public void recordRequest(TrackRef track, long guildId, long userId, Origin origin, long requestedAt) {
        if (!isEnabled() || optedOut.contains(userId)) return;
        submit("request", db -> {
            if (optedOut.contains(userId)) return null;
            long trackId = upsertTrack(db, track);
            try (PreparedStatement insert = db.prepareStatement(
                    "INSERT INTO request(track_id, guild_id, user_id, origin, requested_at) VALUES(?, ?, ?, ?, ?)")) {
                insert.setLong(1, trackId);
                insert.setLong(2, guildId);
                insert.setLong(3, userId);
                insert.setString(4, origin.key());
                insert.setLong(5, requestedAt);
                insert.executeUpdate();
            }
            return null;
        });
    }

    public void recordPlay(PlayRecord play) {
        if (!isEnabled()) return;
        submit("play", db -> {
            long trackId = upsertTrack(db, play.track());
            long playId;
            try (PreparedStatement insert = db.prepareStatement(
                    "INSERT INTO play(track_id, guild_id, origin, requester_id, started_at, played_ms, outcome, ended_by,"
                            + " listener_count) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                insert.setLong(1, trackId);
                insert.setLong(2, play.guildId());
                insert.setString(3, play.origin().key());
                setUser(insert, 4, play.requesterId());
                insert.setLong(5, play.startedAt());
                insert.setLong(6, play.playedMs());
                insert.setString(7, play.outcome().key());
                setUser(insert, 8, play.endedBy());
                insert.setInt(9, play.listenerCount());
                insert.executeUpdate();
            }
            try (Statement statement = db.createStatement();
                 ResultSet row = statement.executeQuery("SELECT last_insert_rowid()")) {
                row.next();
                playId = row.getLong(1);
            }
            try (PreparedStatement insert = db.prepareStatement(
                    "INSERT INTO play_listener(play_id, user_id, listened_ms) VALUES(?, ?, ?)")) {
                for (Map.Entry<Long, Long> listener : play.listeners().entrySet()) {
                    if (optedOut.contains(listener.getKey())) continue;
                    insert.setLong(1, playId);
                    insert.setLong(2, listener.getKey());
                    insert.setLong(3, listener.getValue());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        });
    }

    public CompletableFuture<Void> setOptedOut(long userId, boolean out, long now) {
        if (!isEnabled()) return CompletableFuture.completedFuture(null);
        if (out) optedOut.add(userId);
        else optedOut.remove(userId);
        return submit("opt-out", db -> {
            try (PreparedStatement statement = db.prepareStatement(out
                    ? "INSERT OR IGNORE INTO opt_out(user_id, since) VALUES(?, ?)"
                    : "DELETE FROM opt_out WHERE user_id = ?")) {
                statement.setLong(1, userId);
                if (out) statement.setLong(2, now);
                statement.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<Integer> deleteUser(long userId) {
        if (!isEnabled()) return CompletableFuture.completedFuture(0);
        return submit("delete", db -> update(db, "DELETE FROM request WHERE user_id = ?", userId)
                + update(db, "DELETE FROM play_listener WHERE user_id = ?", userId)
                + update(db, "UPDATE play SET requester_id = NULL WHERE requester_id = ?", userId)
                + update(db, "UPDATE play SET ended_by = NULL WHERE ended_by = ?", userId));
    }

    public CompletableFuture<Summary> summary(long userId) {
        boolean out = optedOut.contains(userId);
        if (!isEnabled()) return CompletableFuture.completedFuture(new Summary(out, 0, 0, 0));
        return submit("summary", db -> {
            int requests;
            try (PreparedStatement query = db.prepareStatement("SELECT COUNT(*) FROM request WHERE user_id = ?")) {
                query.setLong(1, userId);
                try (ResultSet row = query.executeQuery()) {
                    row.next();
                    requests = row.getInt(1);
                }
            }
            try (PreparedStatement query = db.prepareStatement(
                    "SELECT COUNT(*), COALESCE(SUM(listened_ms), 0) FROM play_listener WHERE user_id = ?")) {
                query.setLong(1, userId);
                try (ResultSet row = query.executeQuery()) {
                    row.next();
                    return new Summary(out, requests, row.getInt(1), row.getLong(2));
                }
            }
        });
    }

    public CompletableFuture<ReportSource> report(long userId, long guildId, long from, long to) {
        if (!isEnabled()) {
            return CompletableFuture.completedFuture(new ReportSource(List.of(), 0, Set.of(), List.of(), List.of()));
        }
        return submit("report", db -> {
            List<ListenRow> rows = new ArrayList<>();
            try (PreparedStatement query = db.prepareStatement(
                    "SELECT p.started_at, pl.listened_ms, p.played_ms, p.outcome, p.ended_by, t.song_key, t.title, t.author,"
                            + " t.source, t.identifier, t.uri, t.artwork_url FROM play_listener pl"
                            + " JOIN play p ON p.id = pl.play_id JOIN track t ON t.id = p.track_id"
                            + " WHERE pl.user_id = ? AND pl.listened_ms > 0 AND p.started_at >= ? AND p.started_at < ? ORDER BY p.started_at")) {
                query.setLong(1, userId);
                query.setLong(2, from);
                query.setLong(3, to);
                try (ResultSet row = query.executeQuery()) {
                    while (row.next()) {
                        long endedBy = row.getLong(5);
                        rows.add(new ListenRow(row.getLong(1), row.getLong(2), row.getLong(3), row.getString(4),
                                row.wasNull() ? null : endedBy, row.getString(6), row.getString(7), row.getString(8),
                                row.getString(9), row.getString(10), row.getString(11), row.getString(12)));
                    }
                }
            }
            int requests;
            try (PreparedStatement query = db.prepareStatement(
                    "SELECT COUNT(*) FROM request WHERE user_id = ? AND origin = 'request' AND requested_at >= ? AND requested_at < ?")) {
                query.setLong(1, userId);
                query.setLong(2, from);
                query.setLong(3, to);
                try (ResultSet row = query.executeQuery()) {
                    row.next();
                    requests = row.getInt(1);
                }
            }
            Set<String> newSongKeys = new HashSet<>();
            if (from > 0) try (PreparedStatement query = db.prepareStatement(
                    "SELECT t.song_key FROM play_listener pl JOIN play p ON p.id = pl.play_id JOIN track t ON t.id = p.track_id"
                            + " WHERE pl.user_id = ? GROUP BY t.song_key HAVING MIN(p.started_at) >= ? AND MIN(p.started_at) < ?")) {
                query.setLong(1, userId);
                query.setLong(2, from);
                query.setLong(3, to);
                try (ResultSet row = query.executeQuery()) {
                    while (row.next()) newSongKeys.add(row.getString(1));
                }
            }
            return new ReportSource(rows, requests, newSongKeys, totals(db, guildId, from, to), totals(db, null, from, to));
        });
    }

    private List<Total> totals(Connection db, @Nullable Long guildId, long from, long to) throws SQLException {
        List<Total> totals = new ArrayList<>();
        try (PreparedStatement query = db.prepareStatement(
                "SELECT pl.user_id, SUM(pl.listened_ms) AS total FROM play_listener pl JOIN play p ON p.id = pl.play_id"
                        + " WHERE p.started_at >= ? AND p.started_at < ?" + (guildId == null ? "" : " AND p.guild_id = ?")
                        + " GROUP BY pl.user_id HAVING total > 0 ORDER BY total DESC, pl.user_id")) {
            query.setLong(1, from);
            query.setLong(2, to);
            if (guildId != null) query.setLong(3, guildId);
            try (ResultSet row = query.executeQuery()) {
                while (row.next()) {
                    long userId = row.getLong(1);
                    if (!optedOut.contains(userId)) totals.add(new Total(userId, row.getLong(2)));
                }
            }
        }
        return totals;
    }

    private static boolean hasColumn(Statement statement, String table, String column) throws SQLException {
        try (ResultSet columns = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (columns.next()) {
                if (column.equalsIgnoreCase(columns.getString("name"))) return true;
            }
        }
        return false;
    }

    public CompletableFuture<ListeningHistory> history(long userId, int limit) {
        if (!isEnabled() || optedOut.contains(userId)) return CompletableFuture.completedFuture(ListeningHistory.EMPTY);
        return submit("history", db -> {
            List<ListeningHistory.Listen> listens = new ArrayList<>();
            try (PreparedStatement query = db.prepareStatement("SELECT " + TRACK_COLUMNS
                    + ", p.started_at, l.listened_ms, p.outcome, p.ended_by FROM play_listener l"
                    + " JOIN play p ON p.id = l.play_id JOIN track t ON t.id = p.track_id"
                    + " WHERE l.user_id = ? ORDER BY l.play_id DESC LIMIT ?")) {
                query.setLong(1, userId);
                query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        Outcome outcome = parse(Outcome.class, rows.getString(11), Outcome.FINISHED);
                        long endedBy = rows.getLong(12);
                        boolean endedBySelf = !rows.wasNull() && endedBy == userId;
                        listens.add(new ListeningHistory.Listen(trackOf(rows), rows.getString(8), rows.getLong(9),
                                rows.getLong(10), outcome, outcome == Outcome.SKIPPED && endedBySelf));
                    }
                }
            }
            List<ListeningHistory.Request> requests = new ArrayList<>();
            try (PreparedStatement query = db.prepareStatement("SELECT " + TRACK_COLUMNS
                    + ", r.requested_at, r.origin FROM request r JOIN track t ON t.id = r.track_id"
                    + " WHERE r.user_id = ? ORDER BY r.id DESC LIMIT ?")) {
                query.setLong(1, userId);
                query.setInt(2, limit);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        requests.add(new ListeningHistory.Request(trackOf(rows), rows.getString(8), rows.getLong(9),
                                parse(Origin.class, rows.getString(10), Origin.REQUEST)));
                    }
                }
            }
            return new ListeningHistory(listens, requests);
        });
    }

    private static TrackRef trackOf(ResultSet rows) throws SQLException {
        return new TrackRef(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4), rows.getLong(5),
                rows.getString(6), rows.getString(7));
    }

    private static <E extends Enum<E>> E parse(Class<E> type, @Nullable String key, E fallback) {
        if (key == null) return fallback;
        try {
            return Enum.valueOf(type, key.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    private static long upsertTrack(Connection db, TrackRef track) throws SQLException {
        try (PreparedStatement upsert = db.prepareStatement(
                "INSERT INTO track(source, identifier, title, author, duration_ms, uri, isrc, song_key, artwork_url)"
                        + " VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(source, identifier) DO UPDATE SET"
                        + " title = excluded.title, author = excluded.author, duration_ms = excluded.duration_ms,"
                        + " uri = excluded.uri, isrc = COALESCE(excluded.isrc, track.isrc), song_key = excluded.song_key,"
                        + " artwork_url = COALESCE(excluded.artwork_url, track.artwork_url)")) {
            upsert.setString(1, track.source());
            upsert.setString(2, track.identifier());
            upsert.setString(3, track.title());
            upsert.setString(4, track.author());
            upsert.setLong(5, track.durationMs());
            upsert.setString(6, track.uri());
            upsert.setString(7, track.isrc());
            upsert.setString(8, track.songKey());
            upsert.setString(9, track.artworkUrl());
            upsert.executeUpdate();
        }
        try (PreparedStatement query = db.prepareStatement("SELECT id FROM track WHERE source = ? AND identifier = ?")) {
            query.setString(1, track.source());
            query.setString(2, track.identifier());
            try (ResultSet row = query.executeQuery()) {
                row.next();
                return row.getLong(1);
            }
        }
    }

    private void setUser(PreparedStatement statement, int index, @Nullable Long userId) throws SQLException {
        if (userId == null || optedOut.contains(userId)) statement.setNull(index, Types.INTEGER);
        else statement.setLong(index, userId);
    }

    private static int update(Connection db, String sql, long userId) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(sql)) {
            statement.setLong(1, userId);
            return statement.executeUpdate();
        }
    }

    private <T> CompletableFuture<T> submit(String what, Work<T> work) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            writer.execute(() -> {
                try {
                    T value = work.run(connection);
                    connection.commit();
                    result.complete(value);
                } catch (SQLException | RuntimeException e) {
                    rollback();
                    LOGGER.warn("청취 기록 저장소 작업 실패 ({})", what, e);
                    result.completeExceptionally(e);
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(e);
        }
        return result;
    }

    private void rollback() {
        try {
            connection.rollback();
        } catch (SQLException e) {
            LOGGER.debug("failed to roll back the listening store", e);
        }
    }

    @Override
    public void close() {
        if (writer == null || connection == null) return;
        writer.shutdown();
        try {
            if (!writer.awaitTermination(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.warn("청취 기록 저장이 제시간에 끝나지 않았습니다");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            connection.close();
        } catch (SQLException e) {
            LOGGER.debug("failed to close the listening store", e);
        }
    }
}
