# Video Player Stall Fix Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** In-bubble playback never freezes, loops the seek bar or fails to finish when the audio track is shorter than the video, starts late, or stream timestamps do not start at 0; audio-only items play in real time even without an audio device.

**Architecture:** Extract the master clock from `VideoPlayer.clock()` into a pure, FX-free and native-free `MediaClock` that is monotonic, ignores the audio line while it is starved, free-runs on wall time bounded by the newest decoded frame, and rebases when audio returns. `VideoPlayer` feeds it line position, a starved flag and the queue ceiling, and normalises all frame timestamps to the container start time. Audio with no output line is paced by the same clock instead of being discarded at decode speed.

**Tech Stack:** Java 17+, JavaFX, JavaCV 1.5.11 / FFmpeg 7.1, Java Sound, JUnit 5, Maven.

**Spec:** diagnosis report 2026-11-28 (`target/diag-video/REPORT.md`, sections 1-6; not tracked in git — its findings are summarised below) and `docs/superpowers/specs/2026-11-28-in-app-video-player-design.md` (A/V sync on the audio clock, wall clock when there is no audio track).

## Diagnosis summary (verified 2026-11-28, Windows 11, JDK 24, DirectSound line)

- **RC1 — clock trusts a starved line** (`VideoPlayer.java:334-344` at `07f0920`; now `clock()` near the end of the file). When no audio is written for ~1 s, `SourceDataLine.getMicrosecondPosition()` holds, then drops back by up to one buffer (~1 s) and cycles. `clock()` treats the change as progress → clock goes backwards → head frame is "in the future" (`WAIT`) → queue sits at `MAX_QUEUED_FRAMES` (30) so nothing is demuxed → no audio is written → line stays starved: permanent stall, seek bar loops, decoder never released.
- Reproduced RED 3/3: `min-v3s-a0.5s.mp4` (3 s video, 0.5 s AAC) `finished=false backwardJumps=6`; control with 3 s audio GREEN. Also RED: audio ending 1.5 s early, audio starting 1.2 s / 2 s late. GREEN: gaps of 200-500 ms, normal H.264/HEVC/VP9 clips.
- **Timestamp origin** (`VideoPlayer.java` `clockMicros`/`wallBase` start at 0 while frame timestamps start at the container `start_time`): `ts-offset10s.mp4` freezes on the poster.
- **No audio line** (`lineFailed`): `appendAudio` discards samples, nothing paces decoding, a 5 s audio-only file "finishes" in 0.05 s.
- **Refuted:** the 100 ms late-frame drop rule as the cause (`dropped=0` in every stall). But an unbounded free-running clock makes it real (`shown=4 dropped=76` with a slow decoder), hence the ceiling.
- Counterfactual "v3" (free-run bounded by the newest queued frame, unbounded only at EOF with an empty queue, rebase `audioBase` when audio returns) turned every gap clip GREEN and left slow-decoder behaviour unchanged.
- Probes and clips to reuse as a manual/differential check: `target/diag-video/src/{MinProbe,EndProbe,LineProbe,NoLineProbe,Gen}.java`, `target/diag-video/clips/*.mp4` (run from `target/diag-video` with `CP="$(cat fullcp.txt)"; java -cp "classes;$CP" MinProbe <clips>`). `mvn clean` deletes them; tests must not depend on them.

## Global Constraints

- `VideoPlayer`'s public API and threading contract stay as they are (public methods on the FX thread, never block; decode work on `media-decode` threads under `decodeLock`).
- The position published to the UI never decreases during playback; it only jumps on `seek`/`play`-after-end.
- `MediaTiming.DROP_AFTER_MICROS = 100_000` and `MAX_QUEUED_FRAMES = 30` keep their values.
- No new dependencies. Code comments and commit messages in English. `mvn -q test` green after each task.
- Tests that need a real audio output line use `Assumptions.assumeTrue(<a SourceDataLine for the fixture format can be opened>)`, so they skip (not pass vacuously) on machines without a sound device.

## Review Focus

- A slow decoder (frames decoded slower than real time) must still show a moving picture: the free-running clock may never outrun the newest decoded frame.
- Seek during starvation and pause/resume during starvation: clock lands on the seek target and does not jump when audio resumes.
- Normal clips with matching audio: A/V sync unchanged (clock still follows the line when it is not starved).
- Audio line opened but the device position stays at 0 for a while after `start()` (driver start-up): clock must not run ahead of buffered audio by more than the starvation rules allow.
- Video-only files: unchanged wall-clock behaviour (`videoWithoutAudioPlaysOnWallClock` keeps passing).

---

### Task 1: Pure `MediaClock`

**Files:**
- Create: `src/main/java/com/example/securechat/gui/MediaClock.java`
- Test: `src/test/java/com/example/securechat/gui/MediaClockTest.java`

