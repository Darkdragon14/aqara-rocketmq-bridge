package darkdragon.aqara.bridge.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.fasterxml.jackson.databind.ObjectMapper;
import darkdragon.aqara.bridge.model.AqaraEvent;
import darkdragon.aqara.bridge.model.AqaraEventBatch;
import darkdragon.aqara.bridge.mq.PushStatistics;
import darkdragon.aqara.bridge.mq.RocketMqMessageParser;
import darkdragon.aqara.bridge.stream.EventBroadcaster;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "APP_ID=test-app",
        "KEY_ID=test-key",
        "APP_KEY=test-secret",
        "BRIDGE_TOKEN=test-token",
        "ROCKETMQ_ENABLED=false",
        "BRIDGE_PUBLIC_URL=https://aqara.darkdragon.fr"
})
@AutoConfigureWebTestClient
class BridgeApplicationTest {

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private EventBroadcaster eventBroadcaster;

    @Autowired
    private PushStatistics statistics;

    @Test
    void protectedPathsRejectMissingOrIncorrectCredentialsEvenAfterPathNormalization() {
        for (String path : List.of("/stats", "/stats;x=1", "/%73tats", "/stats/", "/events;x=1", "/%65vents")) {
            webTestClient.get().uri(URI.create(path)).exchange().expectStatus().isUnauthorized();
        }
        webTestClient.get().uri("/stats").header(HttpHeaders.AUTHORIZATION, "Bearer wrong")
                .exchange().expectStatus().isUnauthorized();
        webTestClient.get().uri("/stats").header(HttpHeaders.AUTHORIZATION, "Bearer test-token", "Bearer wrong")
                .exchange().expectStatus().isUnauthorized();
    }

    @Test
    void statsReturnOnlyAggregatesWithBearerToken(@Autowired RocketMqMessageParser parser,
                                                 @Autowired ObjectMapper mapper) throws Exception {
        statistics.record(parser.parseDetailed("""
                {"msgType":"resource_report","msgId":"private-id","data":[
                  {"subjectId":"sensor","resourceId":"r","statusCode":0,"value":"private-value"}]}
                """));
        String date = statistics.snapshot().dailyMessages().keySet().iterator().next();
        byte[] body = webTestClient.get().uri("/stats").header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
                .exchange().expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectBody().returnResult().getResponseBody();
        var actual = mapper.readTree(body);
        assertThat(actual.path("uptimeSeconds").isIntegralNumber()).isTrue();
        assertThat(actual).isEqualTo(mapper.readTree("""
                {"uptimeSeconds":%d,"rawMessageCount":1,"duplicateMessages":0,
                 "dailyMessages":{"%s":1},"truncated":false,
                 "resources":[{"subjectId":"sensor","resourceId":"r","count":1,"unchanged":0,
                 "averageIntervalSeconds":null,"dailyEvents":{"%s":1}}]}
                """.formatted(actual.path("uptimeSeconds").longValue(), date, date)));
    }

    @Test
    void healthIncludesPublicUrlWithoutTopic() {
        webTestClient.get()
                .uri("/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.publicUrl").isEqualTo("https://aqara.darkdragon.fr")
                .jsonPath("$.topic").doesNotExist()
                .jsonPath("$.rocketmqEnabled").isEqualTo(false)
                .jsonPath("$.consumerRegistered").isEqualTo(false)
                .jsonPath("$.assignedQueueCount").isEqualTo(0)
                .jsonPath("$.capabilities[0]").isEqualTo("resource_report")
                .jsonPath("$.capabilities[1]").isEqualTo("spec_report")
                .jsonPath("$.heartbeatIntervalSeconds").isEqualTo(15);
    }

    @Test
    void eventsRequireBearerToken() {
        webTestClient.get()
                .uri("/events")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void eventsAcceptConfiguredBearerToken() {
        webTestClient.get()
                .uri("/events")
                .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.CONTENT_TYPE, "text/event-stream;charset=UTF-8");
    }

    @Test
    void eventsPreserveTypedTraitValues() {
        eventBroadcaster.publish(new AqaraEvent(
                "spec_report",
                "matt.u200",
                "0.BasicInformation.Reachable",
                false,
                1710000000000L,
                0,
                null,
                null,
                "typed-value",
                "open"
        ));

        AqaraEventBatch snapshot = webTestClient.get()
                .uri("/events")
                .header(HttpHeaders.AUTHORIZATION, "Bearer test-token")
                .exchange()
                .expectStatus().isOk()
                .returnResult(AqaraEventBatch.class)
                .getResponseBody()
                .blockFirst(Duration.ofSeconds(2));

        assertThat(snapshot).isNotNull();
        assertThat(snapshot.events())
                .filteredOn(event -> "typed-value".equals(event.msgId()))
                .singleElement()
                .extracting(AqaraEvent::value)
                .isEqualTo(false);
    }

    @Test
    void rocketMqLoggingUsesSlf4jAtWarnLevel() {
        assertThat(System.getProperty("rocketmq.client.logUseSlf4j")).isEqualTo("true");
        for (String loggerName : List.of("RocketmqClient", "RocketmqCommon", "RocketmqRemoting")) {
            Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
            assertThat(logger.getEffectiveLevel()).as(loggerName).isEqualTo(Level.WARN);
        }
    }

    @Test
    void rocketMqClientLoggerSelectsSlf4jBackendInFreshJvm() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(
                java,
                "-cp",
                classpath,
                RocketMqLoggingProbe.class.getName()
        ).redirectErrorStream(true).start();

        boolean finished = process.waitFor(10, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            process.waitFor();
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(finished).as(output).isTrue();
        assertThat(process.exitValue()).as(output).isZero();
        assertThat(output).contains("Slf4jLoggerFactory");
    }
}
