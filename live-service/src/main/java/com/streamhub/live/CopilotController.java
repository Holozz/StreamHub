package com.streamhub.live;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.streamhub.common.api.ApiResponse;
import com.streamhub.common.api.BusinessException;
import com.streamhub.common.api.ErrorCode;
import com.streamhub.common.api.RequestUserId;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
class CopilotController {
    private final JdbcTemplate db;
    private final String scopeToken;
    private final String syncToken;
    private final Set<String> rooms;
    @Value("${STREAMHUB_COPILOT_ENABLED:false}")
    private boolean enabled;

    CopilotController(JdbcTemplate db, @Value("${STREAMHUB_COPILOT_TOKEN:}") String scopeToken,
            @Value("${STREAMHUB_COPILOT_SYNC_TOKEN:}") String syncToken,
            @Value("${STREAMHUB_COPILOT_ROOM_IDS:}") String roomIds) {
        this.db = db;
        this.scopeToken = scopeToken;
        this.syncToken = syncToken;
        this.rooms = Arrays.stream(roomIds.split(",")).map(String::trim)
                .filter(id -> id.matches("[1-9][0-9]*")).collect(Collectors.toUnmodifiableSet());
    }

    private static void require(boolean allowed) {
        if (!allowed) throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    private void authenticate(String header, String secret) {
        require(!rooms.isEmpty() && !secret.isBlank() && !scopeToken.equals(syncToken)
                && header != null && MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8),
                ("Bearer " + secret).getBytes(StandardCharsets.UTF_8)));
    }

    record Query(String principal_id, String room_id, List<String> live_session_ids,
                 List<String> source_types, Instant as_of) {}
    record Range(String room_id, String live_session_id, String source_type, long from_ms,
                 long to_ms, Instant started_at_utc, Instant ended_at_utc) {}
    record Scope(String principal_id, String authz_version, List<Range> ranges, Instant expires_at_utc) {}
    record Message(String room_id, String live_session_id, String message_id, Instant created_at_utc, String text) {}
    record Page(List<Message> items, String next_after_id, boolean has_more, String coverage) {}

    record RoomSession(String sessionId) {}

    @GetMapping("/api/v1/live/rooms/{roomId}/copilot/session")
    ApiResponse<RoomSession> roomSession(@PathVariable("roomId") long roomId, HttpServletRequest request) {
        require(enabled);
        return ApiResponse.success(latestSession(roomId, RequestUserId.required(request)));
    }

    RoomSession latestSession(long roomId, long principalId) {
        require(rooms.contains(Long.toString(roomId))
                && !scopeToken.isBlank() && !syncToken.isBlank() && !scopeToken.equals(syncToken));
        require(Integer.valueOf(1).equals(db.queryForObject(
                "SELECT COUNT(*) FROM live_room WHERE id = ? AND anchor_id = ?",
                Integer.class, roomId, principalId)));
        var sessions = db.query("""
                SELECT id FROM live_session WHERE room_id = ?
                ORDER BY started_at DESC, id DESC LIMIT 1
                """, (rs, row) -> rs.getString("id"), roomId);
        return new RoomSession(sessions.isEmpty() ? null : sessions.get(0));
    }

    @PostMapping("/internal/copilot/v1/scope")
    ApiResponse<Scope> scope(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String header,
                             @RequestBody Query query) {
        authenticate(header, scopeToken);
        require(query.principal_id() != null && query.principal_id().matches("[1-9][0-9]{0,18}")
                && query.as_of() != null && query.live_session_ids() != null && query.source_types() != null
                && query.source_types().stream().allMatch("danmaku"::equals)
                && (query.room_id() == null || rooms.contains(query.room_id())));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant anchor = query.as_of().isBefore(now) ? query.as_of() : now;
        List<Range> ranges = db.query("""
                SELECT s.id, s.room_id, s.started_at, s.ended_at
                FROM live_session s JOIN live_room r ON r.id = s.room_id
                WHERE r.anchor_id = ? AND (? IS NULL OR r.id = ?) ORDER BY s.started_at DESC, s.id DESC
                """, (rs, i) -> {
            Instant start = rs.getTimestamp("started_at").toInstant();
            var ended = rs.getTimestamp("ended_at");
            Instant end = ended == null ? null : ended.toInstant();
            Instant cutoff = end != null && end.isBefore(anchor) ? end : anchor;
            return new Range(rs.getString("room_id"), rs.getString("id"), "danmaku", 0,
                    cutoff.toEpochMilli() - start.toEpochMilli(), start, end);
        }, Long.parseLong(query.principal_id()), query.room_id(), query.room_id()).stream()
                .filter(r -> rooms.contains(r.room_id()) && r.to_ms() > 0)
                .filter(r -> query.room_id() == null || query.room_id().equals(r.room_id()))
                .filter(r -> query.live_session_ids().isEmpty() || query.live_session_ids().contains(r.live_session_id()))
                .toList();
        require(ranges.stream().map(Range::live_session_id).toList().containsAll(query.live_session_ids()));
        return ApiResponse.success(new Scope(query.principal_id(), "owner-danmaku-v1", ranges, now.plusSeconds(60)));
    }

    @GetMapping("/internal/copilot/v1/sessions/{sessionId}/messages")
    ApiResponse<Page> messages(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String header,
            @PathVariable("sessionId") long sessionId, @RequestParam("roomId") long roomId,
            @RequestParam(value = "afterId", defaultValue = "0") long afterId,
            @RequestParam(value = "limit", defaultValue = "100") int limit) {
        authenticate(header, syncToken);
        require(rooms.contains(Long.toString(roomId)) && sessionId > 0 && afterId >= 0 && limit > 0 && limit <= 100);
        require(Integer.valueOf(1).equals(db.queryForObject(
                "SELECT COUNT(*) FROM live_session WHERE id = ? AND room_id = ?", Integer.class, sessionId, roomId)));
        // Keep the original write path intact. Never guess when two sessions overlap.
        List<Message> rows = db.query("""
                SELECT m.id, m.created_at, m.content FROM chat_message m
                JOIN live_session s ON s.room_id = m.room_id AND s.id = ?
                WHERE m.room_id = ? AND m.id > ? AND m.created_at >= s.started_at
                  AND (s.ended_at IS NULL OR m.created_at < s.ended_at)
                  AND NOT EXISTS (SELECT 1 FROM live_session other_session
                    WHERE other_session.room_id = m.room_id AND other_session.id <> s.id
                      AND m.created_at >= other_session.started_at
                      AND (other_session.ended_at IS NULL OR m.created_at < other_session.ended_at))
                ORDER BY m.id LIMIT ?
                """, (rs, i) -> new Message(Long.toString(roomId), Long.toString(sessionId),
                rs.getString("id"), rs.getTimestamp("created_at").toInstant(), rs.getString("content")),
                sessionId, roomId, afterId, limit + 1);
        List<Message> items = rows.subList(0, Math.min(limit, rows.size()));
        String next = items.isEmpty() ? Long.toString(afterId) : items.get(items.size() - 1).message_id();
        return ApiResponse.success(new Page(items, next, rows.size() > limit, "partial"));
    }
}
