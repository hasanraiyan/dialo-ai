import assert from "node:assert/strict";
import test from "node:test";
import {
  DialoMediaStream,
  MEDIA_FRAME_BYTES,
  encodeMediaFrames,
  parseMediaEvent,
  pcmFromWav,
} from "../dist/index.js";

function makeWav(pcm) {
  const header = Buffer.alloc(44);
  header.write("RIFF", 0);
  header.writeUInt32LE(36 + pcm.length, 4);
  header.write("WAVE", 8);
  header.write("fmt ", 12);
  header.writeUInt32LE(16, 16);
  header.writeUInt16LE(1, 20);
  header.writeUInt16LE(1, 22);
  header.writeUInt32LE(16000, 24);
  header.writeUInt32LE(32000, 28);
  header.writeUInt16LE(2, 32);
  header.writeUInt16LE(16, 34);
  header.write("data", 36);
  header.writeUInt32LE(pcm.length, 40);
  return Buffer.concat([header, pcm]);
}

test("DialoMediaStream parses start/media events and sends 20ms PCM & WAV frames", () => {
  const sent = [];
  const stream = new DialoMediaStream({ send: (data) => sent.push(data) });

  const started = stream.handleMessage(JSON.stringify({
    event: "start",
    stream_id: "s1",
    call_id: "c1",
    encoding: "pcm_s16le",
    channels: 1,
    sample_rate: 16000,
    frame_duration_ms: 20,
  }));
  assert.equal(started.event, "start");
  assert.equal(stream.streamId, "s1");
  assert.equal(stream.callId, "c1");

  const pcm = Buffer.alloc(MEDIA_FRAME_BYTES + 10, 0x2a);
  const count = stream.sendWav(makeWav(pcm));
  assert.equal(count, 2);
  assert.equal(sent.length, 2);

  const first = parseMediaEvent(sent[0]);
  const second = parseMediaEvent(sent[1]);
  assert.equal(first.event, "media");
  assert.equal(first.sequence, 0);
  assert.equal(first.timestamp_ms, 0);
  assert.equal(first.pcm.byteLength, MEDIA_FRAME_BYTES);
  assert.equal(second.event, "media");
  assert.equal(second.sequence, 1);
  assert.equal(second.timestamp_ms, 20);
  assert.equal(second.pcm.byteLength, MEDIA_FRAME_BYTES);

  stream.sendClear();
  assert.deepEqual(JSON.parse(sent[2]), { event: "clear", stream_id: "s1" });
});

test("pcmFromWav and encodeMediaFrames handle chunks cleanly", () => {
  const pcm = Buffer.alloc(MEDIA_FRAME_BYTES, 7);
  assert.deepEqual(Buffer.from(pcmFromWav(makeWav(pcm))), pcm);
  assert.equal(encodeMediaFrames(pcm, { streamId: "s2" }).length, 1);
});
