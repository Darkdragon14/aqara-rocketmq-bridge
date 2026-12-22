package darkdragon.aqara.bridge.web;

import darkdragon.aqara.bridge.config.BridgeProperties;
import darkdragon.aqara.bridge.model.HealthResponse;
import darkdragon.aqara.bridge.mq.RocketMqHealth;
import darkdragon.aqara.bridge.mq.RocketMqMessageParser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class HealthController {

    private final BridgeProperties bridgeProperties;
    private final RocketMqHealth rocketMqHealth;

    public HealthController(BridgeProperties bridgeProperties, RocketMqHealth rocketMqHealth) {
        this.bridgeProperties = bridgeProperties;
        this.rocketMqHealth = rocketMqHealth;
    }

    @GetMapping("/health")
    public HealthResponse health() {
        boolean started = bridgeProperties.isRocketmqEnabled() && rocketMqHealth.isStarted();
        String status = bridgeProperties.isRocketmqEnabled()
                ? (started ? "up" : rocketMqHealth.isFailed() ? "error" : "starting")
                : "degraded";

        return new HealthResponse(
                status,
                bridgeProperties.isRocketmqEnabled(),
                started,
                rocketMqHealth.isConsumerRegistered(),
                rocketMqHealth.getAssignedQueueCount(),
                rocketMqHealth.getLastMessageAt(),
                rocketMqHealth.getLastRawMessageAt(),
                rocketMqHealth.getLastParsedMessageAt(),
                rocketMqHealth.getLastPublishedEventAt(),
                rocketMqHealth.getRawMessageCount(),
                rocketMqHealth.getParsedMessageCount(),
                rocketMqHealth.getPublishedEventCount(),
                rocketMqHealth.getIgnoredMessageCount(),
                rocketMqHealth.getProcessingErrorCount(),
                rocketMqHealth.getLastMessageType(),
                rocketMqHealth.getLastIgnoredReason(),
                bridgeProperties.getBridgePublicUrl(),
                bridgeProperties.getMqNamesrvAddr(),
                rocketMqHealth.getLastError(),
                List.of("resource_report", "spec_report", RocketMqMessageParser.RAW_MESSAGE_TYPE),
                bridgeProperties.getHeartbeatIntervalSeconds()
        );
    }
}
