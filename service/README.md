# Service

Spring Boot service that:

- connects to Aqara RocketMQ using `APP_ID`, `KEY_ID`, and `APP_KEY`;
- consumes `resource_report` and `spec_report` messages from the Aqara topic named after `APP_ID`;
- exposes `GET /health`, a batched SSE `GET /events` stream and `GET /stats`;
- requires `Authorization: Bearer <BRIDGE_TOKEN>` for `/events` and `/stats`.

## Lock door reports

`snapshot` still contains only the last report per device/resource. For live `batch`
messages, `13.17.85` retains the last 256 occurrences per device in arrival order.
Clients read independently; a lagging client receives the retained suffix and the
bridge logs a warning if reports were lost. Reconnecting starts a new snapshot,
not a replay of the missed interval.

Within this window the bridge suppresses repeats with the same nonblank `msgId`,
`time`, value and optional `itemIndex` (zero-based position in a multi-item Aqara
message). Reports without a message ID are forwarded individually.

## Main configuration

- `APP_ID`
- `KEY_ID`
- `APP_KEY`
- `BRIDGE_TOKEN`
- `MQ_NAMESRV_ADDR`
- `BRIDGE_PUBLIC_URL`
- `BATCH_INTERVAL_MS`

`BRIDGE_PUBLIC_URL` is required and is currently reported by `/health`. Aqara messages still arrive through RocketMQ, not through callbacks to that URL.

## Push statistics

`GET /stats` returns an in-memory JSON snapshot since bridge startup. Restarting clears all counters. The response includes device and resource identifiers and activity patterns. Keep the bridge on a trusted network, use HTTPS across untrusted links, and keep the token out of URLs and logs. Responses specify `Cache-Control: no-store`. Only the exact public paths `/health`, `/actuator`, `/actuator/health` and `/actuator/info` bypass authentication.

- `uptimeSeconds` and `rawMessageCount` cover the current run. Every delivery processed by the listener counts, including ignored messages, malformed payloads and retries. These are local observations, not an authoritative Aqara quota balance.
- `duplicateMessages` counts one repeat per message with a previously seen nonblank payload `msgId`, regardless of how many events it contains. The bridge remembers the 10,000 most recently used IDs. Replays after eviction or restart can be missed.
- Each `resources` entry groups parsed events by `subjectId` and `resourceId` **before** SSE batching. `count` includes repeats, even if publishing fails. `unchanged` compares consecutive parsed values using SHA-256 fingerprints of JSON with sorted object keys. Statistics retain only the latest fingerprint per pair, never raw values. Neither fingerprints nor message IDs appear in the response.
- `averageIntervalSeconds` is `null` until the second event, then elapsed bridge time between first and last observations divided by `count - 1`. Events in one message share a timestamp. Concurrent messages are ordered by observation, not device time.
- `dailyMessages` and each resource's `dailyEvents` map UTC dates (`YYYY-MM-DD`) to counts for today and the previous 29 days, omitting zero days. Older days expire without affecting lifetime totals.
- The first 1,024 resource pairs are tracked. Identifiers are limited to 256 characters each. `truncated` stays true after message ID eviction, skipping an oversized ID or untrackable resource pair, or failing to fingerprint a value. Raw totals continue to advance.

## Build

Use the Docker build in `docker/Dockerfile` if Maven is not installed locally.
