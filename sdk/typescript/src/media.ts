export const MEDIA_SAMPLE_RATE = 16_000;
export const MEDIA_FRAME_DURATION_MS = 20;
export const MEDIA_FRAME_BYTES = (MEDIA_SAMPLE_RATE * MEDIA_FRAME_DURATION_MS) / 1000 * 2;

export type MediaStopReason = "ended" | "remote_stop" | "transport_lost" | "takeover";
export type MediaErrorCode = "invalid_message" | "stream_mismatch" | "audio_unavailable" | "backpressure";

export type ParsedMediaEvent =
  | { event: "connected"; stream_id: string; version: 1 }
  | {
      event: "start";
      stream_id: string;
      call_id: string;
      encoding: "pcm_s16le";
      channels: 1;
      sample_rate: 16000;
      frame_duration_ms: 20;
    }
  | { event: "media"; stream_id: string; sequence: number; timestamp_ms: number; payload: string; pcm: Uint8Array }
  | { event: "clear"; stream_id: string }
  | { event: "stop"; stream_id: string; reason: MediaStopReason }
  | { event: "error"; stream_id: string; code: MediaErrorCode };

export interface MediaSocketLike {
  send(data: string): void;
}

export interface EncodeMediaOptions {
  streamId: string;
  startSequence?: number;
  startTimestampMs?: number;
}

/** Extract raw 16 kHz mono 16-bit PCM bytes from a RIFF/WAV container. */
export function pcmFromWav(wav: Uint8Array): Uint8Array {
  if (wav.byteLength < 44) throw new RangeError("WAV buffer is too short");
  const view = new DataView(wav.buffer, wav.byteOffset, wav.byteLength);
  const tag = (offset: number) =>
    String.fromCharCode(wav[offset], wav[offset + 1], wav[offset + 2], wav[offset + 3]);
  if (tag(0) !== "RIFF" || tag(8) !== "WAVE") {
    throw new TypeError("Expected a RIFF/WAVE audio buffer");
  }
  let offset = 12;
  let audioFormat = 0;
  let channels = 0;
  let sampleRate = 0;
  let bitsPerSample = 0;
  while (offset + 8 <= wav.byteLength) {
    const id = tag(offset);
    const size = view.getUint32(offset + 4, true);
    const body = offset + 8;
    if (id === "fmt " && body + 16 <= wav.byteLength) {
      audioFormat = view.getUint16(body, true);
      channels = view.getUint16(body + 2, true);
      sampleRate = view.getUint32(body + 4, true);
      bitsPerSample = view.getUint16(body + 14, true);
    } else if (id === "data") {
      if (audioFormat !== 1 || channels !== 1 || sampleRate !== MEDIA_SAMPLE_RATE || bitsPerSample !== 16) {
        throw new TypeError("Dialo media requires 16 kHz mono 16-bit PCM WAV audio");
      }
      const end = Math.min(wav.byteLength, body + size);
      return wav.subarray(body, end);
    }
    offset = body + size + (size % 2);
  }
  throw new TypeError("WAV data chunk not found");
}

function base64ToBytes(payload: string): Uint8Array {
  const binary = atob(payload);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary);
}

/** Parse one Dialo media JSON frame and decode base64 PCM audio on `media` events. */
export function parseMediaEvent(raw: string): ParsedMediaEvent {
  const msg = JSON.parse(raw) as Record<string, unknown>;
  if (!msg || typeof msg.event !== "string" || typeof msg.stream_id !== "string") {
    throw new TypeError("Invalid Dialo media event");
  }
  if (msg.event === "media") {
    if (typeof msg.payload !== "string" || typeof msg.sequence !== "number" || typeof msg.timestamp_ms !== "number") {
      throw new TypeError("Invalid Dialo media frame");
    }
    const pcm = base64ToBytes(msg.payload);
    if (pcm.byteLength !== MEDIA_FRAME_BYTES) {
      throw new RangeError(`Expected ${MEDIA_FRAME_BYTES}-byte PCM frame`);
    }
    return {
      event: "media",
      stream_id: msg.stream_id,
      sequence: msg.sequence,
      timestamp_ms: msg.timestamp_ms,
      payload: msg.payload,
      pcm,
    };
  }
  return msg as ParsedMediaEvent;
}

/** Slice arbitrary PCM bytes into 20 ms (640-byte) Dialo `media` JSON messages. */
export function encodeMediaFrames(pcm: Uint8Array, options: EncodeMediaOptions): string[] {
  const frames: string[] = [];
  let sequence = options.startSequence ?? 0;
  let timestampMs = options.startTimestampMs ?? sequence * MEDIA_FRAME_DURATION_MS;
  for (let offset = 0; offset < pcm.byteLength; offset += MEDIA_FRAME_BYTES) {
    const slice = pcm.subarray(offset, Math.min(pcm.byteLength, offset + MEDIA_FRAME_BYTES));
    const frame = slice.byteLength === MEDIA_FRAME_BYTES
      ? slice
      : (() => {
          const padded = new Uint8Array(MEDIA_FRAME_BYTES);
          padded.set(slice);
          return padded;
        })();
    frames.push(
      JSON.stringify({
        event: "media",
        stream_id: options.streamId,
        sequence,
        timestamp_ms: timestampMs,
        payload: bytesToBase64(frame),
      }),
    );
    sequence += 1;
    timestampMs += MEDIA_FRAME_DURATION_MS;
  }
  return frames;
}

/** Stateful helper for a bidirectional `external_media` WebSocket session. */
export class DialoMediaStream {
  streamId: string | undefined;
  callId: string | undefined;
  private sequence = 0;
  private timestampMs = 0;

  constructor(private readonly socket: MediaSocketLike) {}

  handleMessage(raw: string): ParsedMediaEvent {
    const parsed = parseMediaEvent(raw);
    this.streamId = parsed.stream_id;
    if (parsed.event === "start") this.callId = parsed.call_id;
    return parsed;
  }

  sendAudio(pcm: Uint8Array): number {
    if (!this.streamId) {
      throw new Error("Stream ID is not initialized yet; handle the connected/start event first");
    }
    const frames = encodeMediaFrames(pcm, {
      streamId: this.streamId,
      startSequence: this.sequence,
      startTimestampMs: this.timestampMs,
    });
    for (const msg of frames) this.socket.send(msg);
    this.sequence += frames.length;
    this.timestampMs += frames.length * MEDIA_FRAME_DURATION_MS;
    return frames.length;
  }

  sendWav(wav: Uint8Array): number {
    return this.sendAudio(pcmFromWav(wav));
  }

  sendClear(): void {
    if (!this.streamId) return;
    this.socket.send(JSON.stringify({ event: "clear", stream_id: this.streamId }));
  }

  sendStop(reason: MediaStopReason = "remote_stop"): void {
    if (!this.streamId) return;
    this.socket.send(JSON.stringify({ event: "stop", stream_id: this.streamId, reason }));
  }
}