**Interfaces:**
- Produces (package-private, not thread-safe; owned by the decode thread):
  - `MediaClock(LongSupplier nanoTime)`
  - `void reset(long positionMicros)` — seek/play start: clock = position, wall base = now, forget line state.
  - `void lineOpened(long linePositionMicros)` — anchors the line so that `linePosition + base == current clock`.
  - `long tick(long linePositionMicros, boolean lineStarved, long ceilingMicros)` — with a line.
  - `long tickWithoutLine(long ceilingMicros)` — wall clock only.
  - `long now()` — last value returned.
  - Constant: pass `Long.MAX_VALUE` as `ceilingMicros` for "unbounded" (EOF with an empty queue).

**Rules the tests pin:**
1. Without a line: `clock = base + elapsedWall`, capped at `ceiling`.
2. Line not starved: `candidate = linePosition + base`; `clock = max(previous, candidate)`.
3. Line starved: ignore `linePosition`; `clock = min(previous + elapsedWallSinceLastTick, ceiling)`, never below `previous`.
4. First non-starved tick after a starved stretch: rebase `base = clock - linePosition` (no jump either way).
5. Never decreases except via `reset`.

- [ ] **Step 1: Write failing tests** (fake `nanoTime` you advance by hand):
  - `wallClockAdvancesAndRespectsCeiling`: reset(0); +500 ms → `tickWithoutLine(MAX)` = 500_000; +1 s with ceiling 1_200_000 → 1_200_000.
  - `followsLineWhenFed`: lineOpened(0); feed positions 0, 100_000, 200_000 not starved → 0, 100_000, 200_000.
  - `starvedWrapNeverGoesBackwards`: replay the measured sequence `920_000, 1_000_000 (×several, starved), 0, 101_000, …` with `lineStarved=true` from the first hold; assert the returned clock is non-decreasing over the whole sequence.
  - `starvedFreeRunReachesFrameTwoSecondsAhead`: starved, ceiling 3_000_000, advance wall 2.5 s in 10 ms steps → clock ≥ 2_500_000 and ≤ 3_000_000.
  - `starvedFreeRunStopsAtNewestFrame`: starved, ceiling 1_200_000, advance 5 s → 1_200_000.
  - `rebaseWhenAudioReturns`: clock at 2_000_000 after starvation; next tick not starved with linePosition 50_000 → 2_000_000 (no jump); then linePosition 150_000 → 2_100_000.
  - `resetAllowsBackwardsSeek`: clock 3_000_000; reset(500_000) → `now()` = 500_000.
- [ ] **Step 2: Run** `mvn -q test -Dtest=MediaClockTest` → FAIL (class missing).
- [ ] **Step 3: Implement** `MediaClock` to the rules above.
- [ ] **Step 4: Run** `mvn -q test -Dtest=MediaClockTest` → PASS; then `mvn -q test` → PASS.
- [ ] **Step 5: Commit** `feat: add monotonic media clock that survives audio starvation`.

### Task 2: Use `MediaClock` in `VideoPlayer` + gap fixtures

**Files:**
- Modify: `src/main/java/com/example/securechat/gui/VideoPlayer.java` (`clock()`, `audioDrained()`, `openLine()`, `seekTo()`, `playLoop()`; remove `STALL_NANOS`, `lastAudio`, `lastAudioNanos`, `audioBase`, `wallBase`, `wallStartNanos` in favour of the clock)
- Modify: `src/test/java/com/example/securechat/gui/MediaFixtures.java`
- Test: `src/test/java/com/example/securechat/gui/VideoPlayerTest.java`

**Interfaces:**
- Consumes: `MediaClock` (Task 1).
- Produces: `MediaFixtures.mp4(Path dir, double videoSeconds, double audioStartSeconds, double audioEndSeconds)` — MPEG-4 video for `videoSeconds`, AAC tone only within `[audioStartSeconds, audioEndSeconds)` (no audio packets outside it). Existing `mp4(dir, video, audio, seconds)` delegates. (`target/diag-video/src/Gen.java` shows how the diagnosis clips were made.)

