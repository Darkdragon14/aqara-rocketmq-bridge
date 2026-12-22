package darkdragon.aqara.bridge.mq;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import darkdragon.aqara.bridge.model.AqaraEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

@Component
public class RocketMqMessageParser {

    /** Event type of a message relayed whole because its own type is not one the bridge parses. */
    public static final String RAW_MESSAGE_TYPE = "raw_message";

    private static final Logger LOGGER = LoggerFactory.getLogger(RocketMqMessageParser.class);
    private static final String UNKNOWN = "unknown";

    private final ObjectMapper objectMapper;

    public RocketMqMessageParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public List<AqaraEvent> parse(String payload) throws IOException {
        return parseDetailed(payload).events();
    }

    public ParseResult parseDetailed(String payload) throws IOException {
        JsonNode root = objectMapper.readTree(payload);
        String msgType = text(root, "msgType");
        if (!"resource_report".equals(msgType) && !"spec_report".equals(msgType)) {
            return rawMessage(root, msgType);
        }

        String msgId = text(root, "msgId");
        String openId = text(root, "openId");
        List<AqaraEvent> events = new ArrayList<>();

        JsonNode data = root.path("data");
        if (!data.isArray()) {
            return new ParseResult(msgType, List.of(), "invalid_data");
        }

        for (JsonNode item : data) {
            Integer statusCode = parseStatusCode(item.path("statusCode"));
            Long eventTime = parseLong(item.path("time"));
            if (statusCode == null || eventTime == null) {
                continue;
            }
            String subjectId;
            String resourceId;
            if ("spec_report".equals(msgType)) {
                subjectId = text(item, "deviceId");
                resourceId = traitCodePath(item);
            } else {
                subjectId = text(item, "subjectId");
                resourceId = text(item, "resourceId");
            }
            events.add(new AqaraEvent(
                    msgType,
                    subjectId,
                    resourceId,
                    "spec_report".equals(msgType) ? value(item.path("value")) : text(item, "value"),
                    eventTime,
                    statusCode,
                    parseTriggerSource(item.path("triggerSource")),
                    text(item, "attach"),
                    msgId,
                    openId
            ));
        }

        return new ParseResult(
                msgType,
                List.copyOf(events),
                events.isEmpty() ? "no_valid_events" : null
        );
    }

    public record ParseResult(String messageType, List<AqaraEvent> events, String ignoredReason) {

        public boolean ignored() {
            return events.isEmpty();
        }
    }

    /**
     * Relays a message the bridge does not parse (no msgType, or one it does not know, such as the
     * eventType notifications) as one raw_message event carrying the whole message, so the
     * integration can decide what it means instead of the bridge dropping it.
     */
    private ParseResult rawMessage(JsonNode root, String msgType) {
        if (root == null || !root.isObject()) {
            return new ParseResult(msgType, List.of(), "unsupported_msg_type");
        }

        String messageType = msgType != null ? msgType : text(root, "eventType");
        JsonNode firstItem = firstDataItem(root.path("data"));
        String subjectId = firstText(firstItem, "deviceId", "did", "subjectId");
        if (subjectId == null) {
            subjectId = firstText(root, "deviceId", "did", "subjectId");
        }
        Long time = parseLong(root.path("time"));

        LOGGER.info(
                "Relaying unrecognized Aqara message as {}: type={} keys={} data={}",
                RAW_MESSAGE_TYPE,
                messageType,
                fieldNames(root),
                describeData(root.path("data"))
        );

        AqaraEvent event = new AqaraEvent(
                RAW_MESSAGE_TYPE,
                subjectId != null ? subjectId : UNKNOWN,
                RAW_MESSAGE_TYPE + "." + (messageType != null ? messageType : UNKNOWN),
                value(root),
                time == null ? 0L : time,
                0,
                null,
                null,
                text(root, "msgId"),
                text(root, "openId")
        );
        return new ParseResult(messageType, List.of(event), null);
    }

    private JsonNode firstDataItem(JsonNode data) {
        if (data != null && data.isArray()) {
            for (JsonNode item : data) {
                if (item.isObject()) {
                    return item;
                }
            }
            return null;
        }
        return data != null && data.isObject() ? data : null;
    }

    private String firstText(JsonNode node, String... fieldNames) {
        if (node == null) {
            return null;
        }
        for (String fieldName : fieldNames) {
            String value = text(node, fieldName);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** Field names only, never values: the shape is what a log reader needs to add support. */
    private List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        if (node != null && node.isObject()) {
            for (Iterator<String> iterator = node.fieldNames(); iterator.hasNext(); ) {
                names.add(iterator.next());
            }
        }
        return names;
    }

    private String describeData(JsonNode data) {
        if (data == null || data.isMissingNode() || data.isNull()) {
            return "none";
        }
        if (data.isArray()) {
            return "array(" + data.size() + ") first=" + fieldNames(firstDataItem(data));
        }
        if (data.isObject()) {
            return "object " + fieldNames(data);
        }
        return data.getNodeType().name().toLowerCase();
    }

    private String traitCodePath(JsonNode item) {
        String endpointId = text(item, "endpointId");
        String functionCode = text(item, "functionCode");
        String traitCode = text(item, "traitCode");
        if (endpointId == null || functionCode == null || traitCode == null) {
            return null;
        }
        return String.join(".", endpointId, functionCode, traitCode);
    }

    private Object value(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        return objectMapper.convertValue(node, Object.class);
    }

    private AqaraEvent.TriggerSource parseTriggerSource(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }

        Integer type = node.hasNonNull("type") ? node.path("type").asInt() : null;
        Long time = node.hasNonNull("time") ? parseLong(node.path("time")) : null;
        String id = text(node, "id");
        return new AqaraEvent.TriggerSource(type, time, id);
    }

    private Integer parseStatusCode(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            return null;
        }
        return node.intValue();
    }

    private Long parseLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return 0L;
        }
        if (node.isIntegralNumber()) {
            if (!node.canConvertToLong()) {
                return null;
            }
            long value = node.longValue();
            return value >= 0 ? value : null;
        }
        if (!node.isTextual()) {
            return null;
        }
        String value = node.asText();
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed >= 0 ? parsed : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private String text(JsonNode node, String fieldName) {
        JsonNode value = node.path(fieldName);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }
}
