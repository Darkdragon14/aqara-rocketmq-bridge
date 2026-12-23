package darkdragon.aqara.bridge.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import darkdragon.aqara.bridge.model.AqaraEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Component
public class PushStatistics {

    static final int MAX_RESOURCES = 1024;
    static final int MAX_MESSAGE_IDS = 10000;
    private static final int MAX_ID_LENGTH = 256;
    private static final int HISTORY_DAYS = 30;

    private final Clock clock;
    private final long started;
    private final ObjectWriter writer;
    private final MessageDigest digest;
    private final Map<String, Boolean> recentIds = new LinkedHashMap<>(128, 0.75f, true);
    private final Map<Key, Counters> resources = new LinkedHashMap<>();
    private final DailyCounts dailyMessages = new DailyCounts();
    private long rawMessageCount;
    private long duplicateMessages;
    private boolean truncated;

    @Autowired
    public PushStatistics(ObjectMapper mapper) {
        this(mapper, Clock.systemUTC());
    }

    PushStatistics(ObjectMapper mapper, Clock clock) {
        this.clock = clock;
        started = clock.millis();
        writer = mapper.writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // One lock orders concurrent deliveries and prevents partial messages in snapshots.
    public synchronized void record(RocketMqMessageParser.ParseResult message) {
        long now = clock.millis();
        LocalDate day = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate();
        rawMessageCount++;
        dailyMessages.increment(day);
        if (message == null) {
            return;
        }
        String id = message.msgId();
        if (id != null && !id.isBlank()) {
            if (id.length() > MAX_ID_LENGTH) {
                truncated = true;
            } else if (recentIds.put(id, true) != null) {
                duplicateMessages++;
            } else if (recentIds.size() > MAX_MESSAGE_IDS) {
                recentIds.remove(recentIds.keySet().iterator().next());
                truncated = true;
            }
        }
        for (AqaraEvent event : message.events()) {
            if (!validId(event.subjectId()) || !validId(event.resourceId())) {
                truncated = true;
                continue;
            }
            Key key = new Key(event.subjectId(), event.resourceId());
            if (resources.size() >= MAX_RESOURCES && !resources.containsKey(key)) {
                truncated = true;
                continue;
            }
            Counters counters = resources.computeIfAbsent(key, ignored -> new Counters(now));
            byte[] fingerprint = null;
            try {
                fingerprint = digest.digest(writer.writeValueAsBytes(event.value()));
            } catch (JsonProcessingException exception) {
                // Break the comparison chain without interrupting event delivery.
                truncated = true;
            }
            if (fingerprint != null && Arrays.equals(fingerprint, counters.previous)) {
                counters.unchanged++;
            }
            counters.previous = fingerprint;
            counters.last = Math.max(now, counters.last);
            counters.count++;
            counters.daily.increment(day);
        }
    }

    private static boolean validId(String id) {
        return id != null && id.length() <= MAX_ID_LENGTH && !id.isBlank();
    }

    @Scheduled(cron = "0 0 0 * * *", zone = "UTC")
    synchronized void expireHistory() {
        expireHistory(Instant.ofEpochMilli(clock.millis()).atZone(ZoneOffset.UTC).toLocalDate());
    }

    private void expireHistory(LocalDate today) {
        String cutoff = today.minusDays(HISTORY_DAYS - 1).toString();
        dailyMessages.expireBefore(cutoff);
        resources.values().forEach(counters -> counters.daily.expireBefore(cutoff));
    }

    public synchronized Snapshot snapshot() {
        long now = clock.millis();
        LocalDate today = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate();
        expireHistory(today);
        return new Snapshot(Math.max(0, now - started) / 1000, rawMessageCount, duplicateMessages,
                dailyMessages.snapshot(today), truncated, resources.entrySet().stream()
                .map(entry -> entry.getValue().snapshot(entry.getKey(), today))
                .toList());
    }

    public record Snapshot(long uptimeSeconds, long rawMessageCount, long duplicateMessages,
                           Map<String, Long> dailyMessages, boolean truncated, List<Resource> resources) {
    }

    public record Resource(String subjectId, String resourceId, long count, long unchanged,
                           Double averageIntervalSeconds, Map<String, Long> dailyEvents) {
    }

    private record Key(String subjectId, String resourceId) {
    }

    private static class Counters {
        final DailyCounts daily = new DailyCounts();
        final long first;
        long last;
        long count;
        long unchanged;
        byte[] previous;

        Counters(long now) {
            first = last = now;
        }

        Resource snapshot(Key key, LocalDate today) {
            Double interval = count < 2 ? null : (last - first) / 1000.0 / (count - 1);
            return new Resource(key.subjectId(), key.resourceId(), count, unchanged, interval, daily.snapshot(today));
        }
    }

    private static class DailyCounts {
        private final TreeMap<String, Long> counts = new TreeMap<>();

        void increment(LocalDate day) {
            counts.merge(day.toString(), 1L, Long::sum);
            if (counts.size() > HISTORY_DAYS) {
                counts.pollFirstEntry();
            }
        }

        void expireBefore(String cutoff) {
            counts.headMap(cutoff, false).clear();
        }

        Map<String, Long> snapshot(LocalDate today) {
            return new TreeMap<>(counts.headMap(today.toString(), true));
        }
    }
}