- [ ] **Step 1: Write failing tests** in `VideoPlayerTest` (skip via assumption when no audio line):
  - `audioShorterThanVideoFinishes`: fixture 3 s video, audio 0–0.5 s; play; within 8 s `playing` becomes false and position == duration; sampled position (every 20 ms) never decreases.
  - `lateAudioStillFinishes`: fixture 3 s video, audio 1.5–3 s; same assertions.
  - `pictureKeepsMovingWhileAudioIsMissing`: fixture 3 s video, audio 0–0.5 s; between t≈1.5 s and t≈2.5 s of playback the center pixel changes at least once (fixture frames must differ over time — extend the fixture's pattern if needed).
- [ ] **Step 2: Run** `mvn -q test -Dtest=VideoPlayerTest` → the new tests FAIL (time out / position decreases), existing ones pass.
- [ ] **Step 3: Implement**
  - Starved = `line.available() >= line.getBufferSize()` (nothing buffered).
  - Ceiling = timestamp of the newest queued frame (`queued.peekLast().timestamp`) when the queue is non-empty; `Long.MAX_VALUE` when `eof && queued.isEmpty()`; when the queue is empty but not at EOF, the current clock (wait for the decoder).
  - `seekTo` / `playLoop` start / resume call `reset`; `openLine` calls `lineOpened` with the line's current position.
  - `audioDrained()` = no line, or starved and `eof` — drop the 60 ms stall heuristic.
- [ ] **Step 4: Run** `mvn -q test -Dtest=VideoPlayerTest,MediaBubblesPlaybackTest,MediaClockTest` → PASS; then `mvn -q test` → PASS.
- [ ] **Step 5: Differential check (if `target/diag-video` still exists):** package once (`mvn -q package -DskipTests`), rebuild the probes against `target/classes`, run `MinProbe clips/min-v3s-a0.5s.mp4 clips/min-control-a3s.mp4` and `EndProbe` on `tail-1500ms.mp4 late-1200ms.mp4 audio-late2s.mp4 hevc-1080p30.mov fragmented.mp4` → all GREEN. Record output in the report; if the folder is gone, say so.
- [ ] **Step 6: Commit** `fix: keep playback moving when the audio track is shorter or starts late`.

### Task 3: Normalise stream start time

**Files:**
- Modify: `src/main/java/com/example/securechat/gui/VideoPlayer.java`, `src/test/java/com/example/securechat/gui/MediaFixtures.java`
- Test: `src/test/java/com/example/securechat/gui/VideoPlayerTest.java`

**Interfaces:**
- Consumes: Task 2's clock wiring.
- Produces: `MediaFixtures.mp4WithStartOffset(Path dir, int seconds, long offsetMicros)` (all packet timestamps shifted by `offsetMicros`, e.g. via `recorder.setTimestamp` / `avoid_negative_ts`-free muxing); a private `startMicros` in `VideoPlayer` read from `grabber.getFormatContext().start_time()` (0 when `AV_NOPTS_VALUE`).

- [ ] **Step 1: Failing test** `offsetTimestampsPlayAndFinish`: fixture 3 s with a 10 s offset; poster opens; play; position advances past 1 s within 3 s and the item finishes with position == duration; `seek(1_500_000)` lands near 1.5 s (±0.3 s).
- [ ] **Step 2: Run** → FAIL (freezes on the poster).
- [ ] **Step 3: Implement:** subtract `startMicros` from every frame timestamp used for scheduling and from seek targets passed to the grabber (add it back for `setTimestamp`); duration stays `getLengthInTime()`.
- [ ] **Step 4: Run** `VideoPlayerTest` then `mvn -q test` → PASS.
- [ ] **Step 5: Commit** `fix: play media whose timestamps do not start at zero`.

### Task 4: Pace audio when there is no output line

**Files:**
- Modify: `src/main/java/com/example/securechat/gui/VideoPlayer.java`
- Test: `src/test/java/com/example/securechat/gui/VideoPlayerTest.java`

**Interfaces:**
- Produces: package-private test hook `static void forceNoAudioLineForTests(boolean)` (or an equivalent package-private factory seam) so tests can simulate `lineFailed` deterministically; production default unchanged.

- [ ] **Step 1: Failing tests** with the hook on:
  - `audioOnlyWithoutLinePlaysInRealTime`: 2 s audio-only fixture; play; after 0.5 s `playing` is still true and 0.3 s ≤ position ≤ 0.8 s; finishes after ≥ 1.8 s.
  - `videoWithoutLineKeepsWallClock`: 3 s A/V fixture; plays and finishes in 2.7–4 s.
- [ ] **Step 2: Run** → FAIL (finishes in ~0.05 s).
- [ ] **Step 3: Implement:** when `line == null`, drop the samples but remember the newest decoded audio timestamp; do not grab the next frame while that timestamp is more than ~200 ms ahead of `clock.tickWithoutLine(...)`, so decoding is paced by the wall clock instead of running to EOF. For audio-only items the ceiling passed to `tickWithoutLine` is `Long.MAX_VALUE` until EOF (there are no frames to wait for). Retry `openLine()` on the next `play()` (reset `lineFailed` there).
- [ ] **Step 4: Run** `VideoPlayerTest` then `mvn -q test` → PASS.
- [ ] **Step 5: Commit** `fix: play audio in real time when no output device is available`.

---

## Out of scope (separate plan if wanted)

- Black poster for fade-in videos (`VideoPlayer.open` takes frame 0).
- Late-audio A/V sync by audio frame timestamps (Task 2 keeps the picture moving and finishing; exact lip-sync after a late start is not measured).
- Error logging in `MediaBubbles` / `VideoPlayer` (swallowed `failure`), dedicated media executor for poster opens, `javafx-media` dependency cleanup.
