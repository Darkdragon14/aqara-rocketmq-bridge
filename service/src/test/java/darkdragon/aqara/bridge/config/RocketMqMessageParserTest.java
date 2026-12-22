package darkdragon.aqara.bridge.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import darkdragon.aqara.bridge.model.AqaraEvent;
import darkdragon.aqara.bridge.mq.RocketMqMessageParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RocketMqMessageParserTest {

    private final RocketMqMessageParser parser = new RocketMqMessageParser(new ObjectMapper());

    @Test
    void parsesResourceReportPayload() throws Exception {
        String payload = """
                {
                  \"msgId\": \"abc\",
                  \"openId\": \"open\",
                  \"msgType\": \"resource_report\",
                  \"data\": [
                    {
                      \"subjectId\": \"lumi.xxx\",
                      \"resourceId\": \"3.51.85\",
                      \"value\": \"1\",
                      \"time\": \"1710000000000\",
                      \"statusCode\": 0,
                      \"triggerSource\": {
                        \"type\": 21,
                        \"time\": \"1710000000\",
                        \"id\": \"AL.xxx\"
                      }
                    }
                  ]
                }
                """;

        List<AqaraEvent> events = parser.parse(payload);

        assertThat(events).hasSize(1);
        AqaraEvent event = events.get(0);
        assertThat(event.type()).isEqualTo("resource_report");
        assertThat(event.subjectId()).isEqualTo("lumi.xxx");
        assertThat(event.resourceId()).isEqualTo("3.51.85");
        assertThat(event.value()).isEqualTo("1");
        assertThat(event.time()).isEqualTo(1710000000000L);
        assertThat(event.statusCode()).isZero();
        assertThat(event.msgId()).isEqualTo("abc");
        assertThat(event.openId()).isEqualTo("open");
        assertThat(event.triggerSource()).isNotNull();
        assertThat(event.triggerSource().type()).isEqualTo(21);
    }

    @Test
    void parsesTraitReportPayloadWithTypedValue() throws Exception {
        String payload = """
                {
                  "msgId": "trait-abc",
                  "openId": "open",
                  "msgType": "spec_report",
                  "data": [
                    {
                      "deviceId": "matt.u200",
                      "endpointId": "2",
                      "functionCode": "DoorLock",
                      "traitCode": "DoorState",
                      "value": true,
                      "time": "1762430871166",
                      "statusCode": 0,
                      "attach": "ha_aqara_devices"
                    }
                  ]
                }
                """;

        List<AqaraEvent> events = parser.parse(payload);

        assertThat(events).hasSize(1);
        AqaraEvent event = events.get(0);
        assertThat(event.type()).isEqualTo("spec_report");
        assertThat(event.subjectId()).isEqualTo("matt.u200");
        assertThat(event.resourceId()).isEqualTo("2.DoorLock.DoorState");
        assertThat(event.value()).isEqualTo(true);
        assertThat(event.time()).isEqualTo(1762430871166L);
        assertThat(event.attach()).isEqualTo("ha_aqara_devices");
    }

    @Test
    void relaysMessagesWithAnUnknownMsgTypeWhole() throws Exception {
        RocketMqMessageParser.ParseResult result = parser.parseDetailed("""
                {"msgType":"device_online","msgId":"m1","openId":"open","time":"1710000000000","data":[]}
                """);

        assertThat(result.messageType()).isEqualTo("device_online");
        assertThat(result.ignored()).isFalse();
        assertThat(result.ignoredReason()).isNull();
        assertThat(result.events()).hasSize(1);
        AqaraEvent event = result.events().get(0);
        assertThat(event.type()).isEqualTo("raw_message");
        assertThat(event.subjectId()).isEqualTo("unknown");
        assertThat(event.resourceId()).isEqualTo("raw_message.device_online");
        assertThat(event.time()).isEqualTo(1710000000000L);
        assertThat(event.statusCode()).isZero();
        assertThat(event.msgId()).isEqualTo("m1");
        assertThat(event.openId()).isEqualTo("open");
        assertThat(event.triggerSource()).isNull();
        assertThat(event.value()).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) event.value()).get("msgType")).isEqualTo("device_online");
    }

    @Test
    void relaysEventTypeNotificationsThatCarryNoMsgType() throws Exception {
        RocketMqMessageParser.ParseResult result = parser.parseDetailed("""
                {
                  "openId": "open",
                  "time": 1710000000123,
                  "eventType": "gateway_online",
                  "msgId": "evt-1",
                  "data": {"did": "lumi1.gateway", "time": "1710000000"}
                }
                """);

        assertThat(result.messageType()).isEqualTo("gateway_online");
        assertThat(result.events()).hasSize(1);
        AqaraEvent event = result.events().get(0);
        assertThat(event.type()).isEqualTo("raw_message");
        assertThat(event.subjectId()).isEqualTo("lumi1.gateway");
        assertThat(event.resourceId()).isEqualTo("raw_message.gateway_online");
        assertThat(event.time()).isEqualTo(1710000000123L);
        Map<?, ?> value = (Map<?, ?>) event.value();
        assertThat(value.get("eventType")).isEqualTo("gateway_online");
        assertThat(((Map<?, ?>) value.get("data")).get("did")).isEqualTo("lumi1.gateway");
    }

    @Test
    void relayedMessageKeepsEveryFieldOfATraitShapedItem() throws Exception {
        RocketMqMessageParser.ParseResult result = parser.parseDetailed("""
                {
                  "msgId": "press-1",
                  "openId": "open",
                  "time": "1710000000456",
                  "eventType": "some_future_type",
                  "data": [
                    "not an object",
                    {
                      "deviceId": "lumi3.doorbell",
                      "endpointId": 9,
                      "functionCode": "Doorbell",
                      "traitCode": "ButtonEvent",
                      "value": 1,
                      "time": 1710000000400,
                      "statusCode": 0
                    }
                  ]
                }
                """);

        AqaraEvent event = result.events().get(0);
        assertThat(event.subjectId()).isEqualTo("lumi3.doorbell");
        assertThat(event.resourceId()).isEqualTo("raw_message.some_future_type");
        Map<?, ?> value = (Map<?, ?>) event.value();
        List<?> data = (List<?>) value.get("data");
        assertThat(data).hasSize(2);
        Map<?, ?> item = (Map<?, ?>) data.get(1);
        assertThat(item.get("traitCode")).isEqualTo("ButtonEvent");
        assertThat(item.get("endpointId")).isEqualTo(9);
        assertThat(item.get("value")).isEqualTo(1);
    }

    @Test
    void relaysMessagesWithNeitherMsgTypeNorEventType() throws Exception {
        RocketMqMessageParser.ParseResult result = parser.parseDetailed("""
                {"subjectId":"lumi1.root","time":"not a number","payload":{"a":1}}
                """);

        assertThat(result.messageType()).isNull();
        AqaraEvent event = result.events().get(0);
        assertThat(event.subjectId()).isEqualTo("lumi1.root");
        assertThat(event.resourceId()).isEqualTo("raw_message.unknown");
        assertThat(event.time()).isZero();
        assertThat(event.msgId()).isNull();
    }

    @Test
    void stillIgnoresPayloadsThatAreNotJsonObjects() throws Exception {
        for (String payload : List.of("[1,2,3]", "\"text\"", "42", "null")) {
            RocketMqMessageParser.ParseResult result = parser.parseDetailed(payload);

            assertThat(result.events()).isEmpty();
            assertThat(result.ignoredReason()).isEqualTo("unsupported_msg_type");
            assertThat(result.ignored()).isTrue();
        }
    }

    @Test
    void supportedMessageTypesAreNotRelayedRaw() throws Exception {
        RocketMqMessageParser.ParseResult result = parser.parseDetailed("""
                {"msgType":"spec_report","data":[{"deviceId":"d","endpointId":"9","functionCode":"Doorbell",
                  "traitCode":"ButtonEvent","value":0,"time":"1710000000000","statusCode":0}]}
                """);

        assertThat(result.events()).hasSize(1);
        assertThat(result.events().get(0).type()).isEqualTo("spec_report");
        assertThat(result.events().get(0).resourceId()).isEqualTo("9.Doorbell.ButtonEvent");
    }

    @Test
    void reportsWhenSupportedMessagesContainNoValidEvents() throws Exception {
        RocketMqMessageParser.ParseResult result = parser.parseDetailed("""
                {"msgType":"spec_report","data":[{"statusCode":"0"}]}
                """);

        assertThat(result.messageType()).isEqualTo("spec_report");
        assertThat(result.events()).isEmpty();
        assertThat(result.ignoredReason()).isEqualTo("no_valid_events");
    }

    @Test
    void rejectsItemsWithoutAnIntegerStatusCode() throws Exception {
        String payload = """
                {
                  "msgType": "spec_report",
                  "data": [
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":1,"time":100},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":2,"time":101,"statusCode":null},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":3,"time":102,"statusCode":"0"},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":4,"time":103,"statusCode":{}},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":5,"time":104,"statusCode":0.5},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":6,"time":105,"statusCode":0}
                  ]
                }
                """;

        List<AqaraEvent> events = parser.parse(payload);

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.value()).isEqualTo(6);
            assertThat(event.time()).isEqualTo(105L);
        });
    }

    @Test
    void skipsMalformedTimestampWithoutDroppingValidNeighbors() throws Exception {
        String payload = """
                {
                  "msgType": "spec_report",
                  "data": [
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":1,"time":"100","statusCode":0},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":2,"time":"not-a-time","statusCode":0},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":3,"time":"300","statusCode":0}
                  ]
                }
                """;

        List<AqaraEvent> events = parser.parse(payload);

        assertThat(events)
                .extracting(AqaraEvent::value, AqaraEvent::time)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, 100L),
                        org.assertj.core.groups.Tuple.tuple(3, 300L)
                );
    }

    @Test
    void rejectsNegativeNumericAndTextTimestamps() throws Exception {
        String payload = """
                {
                  "msgType": "spec_report",
                  "data": [
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":1,"time":-1,"statusCode":0},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":2,"time":"-2","statusCode":0},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":3,"time":0,"statusCode":0}
                  ]
                }
                """;

        List<AqaraEvent> events = parser.parse(payload);

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.value()).isEqualTo(3);
            assertThat(event.time()).isZero();
        });
    }

    @Test
    void normalizesAbsentAndNullTimestampsWithoutDroppingValidNeighbors() throws Exception {
        String payload = """
                {
                  "msgType": "spec_report",
                  "data": [
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":1,"time":100,"statusCode":0},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":2,"statusCode":0},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":3,"time":null,"statusCode":0},
                    {"deviceId":"device","endpointId":2,"functionCode":"DoorLock","traitCode":"LockState","value":4,"time":400,"statusCode":0}
                  ]
                }
                """;

        List<AqaraEvent> events = parser.parse(payload);

        assertThat(events)
                .extracting(AqaraEvent::value, AqaraEvent::time)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, 100L),
                        org.assertj.core.groups.Tuple.tuple(2, 0L),
                        org.assertj.core.groups.Tuple.tuple(3, 0L),
                        org.assertj.core.groups.Tuple.tuple(4, 400L)
                );
    }
}
