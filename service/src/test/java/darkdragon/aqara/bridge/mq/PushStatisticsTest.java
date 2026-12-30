package darkdragon.aqara.bridge.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import darkdragon.aqara.bridge.model.AqaraEvent;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PushStatisticsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = mock(Clock.class);
    private final long start = Instant.parse("2026-01-01T23:59:59Z").toEpochMilli();

    @Test
    void countsMessagesOnceAndEventsIndividuallyAcrossUtcMidnight() throws Exception {
        when(clock.millis()).thenReturn(start);
        PushStatistics stats = new PushStatistics(mapper, clock);
        RocketMqMessageParser parser = new RocketMqMessageParser(mapper);
        var message = parser.parseDetailed("""
                {"msgType":"spec_report","msgId":"same","data":[
                 {"deviceId":"a","endpointId":"0","functionCode":"f","traitCode":"t","statusCode":0,"value":1},
                 {"deviceId":"b","endpointId":"0","functionCode":"f","traitCode":"t","statusCode":0,"value":2}]}
                """);
        stats.record(message);
        var first = stats.snapshot();
        assertThat(first.duplicateMessages()).isZero();
        assertThat(first.resources().get(0).averageIntervalSeconds()).isNull();
        when(clock.millis()).thenReturn(start + 1500);
        stats.record(message);
        stats.record(parser.parseDetailed("{\"msgType\":\"other\",\"msgId\":\"same\"}"));
        when(clock.millis()).thenReturn(start + 5000);
        stats.record(report(null, "a", "1"));
        stats.record(report(null, "c", 1));

        var snapshot = stats.snapshot();
        assertThat(snapshot.uptimeSeconds()).isEqualTo(5);
        assertThat(snapshot.rawMessageCount()).isEqualTo(5);
        assertThat(snapshot.duplicateMessages()).isEqualTo(2);
        assertThat(snapshot.dailyMessages()).isEqualTo(Map.of("2026-01-01", 1L, "2026-01-02", 4L));
        assertThat(snapshot.resources()).hasSize(3);
        assertThat(snapshot.resources().get(0)).isEqualTo(new PushStatistics.Resource(
                "a", "0.f.t", 3, 1, 2.5, Map.of("2026-01-01", 1L, "2026-01-02", 2L)));
        assertThat(snapshot.resources().get(1).averageIntervalSeconds()).isEqualTo(1.5);
        assertThat(first.dailyMessages()).hasSize(1);
    }

    @Test
    void historyExpiresEvenWhenIdleButTotalsSurvive() {
        when(clock.millis()).thenReturn(start);
        PushStatistics stats = new PushStatistics(mapper, clock);
        for (int day = 0; day <= 30; day++) {
            when(clock.millis()).thenReturn(start + Duration.ofDays(day).toMillis());
            stats.record(report(null, "a", true));
        }
        assertThat(stats.snapshot().dailyMessages()).hasSize(30).doesNotContainKey("2026-01-01");
        assertThat(stats.snapshot().resources().get(0).dailyEvents()).hasSize(30);
        when(clock.millis()).thenReturn(start + Duration.ofDays(60).toMillis());
        stats.expireHistory();
        // Moving the clock back would reveal buckets that were merely hidden.
        when(clock.millis()).thenReturn(start + Duration.ofDays(30).toMillis());
        var snapshot = stats.snapshot();
        assertThat(snapshot.dailyMessages()).isEmpty();
        assertThat(snapshot.resources().get(0).dailyEvents()).isEmpty();
        assertThat(snapshot.resources().get(0).count()).isEqualTo(31);
        assertThat(snapshot.truncated()).isFalse();
    }

    @Test
    void boundsResourceAndMessageIdTrackingWhileKeepingRawTotals() {
        PushStatistics stats = new PushStatistics(mapper);
        for (int i = 0; i <= PushStatistics.MAX_MESSAGE_IDS; i++) {
            stats.record(report("id" + i, "sensor" + i, false));
        }
        stats.record(report("id0", "sensor0", false));
        stats.record(report("id0", "sensor0", false));
        var snapshot = stats.snapshot();
        assertThat(snapshot.truncated()).isTrue();
        assertThat(snapshot.rawMessageCount()).isEqualTo(PushStatistics.MAX_MESSAGE_IDS + 3);
        assertThat(snapshot.duplicateMessages()).isOne();
        assertThat(snapshot.resources()).hasSize(PushStatistics.MAX_RESOURCES);
        assertThat(snapshot.resources().get(0).count()).isEqualTo(3);
    }

    @Test
    void concurrentMessagesAreAtomicAndObjectOrderDoesNotAffectEquality() {
        PushStatistics stats = new PushStatistics(mapper);
        var reversed = new LinkedHashMap<String, Integer>();
        reversed.put("y", 2);
        reversed.put("x", 1);
        var one = report("id", "a", reversed);
        var two = report("id", "a", new java.util.TreeMap<>(reversed));
        IntStream.range(0, 500).parallel().forEach(i -> {
            stats.record(i % 2 == 0 ? one : two);
            var snapshot = stats.snapshot();
            assertThat(snapshot.resources().get(0).count()).isEqualTo(snapshot.rawMessageCount());
        });
        var snapshot = stats.snapshot();
        assertThat(snapshot.rawMessageCount()).isEqualTo(500);
        assertThat(snapshot.duplicateMessages()).isEqualTo(499);
        assertThat(snapshot.resources().get(0).unchanged()).isEqualTo(499);
    }

    private RocketMqMessageParser.ParseResult report(String id, String subject, Object value) {
        var event = new AqaraEvent("spec_report", subject, "0.f.t", value, 0, 0, null, null, id, null);
        return new RocketMqMessageParser.ParseResult("spec_report", id, List.of(event), null);
    }
}
