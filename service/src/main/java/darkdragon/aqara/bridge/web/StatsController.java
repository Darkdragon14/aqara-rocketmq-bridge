package darkdragon.aqara.bridge.web;

import darkdragon.aqara.bridge.mq.PushStatistics;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StatsController {

    private final PushStatistics statistics;

    public StatsController(PushStatistics statistics) {
        this.statistics = statistics;
    }

    @GetMapping("/stats")
    public ResponseEntity<PushStatistics.Snapshot> stats() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(statistics.snapshot());
    }
}
