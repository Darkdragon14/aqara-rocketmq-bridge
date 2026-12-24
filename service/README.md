# Service

Spring Boot service that:

- connects to Aqara RocketMQ using `APP_ID`, `KEY_ID`, and `APP_KEY`;
- consumes `resource_report` and `spec_report` messages from the Aqara topic named after `APP_ID`;
- exposes `GET /health` and a batched SSE `GET /events` stream;
- protects `GET /events` with `BRIDGE_TOKEN`.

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

## Build

Use the Docker build in `docker/Dockerfile` if Maven is not installed locally.
