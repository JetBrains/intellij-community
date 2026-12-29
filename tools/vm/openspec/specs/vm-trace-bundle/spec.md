---
name: vm-trace-bundle
description: Requirements for the trace bundle that a UI scenario leaves — its files, its manifest, its spans and log records, its Allure result, and the spans of the IDE.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-trace/**
  - community/tools/vm/crates/avl-record/**
---

# vm-trace-bundle

Status: Draft
Date: 2026-12-29

## Purpose

Every Air UI scenario leaves a trace bundle, in the manner of the Playwright trace viewer. A bundle holds a
video, a picture and a Swing tree at every instruction boundary and held check, and the gestures. It
also holds the bridge calls, the scenario's slice of `idea.log`, and the generated program the scenario ran. The
OpenTelemetry spans that the IDE ended in the scenario are in it too, under the lane step that caused them.

A Rust sidecar, `air-trace-record`, writes the bundle while the lane runs. `air-trace serve` shows the bundles in the
Air docs site. `air-trace plan` says what to run to record new ones.

[Flow UI Scenario Traces](../../../../../../plugins/air/openspec/specs/air-docs-trace-lane/spec.md) specifies the lane's side of a trace,
the bridge routes and the viewer.

The contract is declared once, in Rust, in `community/tools/vm/crates/avl-trace`. Two golden files there
pin the viewer to it.

## Goals

- A bundle is self-contained, so a CI publisher can adopt it later without a viewer change.
- A killed lane still leaves a readable bundle, marked as truncated.
- The parts that must run are Rust, so a guest needs no JVM to record, pack or serve.

## Non-goals

- Deciding a verdict from a capture problem. A trace is evidence, and every capture problem is recorded instead of
  thrown. The status of a bundle that arrived is the second account of its scenario, which the run report states.
- Uploading traces. Storage is local, and CI storage is a later decision.
- A generic OpenTelemetry viewer. The bundle is OTLP JSON so that such tools read it, but the viewer is
  Air's own.

## Requirements

### Requirement: The bundle: A bundle is one directory

A bundle MUST be one directory of its run, test class and scenario, or the same tree in a zip.

#### Scenario: A scenario runs once, or several times in one run
- **WHEN** a scenario runs once, or several times in one run
- **THEN** a bundle is one directory, `<root>/<runId>/<TestClass>/<scenario>/`, or the same tree inside a zip.
  `sanitize_name` makes each segment portable. A second attempt of one scenario in one run is written to `<scenario>.2`,
  then `.3`.
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/tests.rs

### Requirement: The bundle: The manifest names the bundle

A reader MUST name a bundle by its manifest, never by its path.

#### Scenario: A reader finds a `spans.jsonl`
- **WHEN** a reader finds a `spans.jsonl`
- **THEN** a reader finds a bundle by its `spans.jsonl` and names it by its manifest, never by its path
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs

### Requirement: The bundle: A missing manifest gives a state

A bundle without a manifest MUST be `running` or `truncated`.

#### Scenario: The files change, stop, or are in a zip
- **WHEN** the files change, stop, or are in a zip
- **THEN** without a manifest, a directory bundle is `running` while its files change, and `truncated` five minutes
  after they stop. A bundle in a zip, or one bundle file read alone, is `truncated`. A manifest that does not decode is
  `invalid`, with the reason.
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs
  [@test] community/tools/vm/crates/air-trace/src/plan/tests.rs

### Requirement: The bundle: A bundle has a fixed list of files

A bundle MUST hold the spans, the logs, the video, the snapshots and the attachments.

#### Scenario: A scenario ends
- **WHEN** a scenario ends
- **THEN** a bundle holds `spans.jsonl`, `logs.jsonl`, and `video.mp4` with `video.index.json`. It holds a
  `snap/NNNN.tree.json` for each snapshot, and a `snap/NNNN.webp` or `snap/NNNN.avif` for each snapshot whose screen
  changed. It also holds an `attach/NNNN.<ext>` for each attachment, `idea.log` and `bundle.json`. In a scenario with a
  video, a PNG attachment is an `attach/NNNN.avif`. A file the recorder could not produce is absent, and the manifest or
  a log record says why.
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs

### Requirement: The bundle: The manifest comes last

The recorder MUST write `bundle.json` last.

#### Scenario: The scenario ends, or the recorder is killed
- **WHEN** the scenario ends, or the recorder is killed
- **THEN** `bundle.json` is written last. Its `schema` is `air-trace/1`, and a reader refuses any other value. It names
  the run, the test class, the scenario, the flow, the lane, the launcher and the status.
- **AND** the manifest names the capture source and the video codec. Each carries a reason when it is `none`. A bundle
  without a manifest is still being written, or its recorder was killed outright.
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs

### Requirement: The bundle: The manifest tells lossy pictures

The manifest MUST tell lossy pictures.

#### Scenario: The pictures are lossy or lossless
- **WHEN** the pictures are lossy or lossless
- **THEN** the manifest names lossy pictures as `"stills":{"encoding":"lossy"}`. A manifest without `stills` has
  lossless pictures, and so has every bundle of an earlier recorder.
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs (`the_manifest_names_lossy_stills_only`)

### Requirement: The bundle: A bundle has one status

The status MUST be `passed`, `failed`, `aborted` or `truncated`.

#### Scenario: The scenario ends in each way
- **WHEN** the scenario ends in each way
- **THEN** the status is `passed`, `failed`, `aborted` or `truncated`. A truncated manifest names the running span by
  its OTLP id, and only a truncated one does.
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs

### Requirement: The bundle: The video has an exact index

The video index MUST list the capture time of every frame in order.

#### Scenario: The screen changes, or does not
- **WHEN** the screen changes, or does not
- **THEN** `video.mp4` is H.264 in fragmented MP4 at a constant frame rate, without B-frames. Frame i plays at i over
  the frame rate, and the first frame plays at 0. `video.index.json` lists the capture time of every frame in order. An
  unchanged screen is still a frame, so the index has no gaps.
  [@test] community/tools/vm/crates/avl-record/src/video/h264/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/video/mp4/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/frames/tests.rs

### Requirement: The bundle: An unchanged screen has no picture

A snapshot of an unchanged screen MUST name the previous picture.

#### Scenario: Two snapshots show one screen
- **WHEN** two snapshots show one screen
- **THEN** a snapshot's picture is WebP or AVIF, and its tree is the bridge's tree document. The extension of a picture
  names its format and its media type. A snapshot of an unchanged screen gets no picture file. Its `air.snapshot.image`
  names the previous picture's file. So the last picture file by name is the last snapshot's picture.
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs (`a_picture_names_its_media_type_by_its_extension`)
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs (`the_thumbnail_of_a_lossy_bundle_is_its_last_avif_still`)

### Requirement: The bundle: The video decides the encoding

The pictures of a scenario with a video MUST be lossy AVIF.

#### Scenario: The scenario starts a video, or none
- **WHEN** the scenario starts a video, or none
- **THEN** the pictures of a scenario that starts a video are lossy AVIF, because the video also shows each moment. They
  are 8-bit 4:4:4 at the quality 50 of `avifenc`, at the speed 6 and with the `iq` tuning. The pictures of a scenario
  without a video are lossless WebP. The scenario picks the encoding after it starts the video, so a video that fails
  later leaves the pictures lossy. The comparison with the previous picture reads the grabbed frames, so it is the same
  for both encodings.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`a_scenario_with_a_video_takes_lossy_pictures`)
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`an_encoder_that_never_reads_does_not_hold_the_scenario_ack`)
  [@test] community/tools/vm/crates/avl-record/src/avif/tests.rs (`a_lossy_picture_is_a_close_444_avif_still_of_the_frame`)
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs (`a_still_of_an_unchanged_screen_names_the_previous_file`)

### Requirement: The bundle: A lost picture is written again

The next snapshot of a screen with a lost picture MUST write its own file.

#### Scenario: The recorder cannot write a picture
- **WHEN** the recorder cannot write a picture
- **THEN** when the recorder cannot write a picture, the next snapshot of the same screen writes its own file. The
  `air.trace.error` of the failure names the file that is missing.
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs

### Requirement: The bundle: A failed encoder has a fallback

The recorder MUST write a picture as lossless AVIF when the lossy encoder fails.

#### Scenario: An encoder fails or panics
- **WHEN** an encoder fails or panics
- **THEN** when the lossy encoder fails or panics on a picture, the recorder writes that picture as lossless AVIF. So
  the file keeps the name and the format of its record. An `air.trace.error` from `still` names the file. When the
  lossless picture cannot be written either, one record names the file and both causes. A panic of an encoder costs one
  picture, and the pictures queued after it are still written. A lossless WebP picture has no fallback.
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs (`a_still_whose_lossy_encoder_panics_is_written_lossless`)
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs (`a_still_that_every_encoder_panics_on_is_reported_and_not_named_again`)
  [@test] community/tools/vm/crates/avl-record/src/stills/tests.rs (`a_lossless_still_whose_encoder_panics_is_reported`)
  [@test] community/tools/vm/crates/avl-record/src/avif/tests.rs (`a_lossless_picture_reconstructs_the_exact_frame`)

### Requirement: The bundle: The Allure results need a request

The recorder MUST write the Allure results only when the hello says `allure`.

#### Scenario: A person asks for them, or does not
- **WHEN** a person asks for them, or does not
- **THEN** the recorder writes the Allure results only when the hello says `allure`. The lane says it when a person asks
  with `-Dair.flow.trace.allure=on`. That flag is a lane flag of the runtime descriptor, or a `--jvm_flag` of `lane-run`
  for one Bazel run. Without it, the run has no `allure-results` directory.
  [@test] community/tools/vm/crates/avl-record/src/tests.rs (`the_golden_transcript_writes_no_allure_result_unasked`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/trace/tests.rs (`the_hello_asks_for_the_allure_results_only_when_the_inputs_do`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/inputs/tests.rs (`the_trace_flags_name_the_recorder_the_screen_and_the_allure_results`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_allure_flag_asks_for_the_allure_results_of_one_run`)

### Requirement: The bundle: A result comes before the manifest

The recorder MUST write one Allure result before `bundle.json`.

#### Scenario: The hello says `allure`
- **WHEN** the hello says `allure`
- **THEN** when the hello says `allure`, the recorder writes one Allure result into `<root>/<runId>/allure-results/` at
  the end of each scenario. It writes the result before `bundle.json`, so a finished bundle has its result.
  [@test] community/tools/vm/crates/avl-record/src/tests.rs (`the_golden_transcript_writes_the_golden_allure_result`)

### Requirement: The bundle: A retry shares the history

A retry MUST have a uuid of its own and the history of the first attempt.

#### Scenario: A scenario runs again
- **WHEN** a scenario runs again
- **THEN** the result is `<uuid>-result.json`. Its `fullName` is `<testClass>.<scenario>`, and its `historyId` is the
  SHA-256 of the `fullName`. The uuid derives from the run id, the bundle's path and the start. So a retry has a uuid of
  its own and the history of the first attempt.
  [@test] community/tools/vm/crates/avl-record/src/allure/tests.rs (`a_retry_shares_the_history_and_a_replay_writes_the_same_result`)
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs (`derived_ids_are_stable`)

### Requirement: The bundle: A result has the status of the manifest

The status of the result MUST be the status of the manifest.

#### Scenario: The scenario is aborted or truncated
- **WHEN** the scenario is aborted or truncated
- **THEN** the status of the result is the status of the manifest, and an aborted or a truncated bundle is `broken`. The
  `statusDetails` are the message and the trace of `done`. The result of a truncated bundle names the running span.
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs (`the_allure_status_of_each_bundle_status`)
  [@test] community/tools/vm/crates/avl-record/src/allure/tests.rs (`a_truncated_scenario_is_broken_and_names_its_running_span`)

### Requirement: The bundle: A result has the labels of the scenario

The result MUST have the labels of the scenario.

#### Scenario: The lane sent some labels, or none
- **WHEN** the lane sent some labels, or none
- **THEN** the labels are the labels of the scenario. The recorder adds `suite`, `testClass`, `package`, `host`, `lane`
  and `flow` when the lane sent no label of that name. The suite is the scenario's suite, or the simple name of the test
  class. The recorder always adds `traceBundle`, the path of the bundle under the run's directory.
  [@test] community/tools/vm/crates/avl-record/src/allure/tests.rs (`a_failed_scenario_becomes_a_result_with_its_steps_pictures_and_attachment`)

### Requirement: The bundle: A lane span is a step

Each lane span MUST be a step with a Before and an After picture.

#### Scenario: The scenario has nested spans
- **WHEN** the scenario has nested spans
- **THEN** each lane span is a step under the step of its parent, with the span's title and status. The IDE's spans are
  not steps. A step has a Before and an After picture with the media type of its file. It also has the files that the
  lane attached to its span.
- **AND** before is the first picture in the span. After is the next picture of the scenario, or the last picture of the
  span when the scenario took no later one. The result names no other snapshot.
  [@test] community/tools/vm/crates/avl-record/src/allure/tests.rs (`a_failed_scenario_becomes_a_result_with_its_steps_pictures_and_attachment`)

### Requirement: The bundle: A result attaches the bundle files

The result MUST attach the path of the bundle, the video and the log.

#### Scenario: The bundle holds them
- **WHEN** the bundle holds them
- **THEN** the result attaches the path of the bundle as `text/plain`, `video.mp4` as `video/mp4` and `idea.log` as
  `text/plain`, when the bundle holds them. It also attaches the files that the lane attached to the root span.
  [@test] community/tools/vm/crates/avl-record/src/tests.rs (`the_golden_transcript_writes_the_golden_allure_result`)

### Requirement: The bundle: An attachment is a hard link

An attachment MUST be a hard link or a copy in the results directory.

#### Scenario: The link works, or fails
- **WHEN** the link works, or fails
- **THEN** an attachment is a hard link `<uuid>-attachment.<ext>` in the results directory, and the result names it in
  `source`. When the link fails, the recorder copies the file. A bundle file that two steps name is one attachment.
  [@test] community/tools/vm/crates/avl-record/src/allure/tests.rs (`a_failed_scenario_becomes_a_result_with_its_steps_pictures_and_attachment`)
  [@test] community/tools/vm/crates/avl-record/src/allure/tests.rs (`an_attachment_is_copied_when_the_link_fails`)

### Requirement: The spans and the log records: A line is one OTLP document

Each line of `spans.jsonl` and `logs.jsonl` MUST hold one OTLP document.

#### Scenario: A span ends, or a record is written
- **WHEN** a span ends, or a record is written
- **THEN** `spans.jsonl` holds one OTLP `TracesData` per line, one line per ended span. `logs.jsonl` holds one OTLP
  `LogsData` per line, one line per log record.
- **AND** Trace and span ids are lowercase hex. Nanosecond times and integer values are decimal strings. A reader
  refuses a bare number, because JavaScript cannot hold a nanosecond time in one.
  [@test] community/tools/vm/crates/avl-trace/src/otlp/tests.rs

### Requirement: The spans and the log records: The ids derive from the scenario

A replay of one transcript MUST write the same bundle.

#### Scenario: The transcript is replayed
- **WHEN** the transcript is replayed
- **THEN** the trace id derives from the run id, the test class and the scenario. A span id is the lane's span id plus
  one, so the root is `0000000000000001`. A replay of one transcript therefore writes the same bundle.
  [@test] community/tools/vm/crates/avl-trace/src/otlp/tests.rs

### Requirement: The spans and the log records: A span carries its context

The resource and the root span MUST name the run and the scenario.

#### Scenario: A scenario writes its spans
- **WHEN** a scenario writes its spans
- **THEN** the resource names `service.name` `air-ui-lane`, the run id, the lane, the launcher, `host.name` and
  `os.type`
- **AND** the root span carries the scenario name, the test class, the suite, the flow, the fixture and the flags. It
  also carries `air.program`, the generated profile of the `scenario` command.
- **AND** every other lane span carries `air.span.kind` and `air.span.key`. An assertion span also carries its
  expectation sentence. Every span carries `air.span.status`, because OTLP has no word for aborted.
  [@test] community/tools/vm/crates/avl-record/src/tests.rs
  [@test] community/tools/vm/crates/avl-trace/src/bundle/tests.rs
  [@test] community/tools/vm/crates/avl-trace/src/otlp/tests.rs

### Requirement: The spans and the log records: An instruction names its side

An action span and an assertion span MUST carry their side and deadline.

#### Scenario: The `span` command states them
- **WHEN** the `span` command states them
- **THEN** an action span and an assertion span carry `air.instruction.side` and `air.instruction.timeout_ms`, when
  their `span` command states them
  [@test] community/tools/vm/crates/avl-trace/src/otlp/tests.rs (`the_example_spans_are_the_transcripts_spans`)

### Requirement: The spans and the log records: A span has a kind and a key

A span MUST have one of the listed kinds and a key without a counter.

#### Scenario: The scenario runs, and the IDE relaunches
- **WHEN** the scenario runs, and the IDE relaunches
- **THEN** the span kinds are `reset`, `setup`, `step`, `operation`, `action`, `assertion`, `journey`, `restart` and
  `relaunch`. A `relaunch` span is one part of the relaunch that a `restart` span holds. A span key is `<kind>:<id>` and
  holds no counter, time or path.
  [@test] community/tools/vm/crates/avl-trace/src/protocol/tests.rs

### Requirement: The spans and the log records: A record is an event of a span

Every log record MUST be an event correlated with a span.

#### Scenario: A span opens, and the recorder writes a record
- **WHEN** a span opens, and the recorder writes a record
- **THEN** every log record is an event correlated with a span. The events are `air.span.started`, `air.snapshot`,
  `air.input`, `air.bridge.call`, `air.video` and `air.attachment`. The other two are `exception` and `air.trace.error`.
- **AND** `air.span.started` is written when a span opens. It is how a truncated bundle names the spans that were
  running.
  [@test] community/tools/vm/crates/avl-trace/src/otlp/tests.rs
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs

### Requirement: The spans and the log records: A failure has its exception

A failed span MUST have the status ERROR and an `exception` record.

#### Scenario: An instruction fails
- **WHEN** an instruction fails
- **THEN** a failed span has OTLP status ERROR and an `exception` record with the type, the message and the stack. The
  stack is the frames in the order the JVM prints them, then each cause's first message line and frames. The lane caps
  the message at 16,000 characters and the stack at 200 lines.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs

### Requirement: The IDE's own spans: The IDE spans have a resource

The bundle MUST hold the spans of the IDE under a second resource.

#### Scenario: The IDE ended spans in the scenario
- **WHEN** the IDE ended spans in the scenario
- **THEN** the bundle holds the OpenTelemetry spans that the IDE ended in the scenario. They are under a second
  resource, whose `service.name` is `air-ui-lane-ide`, and under their own instrumentation scopes.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`the_ide_spans_join_the_bundle_under_the_spans_they_started_in`)
  [@test] community/tools/vm/crates/avl-trace/src/otlp/tests.rs (`every_example_line_is_valid_otlp`)

### Requirement: The IDE's own spans: An IDE span keeps its id

An IDE span MUST keep its span id in the one trace of the bundle.

#### Scenario: The id is free, or a lane span has it
- **WHEN** the id is free, or a lane span has it
- **THEN** an IDE span is in the bundle's one trace and keeps its span id. `air.ide.trace.id` keeps the IDE's own trace
  id. An IDE span that would take the id of a lane span is left out, and an `air.trace.error` says so.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`the_ide_spans_join_the_bundle_under_the_spans_they_started_in`)

### Requirement: The IDE's own spans: An IDE span has a kind of its own

An IDE span MUST carry the kind `ide`.

#### Scenario: The IDE ended a span
- **WHEN** the IDE ended a span
- **THEN** an IDE span carries `air.span.kind` `ide`, and `air.span.status` `passed` or `failed`. Only the recorder
  writes that kind. The span's own attributes keep their JSON type: a string, an integer, a double, or a boolean.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`the_ide_spans_join_the_bundle_under_the_spans_they_started_in`)
  [@test] community/tools/vm/crates/avl-trace/src/bridge/tests.rs (`ide_spans_decode_and_refuse`)

### Requirement: The IDE's own spans: An IDE span keeps its parent

An IDE span MUST keep its IDE parent when that parent is in the bundle.

#### Scenario: The parent is in the bundle, or not
- **WHEN** the parent is in the bundle, or not
- **THEN** an IDE span keeps its IDE parent when that parent is in the bundle. Otherwise it is the child of the
  innermost lane span that contains its start, and `air.ide.span.parent` keeps the lost id. The recorder makes that
  choice once, at the end, because the IDE exports a child before its parent.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`the_ide_spans_join_the_bundle_under_the_spans_they_started_in`)
  [@test] community/tools/vm/crates/avl-trace/src/otlp/tests.rs (`the_example_ide_spans_hang_under_the_lane_span_they_started_in`)

### Requirement: The IDE's own spans: An earlier span stays out

The bundle MUST leave out an IDE span that started before the scenario.

#### Scenario: The recorder reads the spans
- **WHEN** the recorder reads the spans
- **THEN** an IDE span that started before the scenario belongs to the scenario before, and the bundle leaves it out
- **AND** the recorder reads the IDE's spans at each snapshot. It reads them with a flush when the lane says the IDE
  restarts, and at the end of the scenario. So a span still in the platform's batch at the end reaches the bundle.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`the_ide_spans_join_the_bundle_under_the_spans_they_started_in`)

### Requirement: The IDE's own spans: A failed read is evidence loss

A failed read of the spans MUST be one `air.trace.error`, and change no ack.

#### Scenario: The bridge has no spans route
- **WHEN** the bridge has no spans route
- **THEN** a failed spans read is evidence loss. The first one of a scenario is an `air.trace.error` from
  `bridge.spans`, and the later ones are not recorded. Each loss that the IDE's span log reports is recorded. No ack
  changes.
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs (`a_missing_spans_route_is_recorded_once_and_changes_no_ack`)

### Requirement: Failures: No trace problem reaches a test

A problem of the recorder MUST NOT reach a test.

#### Scenario: The capture, the bridge or an encoder fails
- **WHEN** the capture, the bridge or an encoder fails
- **THEN** no capture, bridge, encoder, log or protocol problem reaches a test. Each becomes an `air.trace.error` record
  with its source, or a reason in the manifest.
- **AND** a snapshot without a picture or a tree is still recorded, with `air.snapshot.error` saying which part is
  missing and why
  [@test] community/tools/vm/crates/avl-record/src/session/tests.rs

### Requirement: Failures: A pull never fails an iteration

A trace pull of the controller MUST NOT fail an iteration.

#### Scenario: The iteration has no trace directory
- **WHEN** the iteration has no trace directory
- **THEN** the controller's trace pull never fails an iteration. An iteration without a trace directory and without a
  `traceFailed` record reports neither `traces` nor `tracesError`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs

## Testing / Local Run

- Run the Rust side with `./bazel.cmd test @community//tools/vm/...`.
- Regenerate the text files of both golden bundles after a recorder change with
  `UPDATE_EXPECT=1 cargo test -p avl-record transcript`, from `community/tools/vm`. A still has no update mode.
  The replay keeps a still that differs and names it, and that file replaces the golden one.
- Regenerate the server's transcript after a route change with
  `UPDATE_EXPECT=1 cargo test -p air-trace the_routes_answer_what_the_site_reads`, from `community/tools/vm`.
  Then run the site's reader of it with `pnpm run check`, from `plugins/air/docs`.
- Browse the bundles on this machine with `./community/tools/trace.cmd serve`, or keep one server for the
  machine in the background with `./community/tools/trace.cmd serve --detach`.
- Ask what to run with `./community/tools/trace.cmd plan <input>`.

## Open Questions / Risks

- The bundle does not record where a paint picture starts on the screen. On one display that is the point
  (0,0). A host with a display left of or above the primary one shifts tree overlays.
- The manifest's lane is the profile's spelling, such as `UI`. The planner speaks the lane names of `bt`,
  such as `ui`. A reader that joins them maps the names.
- A real run writes more `call` records than the golden transcript. The in-IDE reset calls the bridge inside
  the two reset spans, and the golden leaves them empty.
- A posted click records its point in a separate `press` entry, because its mouse events arrive after the
  gesture returns. The gesture's own entry keeps the target rectangle only.
- The stage marks no point on a macOS host's screen recording. That video is scaled down from the Retina size,
  and the viewer does not scale the points.
- Storage on CI is open.
- The recorder keeps every IDE span of a scenario. A scenario whose IDE ends many spans makes a large
  `spans.jsonl`. No filter by scope exists yet, because no bundle has needed one.

## References

- [A UI scenario leaves one self-contained trace bundle, and the run brings it home as each test ends](../../../../../../plugins/air/openspec/changes/archive/2026-10-09-a-ui-scenario-leaves-one-trace-bundle-that-the-run-brings-home/design.md), the rationale of the trace
- [VM guide](../../../docs/vm-ui-tests.md), section Traces
- [Flow UI Scenario Traces](../../../../../../plugins/air/openspec/specs/air-docs-trace-lane/spec.md)
- [The UI-lane Controller](../vm-lane-suite-selection/spec.md)
- `../crates/avl-trace/testdata/lane-transcript.ndjson`
- `../crates/avl-trace/testdata/example.airtrace/`
- `../crates/avl-trace/testdata/serve-transcript.json`
