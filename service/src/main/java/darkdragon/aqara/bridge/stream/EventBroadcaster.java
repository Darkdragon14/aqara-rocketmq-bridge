package darkdragon.aqara.bridge.stream;

import darkdragon.aqara.bridge.model.AqaraEventBatch;
import darkdragon.aqara.bridge.model.AqaraEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class EventBroadcaster {

    private static final Logger LOGGER = LoggerFactory.getLogger(EventBroadcaster.class);
    private static final int HISTORY_LIMIT = 256;

    private final Object stateLock = new Object();
    private final AtomicLong cursor = new AtomicLong();
    private final ConcurrentMap<EventKey, VersionedEvent> latestEvents = new ConcurrentHashMap<>();
    private final Map<EventKey, OccurrenceHistory> histories = new HashMap<>();

    public void publish(AqaraEvent event) {
        if (isBlank(event.subjectId()) || isBlank(event.resourceId())) {
            LOGGER.debug(
                    "Ignoring Aqara event without routing key subjectId={} resourceId={} msgId={}",
                    event.subjectId(),
                    event.resourceId(),
                    event.msgId()
            );
            return;
        }
        if (event.statusCode() != 0) {
            LOGGER.debug(
                    "Ignoring failed Aqara event subjectId={} resourceId={} statusCode={} msgId={}",
                    event.subjectId(),
                    event.resourceId(),
                    event.statusCode(),
                    event.msgId()
            );
            return;
        }
        if (event.time() < 0) {
            LOGGER.debug(
                    "Ignoring Aqara event with negative timestamp subjectId={} resourceId={} time={} msgId={}",
                    event.subjectId(),
                    event.resourceId(),
                    event.time(),
                    event.msgId()
            );
            return;
        }

        synchronized (stateLock) {
            EventKey key = new EventKey(event.subjectId(), event.resourceId());
            VersionedEvent current = latestEvents.get(key);
            if (current != null && isOlder(event, current)) {
                LOGGER.debug(
                        "Ignoring stale Aqara event subjectId={} resourceId={} time={} latestTime={} msgId={}",
                        event.subjectId(),
                        event.resourceId(),
                        event.time(),
                        current.latestKnownTime(),
                        event.msgId()
                );
                return;
            }
            OccurrenceHistory history = null;
            if ("resource_report".equals(event.type()) && AqaraEvent.LOCK_DOOR_RESOURCE.equals(event.resourceId())) {
                history = histories.computeIfAbsent(key, ignored -> new OccurrenceHistory());
                if (!isBlank(event.msgId()) && history.contains(event)) {
                    return;
                }
            }
            long nextCursor = cursor.incrementAndGet();
            long latestKnownTime = current == null ? 0L : current.latestKnownTime();
            if ("spec_report".equals(event.type())) {
                latestKnownTime = Math.max(latestKnownTime, event.time());
            }
            VersionedEvent update = new VersionedEvent(nextCursor, event, latestKnownTime);
            latestEvents.put(key, update);
            if (history != null) {
                history.add(update);
            }
        }
    }

    public AqaraEventBatch snapshot() {
        synchronized (stateLock) {
            long snapshotCursor = cursor.get();
            List<AqaraEvent> events = latestEvents.values().stream()
                    .filter(versionedEvent -> versionedEvent.cursor() <= snapshotCursor)
                    .sorted(Comparator.comparingLong(VersionedEvent::cursor))
                    .map(VersionedEvent::event)
                    .toList();
            return new AqaraEventBatch("snapshot", snapshotCursor, events);
        }
    }

    public Optional<AqaraEventBatch> batchSince(long lastCursor) {
        synchronized (stateLock) {
            long batchCursor = cursor.get();
            if (batchCursor <= lastCursor) {
                return Optional.empty();
            }

            // Each SSE connection reads independently. Do not drain another client's history.
            List<VersionedEvent> updates = new ArrayList<>();
            latestEvents.forEach((key, latest) -> {
                if (latest.cursor() <= lastCursor) {
                    return;
                }
                OccurrenceHistory history = histories.get(key);
                if (history != null) {
                    history.appendSince(lastCursor, updates);
                }
                if (history == null || history.entries.getLast() != latest) {
                    updates.add(latest);
                }
            });
            List<AqaraEvent> events = updates.stream()
                    .sorted(Comparator.comparingLong(VersionedEvent::cursor))
                    .map(VersionedEvent::event)
                    .toList();

            if (events.isEmpty()) {
                return Optional.empty();
            }

            return Optional.of(new AqaraEventBatch("batch", batchCursor, events));
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private boolean isOlder(AqaraEvent candidate, VersionedEvent current) {
        return "spec_report".equals(candidate.type())
                && candidate.time() > 0
                && current.latestKnownTime() > 0
                && candidate.time() < current.latestKnownTime();
    }

    private record EventKey(String subjectId, String resourceId) {
    }

    private static final class OccurrenceHistory {
        private final ArrayDeque<VersionedEvent> entries = new ArrayDeque<>();
        private long lastEvictedCursor;

        boolean contains(AqaraEvent candidate) {
            return entries.stream().map(VersionedEvent::event).anyMatch(previous ->
                    candidate.msgId().equals(previous.msgId())
                            && candidate.time() == previous.time()
                            && Objects.equals(candidate.value(), previous.value())
                            && Objects.equals(candidate.itemIndex(), previous.itemIndex()));
        }

        void add(VersionedEvent update) {
            if (entries.size() == HISTORY_LIMIT) {
                lastEvictedCursor = entries.removeFirst().cursor();
            }
            entries.addLast(update);
        }

        void appendSince(long lastCursor, List<VersionedEvent> updates) {
            if (lastCursor < lastEvictedCursor) {
                LOGGER.warn("SSE client missed lock door events: cursor={} lastEvictedCursor={}",
                        lastCursor, lastEvictedCursor);
            }
            for (var iterator = entries.descendingIterator(); iterator.hasNext(); ) {
                VersionedEvent entry = iterator.next();
                if (entry.cursor() <= lastCursor) {
                    break;
                }
                updates.add(entry);
            }
        }
    }

    private record VersionedEvent(long cursor, AqaraEvent event, long latestKnownTime) {
    }
}
