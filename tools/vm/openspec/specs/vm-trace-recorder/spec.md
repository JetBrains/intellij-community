---
name: vm-trace-recorder
description: Requirements for the recorder of a scenario trace — the lane protocol, the attachments, the capture of the screen, the video and the encoders.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-trace/**
  - community/tools/vm/crates/avl-record/**
  - community/tools/vm/crates/avl-guest/src/lane/trace.rs
  - community/tools/vm/crates/avl-host-sys/src/viewer.rs
---

# vm-trace-recorder

Status: Draft
Date: 2026-12-29

## Purpose

The recorder `air-trace-record` writes a trace bundle while the lane runs. The lane sends it one JSON command per line.
The recorder takes a picture and a Swing tree at each snapshot, and it records the screen as a video.
[Trace bundle](../vm-trace-bundle/spec.md) specifies the files that it writes.

## Concepts

The lane's side is [Flow UI Scenario Traces](../../../../../../plugins/air/openspec/specs/air-docs-trace-lane/spec.md#recorder-session).

## Requirements

### Requirement: The lane protocol: A command is one line

The lane MUST write one JSON command per line.

#### Scenario: The lane sends each op, or an unknown one
- **WHEN** the lane sends each op, or an unknown one
- **THEN** the lane writes one JSON command per line to the recorder's standard input. The ops are `hello`, `scenario`,
  `span`, `end`, `snap`, `call`, `attach`, `restart` and `done`. The recorder refuses the old `driverSteps` op like any
  other unknown op.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs

### Requirement: The lane protocol: A program stays on one line

A command line MUST hold no whitespace between its tokens.

#### Scenario: The program comes from a pretty-printed document
- **WHEN** the program comes from a pretty-printed document
- **THEN** a command line holds no whitespace between its tokens. So a program that a lane reads from a pretty-printed
  suite document stays on one line. The strings of the program keep their text.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs (`a_program_from_a_pretty_printed_document_is_written_on_one_line`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_pretty_printed_suite_document_reaches_the_recorder_one_line_per_command`)

### Requirement: The lane protocol: Four commands get an ack

The lane MUST wait for an ack after `hello`, `scenario`, `snap` and `done` only.

#### Scenario: The lane sends its commands
- **WHEN** the lane sends its commands
- **THEN** the lane waits for an ack after `hello`, `scenario`, `snap` and `done` only. Every other op costs the
  scenario no time.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs

### Requirement: The lane protocol: An ack names its line

Every ack MUST name the line that it answers.

#### Scenario: An ack comes late
- **WHEN** an ack comes late
- **THEN** every ack names the line it answers. A lane that gave up waiting discards the late ack by its line. So a late
  ack is never taken for the next one.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/tests.rs

### Requirement: The lane protocol: An unknown word is refused

The recorder MUST refuse an unknown op, field or word.

#### Scenario: The lane sends an unknown word
- **WHEN** the lane sends an unknown word
- **THEN** the recorder refuses an unknown op, an unknown field and an unknown vocabulary word. Both ends come from one
  checkout, so an unknown field can only be a rename one end missed.
- **AND** a refused line gets a negative ack and an `air.trace.error` record, whatever its op. When line 1 is refused,
  the answer has the hello ack's shape.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/tests.rs

### Requirement: The lane protocol: The span ids count from 1

The span ids of the lane MUST count from 1 in each scenario.

#### Scenario: A scenario opens its spans
- **WHEN** a scenario opens its spans
- **THEN** Lane span ids count from 1 in each scenario, in the order the spans open. Id 0 is the scenario's root, which
  the `scenario` command opens.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs

### Requirement: The lane protocol: An instruction states its side and deadline

Only an action or an assertion MUST carry a side or a deadline.

#### Scenario: Another span carries one
- **WHEN** another span carries one
- **THEN** `span` can carry `side`, `ide` or `host`, on an action or an assertion only. The recorder refuses a side on a
  span of any other kind.
- **AND** `span` can carry `timeoutMs`, the deadline of the id in milliseconds, on an action or an assertion only. The
  recorder refuses a deadline on a span of any other kind, and a deadline of 0.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs (`only_an_instruction_span_states_a_side_and_a_deadline`)

### Requirement: The lane protocol: The recorder stamps the times

The recorder MUST stamp each time except the start and the duration of a call.

#### Scenario: A line arrives
- **WHEN** a line arrives
- **THEN** only the lane knows two times: a call's start and its duration. The recorder stamps everything else when the
  line arrives. A transcript therefore holds no other timestamp.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs

### Requirement: The lane protocol: A scenario carries its labels

A `scenario` command MUST be able to carry labels in their order.

#### Scenario: A label has a name and a value, or lacks one
- **WHEN** a label has a name and a value, or lacks one
- **THEN** `scenario` can carry `labels`, a list of `{name, value}` pairs in the order the lane read them. They are the
  test method and class names and the labels that the test class and method declare. A name can occur more than once.
  The recorder refuses a label without a name or a value.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs (`labels_attachments_and_a_failed_done_are_canonical`)

### Requirement: The lane protocol: A scenario names its log start

A `scenario` command MUST be able to name the start of its log slice.

#### Scenario: The byte is given, absent, or past the end
- **WHEN** the byte is given, absent, or past the end
- **THEN** `scenario` can carry `logFrom`, the byte of the IDE's `idea.log` where the slice of the scenario begins.
  Absent, the slice begins at the size that the IDE reports as the scenario opens. A byte past the end of the log starts
  the slice at the end.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs (`a_scenario_names_the_byte_where_its_log_slice_begins`)
  [@test] community/tools/vm/crates/avl-record/src/idealog/tests.rs (`a_slice_starts_at_the_byte_that_the_lane_names`)

### Requirement: The lane protocol: An attachment moves into the bundle

The recorder MUST move an attached file into the bundle.

#### Scenario: The lane attaches a file
- **WHEN** the lane attaches a file
- **THEN** `attach` carries `name`, `mime`, `file` and `span`. The file is a path that the lane wrote under the hello's
  root. The recorder moves the file into the bundle as `attach/NNNN.<ext>` and writes an `air.attachment` record on the
  span. The record names the title, the media type and the bundle file. Ordinals count from 1 in each scenario. The
  extension is the lane file's own in lowercase, or `bin`.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`an_attachment_moves_into_the_bundle_and_is_recorded_on_its_span`)
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs (`labels_attachments_and_a_failed_done_are_canonical`)

### Requirement: The lane protocol: A PNG becomes an AVIF picture

A PNG attachment MUST become a lossy AVIF picture in a scenario with a video.

#### Scenario: The PNG is valid, equal to the previous one, or broken
- **WHEN** the PNG is valid, equal to the previous one, or broken
- **THEN** in a scenario with a video, an `attach` of the media type `image/png` becomes the lossy AVIF picture
  `attach/NNNN.avif`. The recorder removes the lane file. The record names `image/avif` and the picture's file. The
  picture follows the rules of a snapshot's picture. It is encoded off the lane's path, and it falls back to lossless. A
  PNG with the same bytes as the previous PNG attachment names the file of the previous one. The attachment pictures
  have a writer of their own, so a picture and a still never name the file of the other.
- **AND** the encoders of the attachment pictures decode the PNG too. The command loop only reads the file and checks
  its header, so a burst of attachments does not hold up the snapshot after it. A PNG whose header does not decode stays
  a PNG. A PNG that breaks after its header has no picture, and an `air.trace.error` from `still` names the file.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`a_png_attachment_becomes_a_lossy_avif_picture_in_a_scenario_with_a_video`)
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`equal_consecutive_png_attachments_name_one_file`)
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`a_png_that_does_not_decode_is_kept_as_it_is_and_recorded`)
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`a_png_that_breaks_after_its_header_names_a_picture_that_the_writer_reports`)

### Requirement: The lane protocol: A full queue keeps the PNG

A PNG past a full queue MUST stay a PNG.

#### Scenario: The lane attaches a burst of pictures
- **WHEN** the lane attaches a burst of pictures
- **THEN** the queue of the attachment pictures holds 64 PNG documents and never waits. A PNG past a full queue stays a
  PNG, and an `air.trace.error` says why.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`a_png_that_the_full_queue_cannot_take_is_kept_as_it_is_and_recorded`)

### Requirement: The lane protocol: A PNG without a video stays

A PNG attachment MUST stay a PNG in a scenario without a video.

#### Scenario: Two attachments have the same bytes
- **WHEN** two attachments have the same bytes
- **THEN** in a scenario without a video, a PNG attachment stays a PNG. A lossless WebP of the recorder is larger than
  the PNG of the IDE. A PNG with the same bytes as the previous PNG attachment that the bundle keeps as a PNG gets no
  file of its own. The recorder removes the lane file, and the record names the file of the previous one.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`an_attachment_moves_into_the_bundle_and_is_recorded_on_its_span`)
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`equal_consecutive_png_attachments_name_one_file`)

### Requirement: The lane protocol: A kept PNG has its reason

An `air.trace.error` MUST say why a PNG is no AVIF picture.

#### Scenario: The PNG does not decode, or the queue is full
- **WHEN** the PNG does not decode, or the queue is full
- **THEN** in a scenario with a video, some PNG attachments move into the bundle as they are, with their media type. One
  is a PNG that does not decode. The other is a PNG that the queue cannot take within the 1.8 s bound of a snapshot. An
  `air.trace.error` from `attach` says why the PNG is no AVIF picture. A picture that the encoder cannot write is an
  `air.trace.error` from `still` on the span of the attachment.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`a_png_that_does_not_decode_is_kept_as_it_is_and_recorded`)
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`a_png_that_the_full_queue_cannot_take_is_kept_as_it_is_and_recorded`)

### Requirement: The lane protocol: A wrong attachment is refused

The recorder MUST refuse an attachment outside its root or its scenario.

#### Scenario: The file is outside, the span is unknown, or the move fails
- **WHEN** the file is outside, the span is unknown, or the move fails
- **THEN** the recorder refuses an `attach` whose file is outside the hello's root, and one whose span the scenario
  never opened. The file then stays where it is. A file that the recorder cannot move is evidence loss. An
  `air.trace.error` from `attach` says so, and the bundle has no record of the attachment.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`an_attachment_outside_the_root_or_its_scenario_is_refused_and_a_lost_one_is_recorded`)

### Requirement: The lane protocol: A move never loses the file

A move that cannot place the file MUST keep the file of the lane.

#### Scenario: The rename or the copy fails
- **WHEN** the rename or the copy fails
- **THEN** the recorder moves an attachment with a rename. When the rename fails, it copies the file under a partial
  name, renames the copy into place and removes the lane file.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`a_move_that_cannot_place_the_file_keeps_the_lane_file`)

### Requirement: The lane protocol: A failure keeps the thread dumps

A failed scenario MUST keep the thread dumps that the IDE wrote during it.

#### Scenario: The scenario fails, or passes
- **WHEN** the scenario fails, or passes
- **THEN** a failed scenario keeps the thread dumps that the IDE wrote while the scenario ran. A dump is a file of the
  IDE log directory with `thread-dump` in its name. The recorder copies each dump into the bundle as `attach/NNNN.log`.
  An `air.attachment` record on the root span names it, and the IDE keeps its file. A bundle keeps at most 4 dumps. A
  passed scenario keeps none.
  [@test] community/tools/vm/crates/avl-record/src/dumps/tests.rs (`a_failed_scenario_keeps_the_thread_dumps_that_the_ide_wrote_while_it_ran`)
  [@test] community/tools/vm/crates/avl-record/src/dumps/tests.rs (`a_passed_scenario_keeps_no_thread_dump`)

### Requirement: The lane protocol: A failed end has its message

A failed `done` MUST be able to carry the message and the trace of the failure.

#### Scenario: The scenario fails, or passes
- **WHEN** the scenario fails, or passes
- **THEN** `done` can carry the `message` and the `trace` of the failure that ended the scenario. The trace is the
  failure's class on the first line, then the lines of its stack. The recorder refuses either field on a passed `done`.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs (`labels_attachments_and_a_failed_done_are_canonical`)

### Requirement: The lane protocol: An end of the input truncates

The end of the input or a signal MUST end the open scenario as truncated.

#### Scenario: The lane dies, or the recorder gets a signal
- **WHEN** the lane dies, or the recorder gets a signal
- **THEN** Standard input reaching EOF, SIGINT or SIGTERM ends the open scenario as truncated. The recorder writes every
  open span as aborted, the root included, then the video and the manifest. It exits 0.
  [@test] community/tools/vm/crates/avl-record/src/tests.rs

### Requirement: The lane protocol: A lane mistake is repaired

The recorder MUST repair a lane mistake and record it as a `protocol` error.

#### Scenario: The lane skips an `end` or a `done`
- **WHEN** the lane skips an `end` or a `done`
- **THEN** the recorder repairs three lane mistakes and records each as a `protocol` error. A new scenario before `done`
  truncates the previous one. An `end` of an outer span, or a `done`, aborts the spans still open inside it.
- **AND** the recorder ignores SIGPIPE, so a lane that died cannot stop it from finishing the bundle
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/tests.rs

### Requirement: The lane protocol: The daemon is a lane

The lane daemon MUST follow the protocol as a lane.

#### Scenario: The daemon runs a scenario, or a Bazel test does
- **WHEN** the daemon runs a scenario, or a Bazel test does
- **THEN** the lane daemon is a lane of the protocol. Its `hello` names the launcher `daemon` and the root
  `<iterationDir>/air-traces`, and its transcript of a green scenario is held to a golden. Under a Bazel test,
  `lane-run` names the launcher `bazel` and the root `$TEST_UNDECLARED_OUTPUTS_DIR/air-traces`. A bundle does not hold
  the full `idea.log`. That log and the other evidence of a run that is not green go to
  `$TEST_UNDECLARED_OUTPUTS_DIR/lane`, as [the controller spec](../vm-lane-suite-selection/spec.md) states under
  `lane-run`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_green_scenario_runs_between_two_resets_and_writes_the_golden_transcript`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/trace/tests.rs (`a_bazel_test_roots_the_bundles_in_its_outputs_directory`)

### Requirement: The lane protocol: A bridge request is a call

The lane daemon MUST write one `call` for each bridge request.

#### Scenario: A scenario runs
- **WHEN** a scenario runs
- **THEN** the lane daemon writes one `call` for each bridge request, and one for each step of a chain after it
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_green_scenario_runs_between_two_resets_and_writes_the_golden_transcript`)

### Requirement: The lane protocol: The first failure has a picture

The lane daemon MUST photograph the first failure of a scenario once.

#### Scenario: An instruction fails, or is slow
- **WHEN** an instruction fails, or is slow
- **THEN** the lane daemon photographs the first failure of a scenario once, in the span that failed. It attaches the
  IDE dump of a slow step to the span of that step.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_failed_slow_instruction_is_typed_photographed_and_dumped`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/trace/tests.rs (`a_failure_is_photographed_once_in_its_own_span_and_fails_the_spans_it_unwinds`)

### Requirement: The lane protocol: A lost trace is told once

The lane daemon MUST say on its stream when its recorder loses a trace.

#### Scenario: The recorder does not start, refuses, or goes away
- **WHEN** the recorder does not start, refuses, or goes away
- **THEN** the lane daemon says on its stream when its recorder loses a trace. The causes are a recorder that did not
  start, a refused hello or scenario, and a recorder that went away. One `traceFailed` record carries the first reason,
  and a later one stays in the daemon log. A scenario that the recorder refused gets no further command.
  [@test] community/tools/vm/crates/avl-guest/src/lane/trace/tests.rs (`a_refused_scenario_gets_no_further_command_and_is_the_failure_of_the_session`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/trace/tests.rs (`a_recorder_that_went_away_is_the_failure_of_the_session`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/trace/tests.rs (`only_a_recorder_that_did_not_start_is_a_failure_of_a_quiet_session`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_recorder_that_refuses_the_scenarios_is_one_trace_failure_of_the_stream`)
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`a_trace_failure_of_the_lane_daemon_decodes_and_keeps_its_bytes`)

### Requirement: Capture and video: The first source gives the pixels

The recorder MUST take pixels from the first available source.

#### Scenario: X11 is available, or not
- **WHEN** X11 is available, or not
- **THEN** the recorder takes pixels from the first available source. X11 comes first, then the IDE's paint route, then
  none. The hello ack and the manifest name the source, and the reason for each missing rung.
  [@test] community/tools/vm/crates/avl-record/src/capture/tests.rs

### Requirement: Capture and video: The screen needs a permission

The recorder MUST read the screen only when the hello says `screen`.

#### Scenario: The lane runs on a guest, an agent or a developer machine
- **WHEN** the lane runs on a guest, an agent or a developer machine
- **THEN** the recorder reads the screen itself only when the hello says `screen`. The Linux guest's lane targets set
  `-Dair.flow.trace.screen=on`, because the guest's `Xvfb` belongs to the lane. `lane-run` says `screen` on a TeamCity
  build on Linux with a `DISPLAY`, because no person works on the display of a TeamCity agent. There it records an X
  display of its own, not the desktop of the agent. A direct lane on a developer's machine records the IDE's paint and
  no screen video, and it never reads the screen. `lane-run` refuses the property as a JVM flag, so a person cannot give
  it to a direct lane. The screen of a developer shows everything else they have open. On macOS, reading it asks for
  Screen Recording permission, and that prompt can take the focus from the IDE.
  [@test] community/tools/vm/crates/avl-record/src/ladder/tests.rs (`the_ladder_reads_x_only_where_allowed_and_where_the_ide_draws_to_it`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`an_unknown_jvm_flag_or_a_split_that_is_not_one_is_refused_by_name`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`only_a_teamcity_build_on_linux_with_a_display_lets_the_recorder_read_the_screen`)
  [@test] plugins/air/tests/integration/ui_lane_ide.bzl

### Requirement: Capture and video: X11 is read on Linux only

The recorder MUST read X11 only where the IDE draws to it.

#### Scenario: The host is a Mac with a `DISPLAY`
- **WHEN** the host is a Mac with a `DISPLAY`
- **THEN** X11 is read only where the IDE draws to it, which is Linux. A Mac with XQuartz has a `DISPLAY` too, and its
  root window holds nothing of the IDE. A display that failed to open is not tried again in the session.
  [@test] community/tools/vm/crates/avl-record/src/ladder/tests.rs (`the_ladder_reads_x_only_where_allowed_and_where_the_ide_draws_to_it`)

### Requirement: Capture and video: A stuck display holds nothing

A display that stops to answer MUST NOT hold a snapshot.

#### Scenario: A grab outlasts its bound, or the display comes late
- **WHEN** a grab outlasts its bound, or the display comes late
- **THEN** the recorder dials the display's socket itself, so a grab that outlasts its bound closes the socket and
  returns. A server that stopped answering cannot hold the frame loop, a snapshot or the close. The broken source is
  opened again at the next scenario, and the reopen is recorded as a `capture` error.
- **AND** X11 capture uses MIT-SHM and falls back to plain `GetImage` in strips. It refuses any pixel format other than
  BGRX and says why.
- **AND** a scenario that starts without X11 tries the ladder again, because the IDE may not have been up at hello
  [@test] community/tools/vm/crates/avl-record/src/capture/x11/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/ladder/tests.rs

### Requirement: Capture and video: A video has a constant rate

The recorder MUST encode the video at 10 frames per second.

#### Scenario: A tick is missed, or the recorder is killed
- **WHEN** a tick is missed, or the recorder is killed
- **THEN** with X11, the recorder encodes each frame itself as H.264 in fragmented MP4, at 10 frames per second. A
  missed tick repeats the last picture with its original capture time, so seeks stay exact.
- **AND** the video has a keyframe at least each second, and every fragment starts with a keyframe. So a bundle whose
  recorder was killed plays to its last complete second.
  [@test] community/tools/vm/crates/avl-record/src/video/h264/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/frames/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/video/mp4/tests.rs

### Requirement: Capture and video: A video has limits

A screen above the size limit MUST get no video.

#### Scenario: The screen is too large, or the host is a Mac
- **WHEN** the screen is too large, or the host is a Mac
- **THEN** a screen whose longer side exceeds 3840 or whose shorter side exceeds 2160 gets no video. The reason names
  the limit.
- **AND** at a clean stop the video ends with an `mfra` index of its fragments. A killed recorder leaves none.
- **AND** on a macOS host allowed to read the screen, ffmpeg records it through `avfoundation`. The index then comes
  from ffmpeg's progress reports.
- **AND** a macOS host without ffmpeg records no screen video. The codec is then `none`, and the reason says so.
  Stopping a screen video closes ffmpeg's input, waits up to 5 s, and then kills it.
  [@test] community/tools/vm/crates/avl-record/src/video/h264/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/video/mp4/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/video/ffmpeg/tests.rs

### Requirement: Capture and video: A snapshot has a bound

A snapshot MUST end in 1.8 s.

#### Scenario: The lane sends `snap`
- **WHEN** the lane sends `snap`
- **THEN** a snapshot grabs the frame and the tree, writes the tree file, emits the inputs and the snapshot record, and
  acks. The bound is 1.8 s, below the lane's 2 s.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs

### Requirement: Capture and video: A snapshot names its times

The snapshot record MUST hold the time of each part.

#### Scenario: A part runs, or does not
- **WHEN** a part runs, or does not
- **THEN** the snapshot record holds the time of each part in milliseconds, on the clock of the recorder. They are
  `air.snapshot.grab_ms`, `air.snapshot.tree_ms`, `air.snapshot.spans_ms` and `air.snapshot.still_ms`, the change check
  and the queue of the picture. When the encoders are behind, `still_ms` holds the wait for a free place in their queue.
  A part that did not run has no time. `air.snapshot.duration_ms` is the time from the arrival of the `snap` line to the
  record. So it holds a wait behind an earlier line too, and the ack follows it.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`a_snapshot_names_the_time_of_each_of_its_parts`)
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`a_session_without_a_bridge_still_takes_pictures`)

### Requirement: Capture and video: The encoding follows the ack

The encoding of a picture MUST run after the ack.

#### Scenario: The scenario takes pictures
- **WHEN** the scenario takes pictures
- **THEN** the encoding of a picture runs after the ack, on a bounded writer. The recorder waits for every picture of a
  bundle before it writes the manifest.
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs

### Requirement: Capture and video: The end waits for no encoder

The `done` ack MUST NOT wait for the encoders.

#### Scenario: Pictures are still in the queue
- **WHEN** pictures are still in the queue
- **THEN** the `done` ack follows the spans, the video and the log slice. It does not wait for the encoders: a thread of
  the recorder closes the bundle after them. The next `done` and the end of the input wait for that thread, so the
  encoders are at most one scenario behind the lane.
  [@test] community/tools/vm/crates/avl-record/src/attach/tests.rs (`the_done_ack_does_not_wait_for_the_attachment_pictures`)

### Requirement: Capture and video: Several encoders share a queue

The writer MUST run 1 to 4 encoders over one queue.

#### Scenario: The queue has several pictures, or an encoder panics
- **WHEN** the queue has several pictures, or an encoder panics
- **THEN** the writer runs one encoder per two cores, at least 1 and at most 4, over one queue. The encoders take the
  queued pictures at once. A picture's file name is fixed when the snapshot is taken, so the order of the writes does
  not matter. An encoder that ends with a panic is an `air.trace.error` from `still` at the end of the scenario.
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs (`the_encoders_run_at_once_and_close_waits_for_every_still`)
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs (`close_counts_an_encoder_that_ended_with_a_panic`)
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`a_still_encoder_that_ended_with_a_panic_is_recorded_at_the_end`)

### Requirement: Capture and video: A passed scenario can drop its video

A passed scenario MUST drop its video when `keepVideo` is `failed`.

#### Scenario: The scenario passes, fails, or is flaky
- **WHEN** the scenario passes, fails, or is flaky
- **THEN** a hello with `keepVideo` `failed` keeps the video of a scenario that did not pass only. The recorder records
  a passed scenario as it records every other scenario. At its end it deletes `video.mp4` and `video.index.json`. It
  writes an `air.video` record with the codec `none` and the reason, and the manifest names the codec `none` with that
  reason. The stills stay as they are encoded. A failed, an aborted and a truncated scenario keep their video. A later
  attempt of a scenario that did not pass in the same session keeps its video too, because that scenario is flaky. A
  hello without the field keeps every video. `lane-run` sends `failed` when `AIR_LANE_VIDEO` says so.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`a_passed_scenario_keeps_no_video_when_the_hello_keeps_the_failed_ones_only`)
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs (`a_hello_keeps_every_video_unless_it_says_failed`)

### Requirement: Capture and video: The viewer takes a dropped video

The viewer MUST take a video record with the codec `none` as no video.

#### Scenario: The record follows the start of a video
- **WHEN** the record follows the start of a video
- **THEN** the viewer takes an `air.video` record with the codec `none` as a bundle without a video, also after a record
  that started a video
  [@test] plugins/air/docs/src/trace/model.test.ts (`a none video record after the start of a video leaves the bundle without a video`)

### Requirement: Capture and video: The log slice has a limit

The `idea.log` slice MUST hold the bytes between the start and the end of the scenario.

#### Scenario: The log rotates, or is large
- **WHEN** the log rotates, or is large
- **THEN** the `idea.log` slice is the bytes written between the scenario's start and its end. A rotated or replaced log
  adds the new file. A slice is capped at 32 MiB.
  [@test] community/tools/vm/crates/avl-record/src/idealog/tests.rs
