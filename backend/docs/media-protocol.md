# Dialo media protocol v1

The relay handles one cellular call media session. On the device side it
carries one 640-byte binary frame per message. Each frame represents 20 ms of
16 kHz mono signed 16-bit little-endian PCM. The relay represents the same
frame as a base64 string in a JSON message on the external connection.

Dialo sends `connected` and `start` at the beginning of the external stream.
Every event includes the same `stream_id`. The `start` event includes the
`call_id`, encoding, channel count, sample rate and frame duration.

| Event | Sender | Fields |
| --- | --- | --- |
| `connected` | Dialo | `version` |
| `start` | Dialo | `call_id`, `encoding`, `sample_rate`, `channels`, `frame_duration_ms` |
| `media` | Both | `sequence`, `timestamp_ms`, `payload` |
| `clear` | External server | `stream_id` |
| `stop` | Both | `reason` |
| `error` | External server | `code` |

Sequence numbers start at zero and increase per sender. Timestamps are
milliseconds relative to the stream. Dialo timestamps capture by sample position. The relay ignores playback frames with
sequence numbers at or below the last accepted one. A clear drops pending
Android playback frames and asks the audio helper to flush its playback buffer.
The Android queue drops its oldest pending audio when full.

The outbound connector resolves the destination to public addresses and pins
the TCP destination while checking TLS against the URL hostname. The connector
accepts WSS on port 443 and rejects redirects. The device connection still
requires an authenticated session bound to an active call before these
components are exposed through a route.
