package darkdragon.aqara.bridge.model;

import com.fasterxml.jackson.annotation.JsonInclude;

public record AqaraEvent(
        String type,
        String subjectId,
        String resourceId,
        Object value,
        long time,
        int statusCode,
        TriggerSource triggerSource,
        String attach,
        String msgId,
        String openId,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer itemIndex
) {
    public static final String LOCK_DOOR_RESOURCE = "13.17.85";

    public AqaraEvent(String type, String subjectId, String resourceId, Object value, long time,
                      int statusCode, TriggerSource triggerSource, String attach, String msgId, String openId) {
        this(type, subjectId, resourceId, value, time, statusCode, triggerSource, attach, msgId, openId, null);
    }

    public record TriggerSource(
            Integer type,
            Long time,
            String id
    ) {
    }
}
