---
name: vm-lane-evidence
description: Requirements for what a UI-lane run tells its reader — the event stream, the journal, the dashboard, the verdict, the JUnit XML, the TeamCity messages and the metrics — and for the watchdog that ends a stuck run.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/lane/watchdog.rs
  - community/tools/vm/crates/avl-guest/src/lane/stream.rs
  - community/tools/vm/crates/avl-wire/src/report.rs
  - community/tools/vm/crates/avl-wire/src/report/aggregate.rs
  - community/tools/vm/crates/avl-base/src/report.rs
  - community/tools/vm/crates/avl-base/src/plain.rs
  - community/tools/vm/crates/avl-base/src/journal.rs
  - community/tools/vm/crates/avl-host-sys/src/proc/stream.rs
  - community/tools/vm/crates/avl-report/src/report.rs
  - community/tools/vm/crates/avl-report/src/aggregate.rs
  - community/tools/vm/crates/avl-report/src/aggregate/persist.rs
  - community/tools/vm/crates/avl-junit/src/lib.rs
  - community/tools/vm/crates/avl-junit/src/cases.rs
  - community/tools/vm/crates/avl-report/src/teamcity.rs
  - community/tools/vm/crates/avl-junit/src/performance.rs
  - community/tools/vm/crates/avl-guest/src/lane/performance.rs
  - community/tools/vm/crates/avl-vm/src/daemon/performance.rs
  - community/tools/vm/crates/avl-vm/src/report.rs
  - community/tools/vm/crates/avl-vm/src/report/time.rs
  - community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/verdict.rs
  - community/tools/vm/crates/avl-report/src/digest.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs
  - community/tools/vm/crates/avl-vm/src/cli/tests.rs
---

# vm-lane-evidence

Status: Accepted
Date: 2026-12-29

## Purpose

A run publishes one stream of typed events. The terminal, the journal, the report, the JUnit XML and the TeamCity
messages all derive from it. A watchdog ends a run that stands still, and it leaves the evidence of the reason.
[Suite selection](../vm-lane-suite-selection/spec.md) states which suites run.

## Concepts

The daemon's half and the IDE's half of supervision are in
[Flow UI Scenarios](../../../../../../plugins/air/spec/docs/flow-ui-scenarios.spec.md#supervision-and-evidence).

## Requirements

### Requirement: Supervision and evidence: The output follows the reader

A command MUST answer prose on a terminal and one JSON envelope elsewhere.

#### Scenario: Stdout is a terminal, or a pipe
- **WHEN** stdout is a terminal, or a pipe
- **THEN** the output form follows the reader. With neither `--json` nor `--text`, a command answers prose when stdout
  is a terminal, and one JSON envelope when stdout is not a terminal. An agent's shell pipes stdout, so the agent reads
  the envelope.
  [@test] community/tools/vm/crates/avl-vm/src/cli/tests.rs

### Requirement: Supervision and evidence: One stream has every event

A command MUST publish its progress as one stream of typed events.

#### Scenario: Each reader takes the stream
- **WHEN** each reader takes the stream
- **THEN** a command publishes its progress as one stream of typed events: phases, daemon records, and notes. Each
  reader derives its own form from the one event. The terminal prints lines, `--stream` writes NDJSON on stderr, and a
  sink receives every record in every mode.
  [@test] community/tools/vm/crates/avl-base/src/plain/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/progress/tests.rs

### Requirement: Supervision and evidence: Each run has a journal

Each run MUST have a run id and a journal of every record.

#### Scenario: A run starts and ends, or its journal cannot be written
- **WHEN** a run starts and ends, or its journal cannot be written
- **THEN** `run`, `shard` and `flake` each have a run id and a journal, `<runtime root>/runs/<runId>/events.ndjson`. The
  journal holds every record of the run in order, whatever the output form. It opens with `runStarted`, and it closes
  with `runFinished`, which carries the exit code and the refusal's code. The id is also the holder of each lease that
  the run takes for itself, unless `shard --holder` names one. A journal that cannot be written is noted, and the run
  goes on.
  [@test] community/tools/vm/crates/avl-base/src/journal/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs

### Requirement: Supervision and evidence: A run links its traces

A run in prose MUST name each trace by a link into the viewer.

#### Scenario: A viewer answers, or none does
- **WHEN** a viewer answers, or none does
- **THEN** a `run`, `shard` or `flake` in prose names the run and each scenario's trace by a link into the trace viewer
  on this machine. When no viewer answers, the controller starts `trace.cmd serve` in a session of its own and does not
  wait for it. A command in JSON starts no viewer. `AIR_VM_VIEWER=off` turns the start off.
  [@test] community/tools/vm/crates/avl-vm/src/viewer/tests.rs
  [@test] community/tools/vm/crates/avl-base/src/plain/tests.rs

### Requirement: Supervision and evidence: The dashboard shows the run

A run on a terminal MUST draw a live dashboard of its phases and tests.

#### Scenario: The run has one or several workers
- **WHEN** the run has one or several workers
- **THEN** when the form followed a terminal on stdout and on stderr, `run`, `shard` and `flake` draw a live dashboard.
  The dashboard shows every phase of the run from the start. Each phase is pending, in flight, done, failed, or skipped.
  A skipped phase says why, such as a reused warm daemon.
- **AND** the dashboard asks the terminal for its foreground and background once, before its first frame. It derives its
  colours from them: muted text and each hue read against that background at a contrast of 4.5:1 or more. A terminal
  that does not answer keeps the terminal's own 16 colours. `AIR_VM_THEME=light` or `dark` names the side of such a
  terminal, and no question is asked.
- **AND** the dashboard shows a progress bar over the discovered tests, and the pass, fail and skip counts. It also
  shows the test that runs now. The lines above the dashboard keep each finished phase and each finished test. With one
  worker, the tests are under a header of their class. With two or more workers, each test line names its worker and its
  class.
- **AND** a finished test waits for its trace. The trace is a `trace` label on the line of the test, and the label is an
  OSC 8 link to the trace viewer. The test stops waiting when its trace arrives or when the next test of its worker
  finishes. It also stops when its iteration reports, when its traces phase ends, or when the run ends. The lines after
  a waiting test wait too, so the lines keep the order of the events. The live region shows each waiting test.
- **AND** `run` and `shard` publish one `verdict` record when they have read their reports. The record holds the status,
  the one-line summary, the counts, the failures with their traces, and the rerun commands. It also holds the lanes, the
  lease, the tree and the traces. A refusal before any report, such as a failed build, has no verdict. `flake` has no
  verdict, because its answer is a measurement.
  [@test] community/tools/vm/crates/avl-vm/src/console/state/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/cli/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/console/palette/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/console/dashboard/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs

### Requirement: Supervision and evidence: A form renders the verdict

Each human form MUST render the `verdict` record as the answer of the command.

#### Scenario: The run ends in each form
- **WHEN** the run ends in each form
- **THEN** each human form renders the `verdict` record as the answer of the command. The dashboard draws it as the
  verdict card, and the plain lines write it to stdout as a block. No text answer and no refusal line follow it, but a
  refusal with another code still prints. In JSON, `error.message` is the one-line summary of the verdict, and
  `error.details` holds the data.
  [@test] community/tools/vm/crates/avl-base/src/plain/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/console/state/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/console/dashboard/tests.rs

### Requirement: Supervision and evidence: A card names what is left

The verdict card MUST show each failure and each lease that is still held.

#### Scenario: Tests fail, and a release leaves a worker held
- **WHEN** tests fail, and a release leaves a worker held
- **THEN** the verdict card shows the counts, the time of each phase, and each failed phase with its reason. It shows
  the reason of a verdict that is not a list of failures. A run of two or more lanes has one line for each lane. The
  card shows each failed test with its trace link, and a rerun command for each failed class. A lease that is still
  held, a dirty checkout and traces that were not pulled are named on the card.
- **AND** a release that leaves a worker held fails the release phase. The error names each receipt and the command that
  releases it.
  [@test] community/tools/vm/crates/avl-vm/src/console/state/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs

### Requirement: Supervision and evidence: Plain lines have a heartbeat

A long phase MUST print a heartbeat line in plain output.

#### Scenario: The caller asks for plain lines
- **WHEN** the caller asks for plain lines
- **THEN** other commands, an explicit `--text`, `--stream`, `TERM=dumb` and `AIR_VM_DASHBOARD=off` get plain lines. A
  long phase then prints a heartbeat line at most every 15 seconds. Under a terminal, a one-line status footer stays
  under the lines. None of these asks the terminal for its colours.
  [@test] community/tools/vm/crates/avl-base/src/plain/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/cli/tests.rs

### Requirement: Supervision and evidence: A run knows its typical times

A run MUST state its typical times from the earlier journals.

#### Scenario: A phase takes much longer
- **WHEN** a phase takes much longer
- **THEN** a run states its typical times, read from the journals of earlier runs on this machine. A typical time is the
  median of the newest seven measurements. A thing measured fewer than two times has no typical time.
- **AND** the dashboard compares each phase with its typical time and marks a phase that took much longer. The card
  names each such phase with its reason. It also shows the time left, from the typical time of each class not done yet.
  [@test] community/tools/vm/crates/avl-base/src/history/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/console/state/tests.rs

### Requirement: Supervision and evidence: A build has a summary

The host build MUST publish a `buildSummary` record.

#### Scenario: Bazel ends, and the controller decides about the daemon
- **WHEN** Bazel ends, and the controller decides about the daemon
- **THEN** the host build publishes a `buildSummary` record from the lines that Bazel writes at its end. It holds the
  actions that ran, the actions that a cache answered, and the critical path. The line of the host build shows it, and
  it is the reason of a host build that took much longer.
- **AND** a run says why the controller chose each action on the daemon, the shares and the IDE. Examples are a restart,
  a remount, a relaunch, a reuse, and pushed files. Each choice is a `decision` record with its reason, in every output
  form.
  [@test] community/tools/vm/crates/avl-vm/src/lane/bazel/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/console/state/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/progress/tests.rs

### Requirement: Supervision and evidence: A late push is a note

A pushed file that changed during the iteration MUST be a note.

#### Scenario: The host rebuilds a file during the run
- **WHEN** the host rebuilds a file during the run
- **THEN** a pushed file that the host rebuilt while the iteration ran is a note, not a verdict diagnostic. The pushed
  files are the context plugin files and the lane inputs. The terminal and the run journal show the note, and the report
  carries it in `notes`. The note names the files. The status follows the counts.
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`pushed_file_drift_names_a_file_that_was_rebuilt_under_the_run`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs

### Requirement: Supervision and evidence: The journal has the life of the IDE

The journal MUST name each launch and each exit of the lane IDE.

#### Scenario: The IDE starts and exits
- **WHEN** the IDE starts and exits
- **THEN** the run journal holds the life of the lane IDE. An `ideLaunched` record names the pid, the launch name, the
  launch key and the log directory. An `ideExited` record names the pid, the exit code and the signal. Each record names
  its time. The one exception is the `ideLaunched` record of an IDE that outlived the previous daemon.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs

### Requirement: Supervision and evidence: A ready record has its wait

An `ideReady` record MUST follow each wait for `READY` that holds.

#### Scenario: The IDE starts, is reused, or reloads the bridge
- **WHEN** the IDE starts, is reused, or reloads the bridge
- **THEN** an `ideReady` record follows each wait for `READY` that holds. It is there after a launch, on a reused IDE,
  and after a reload of the bridge plugin. It names the launch, the pid that the bridge answers with, and
  `readyAfterMs`, the time of the wait.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`the_ide_life_records_carry_their_time_and_the_ready_record_its_wait`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`the_ready_record_names_the_launch_the_pid_and_the_wait`)

### Requirement: Supervision and evidence: A timing record has a step

A `timing` record MUST hold the time of a step that no trace bundle holds.

#### Scenario: A reset, a bare suite or a recorder ends
- **WHEN** a reset, a bare suite or a recorder ends
- **THEN** a `timing` record holds the time of a step that no trace bundle holds: its `step`, its `durationMs` and its
  end. The steps are `bare-launch` and `bare-program` of a suite of a bare IDE, the `services-reset` of each reset, and
  the `recorder-close` of each recorded scenario. Its `subject` names the suite or the scenario. After the summary of
  its iteration, `lane-run` writes `lane-run-xml`, `lane-run-quit`, `lane-run-end` and, for a run that is not green or
  that failed an attempt, `lane-run-evidence`. The JUnit XML and the TeamCity messages ignore every `timing` and
  `ideReady` record.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`a_timing_record_names_its_step_its_duration_and_its_subject`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_green_scenario_runs_between_two_resets_and_writes_the_golden_transcript`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/bare.rs (`a_bare_suite_runs_last_on_its_own_ide_and_its_one_request_is_its_instruction`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_steps_after_the_iteration_are_timing_records_after_the_summary`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`a_run_that_its_rerun_made_green_keeps_the_evidence_of_its_failed_attempt`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`the_recorded_stream_renders_its_golden`)

### Requirement: Supervision and evidence: A daemon line is an output record

The journal MUST hold each line of the error stream of the daemon.

#### Scenario: The daemon writes a line during a run
- **WHEN** the daemon writes a line during a run
- **THEN** the run journal holds each line that the daemon writes to its error stream during a run. Each line is an
  `output` record. An example is the line that names a recycle of the lane IDE. The text has no stamp of the daemon, and
  the record has its own time. An `output` record is not progress. It moves no deadline of the daemon or of the
  controller. No `output` record of a run follows its summary.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs

### Requirement: Supervision and evidence: An evidence file can be in the context

The watchdog evidence MUST be able to name a file of an IDE context.

#### Scenario: The watchdog takes a screenshot or a dump
- **WHEN** the watchdog takes a screenshot or a dump
- **THEN** the watchdog evidence may name a file of an IDE context. Examples are a heartbeat screenshot and the thread
  dump before a kill.
  [@test] community/tools/vm/crates/avl-wire/src/report/tests.rs

### Requirement: Supervision and evidence: A dump of a slow step is evidence

The controller MUST fetch the dumps that each `slowStep` record names.

#### Scenario: A step was slow
- **WHEN** a step was slow
- **THEN** the dumps that each `slowStep` record names are evidence too. The controller fetches them beside the report,
  after the files of the expiry, and at most eight. The journal keeps the record as a `runProgress` event.
  [@test] community/tools/vm/crates/avl-wire/src/report/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs

### Requirement: Supervision and evidence: The deadlines follow the phase

The watchdog MUST apply the deadline of the current phase.

#### Scenario: A scenario runs, or the run is between two
- **WHEN** a scenario runs, or the run is between two
- **THEN** the lane daemon has a watchdog of its own. Between two scenarios the progress gap applies. During a scenario
  its active execution timeout applies.
- **AND** an emergency deadline caps the run of the lane daemon. It holds a gap for each scenario and two more, the
  timeout of each scenario, and one minute.
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`the_deadlines_follow_the_phase_and_the_emergency_caps_the_run`)

### Requirement: Supervision and evidence: An expiry kills the IDE run

The watchdog MUST kill the IDE run with a thread dump on its expiry.

#### Scenario: A deadline ends, and the stream blocks
- **WHEN** a deadline ends, and the stream blocks
- **THEN** on expiry the watchdog of the lane daemon kills the IDE run with a thread dump, and then writes
  `watchdogExpired`. So a stream or a standard error that blocks cannot hold the kill. The scenario in flight ends as
  `ABORTED`, and the run starts no further scenario.
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`an_intruder_that_survives_its_dismissal_expires_the_run_and_kills_the_ide`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`the_kill_comes_before_the_expiry_record_so_a_blocked_stream_does_not_hold_it`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_scenario_past_its_timeout_is_aborted_and_no_later_scenario_starts`)

### Requirement: Supervision and evidence: The kill takes the last launch

The kill MUST end the IDE run that the last launch started.

#### Scenario: The expiry comes during a relaunch
- **WHEN** the expiry comes during a relaunch
- **THEN** the kill ends the IDE run that the last launch started, also when the expiry comes during a relaunch. A
  launch publishes its run as the target, and a quit clears it.
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`the_kill_target_is_the_run_of_the_last_launch_and_a_quit_clears_it`)

### Requirement: Supervision and evidence: A stuck run thread is told

The watchdog MUST wait one minute for the run thread after the kill.

#### Scenario: The thread completes, or does not
- **WHEN** the thread completes, or does not
- **THEN** after the kill the watchdog waits one minute for the run thread to complete. A run thread that does not
  complete in that time waits on something other than the IDE, and the run log says so.
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`a_run_thread_that_completes_after_the_kill_ends_the_wait_without_a_note`)

### Requirement: Supervision and evidence: An ended supervisor is reaped

The spawner of a supervisor MUST reap it when it ends.

#### Scenario: A supervisor ends
- **WHEN** a supervisor ends
- **THEN** `lane-run` and the lane daemon reap each supervisor that they spawned and that ended. A supervisor that
  nobody reaps stays a zombie, and the identity check reads a zombie as a live supervisor.
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/tests.rs (`an_ended_supervisor_stays_a_zombie_until_its_parent_reaps_it`)
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/tests.rs (`a_zombie_supervisor_reads_as_alive_and_only_its_reap_repairs_a_run_it_left_running`)

### Requirement: Supervision and evidence: An intruder has one dismissal

The first modal intruder of a run MUST get one dismissal.

#### Scenario: The intruder closes, or stays
- **WHEN** the intruder closes, or stays
- **THEN** the first modal intruder of a run gets one dismissal. An intruder that the next tick still sees expires the
  run as `ide_intrusion`, and the detail names the dismissal.
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`an_intruder_that_survives_its_dismissal_expires_the_run_and_kills_the_ide`)

### Requirement: Supervision and evidence: A slow step has a dump

A step that is open past 30 s MUST get one dump of the IDE.

#### Scenario: A step hangs, also in a reload of the bridge
- **WHEN** a step hangs, also in a reload of the bridge
- **THEN** a step of the lane daemon that is open past 30 s gets the dump of the IDE once. A run has at most four such
  dumps. The dump is a file under `slow-steps`, a `slowStep` record, and an attachment of the trace.
- **AND** the dump of the IDE comes from the dump route of the resident plugin, not from the request endpoint of the
  bridge. The resident plugin never unloads, so a step that hangs in a reload of the bridge plugin or of Air gets the
  dump too.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_failed_slow_instruction_is_typed_photographed_and_dumped`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`the_ide_dump_comes_from_the_resident_route_while_the_bridge_unloads`)
  [@test] plugins/air/tests/integration/bridge/tests/AirUiTestDumpRouteTest.kt

### Requirement: Supervision and evidence: The stream gives the XML

The controller MUST write the JUnit XML from the run stream.

#### Scenario: The run has passed, failed and skipped scenarios
- **WHEN** the run has passed, failed and skipped scenarios
- **THEN** the controller writes the JUnit XML of a run from its run stream. The XML holds one `testsuite` for each test
  class. Each scenario is one `testcase`: its class is the `testClassName` of the document, and its name is the
  scenario. A failure holds its type, the first line of its message, and the message and the detail as CDATA. A skip
  holds its reason. A prologue failure is one case named after the suite.
  [@test] community/tools/vm/crates/avl-junit/src/tests.rs (`the_recorded_stream_renders_its_golden`)
  [@test] community/tools/vm/crates/avl-junit/src/tests.rs (`the_rendered_document_reads_back_with_the_counts_of_the_stream`)
  [@test] community/tools/vm/crates/avl-junit/src/cases/tests.rs (`a_typed_failure_keeps_its_type_message_and_detail`)

### Requirement: Supervision and evidence: A cut-off run fails

A run that the stream cuts off MUST fail in the XML.

#### Scenario: A scenario did not finish, or a class has no record
- **WHEN** a scenario did not finish, or a class has no record
- **THEN** a run that the stream cuts off fails in the XML. A scenario that started and never finished fails as
  `unfinished`. A class of the plan that no record reached fails as `unreported`, in one case named after the class. A
  class of the plan and a class of a record match by the name without the package.
  [@test] community/tools/vm/crates/avl-junit/src/tests.rs (`a_cut_off_run_fails_its_unfinished_scenario_and_the_suite_it_never_reached`)
  [@test] community/tools/vm/crates/avl-junit/src/cases/tests.rs (`a_plan_of_simple_names_is_reached_by_records_of_fqns`)
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`a_plan_of_simple_names_is_covered_by_records_of_fqns`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`a_plan_of_simple_names_is_reached_by_records_of_fqns`)

### Requirement: Supervision and evidence: A case can have a label

The XML and the messages MUST name each case with the label of its iteration.

#### Scenario: The plan has a case label
- **WHEN** the plan has a case label
- **THEN** the plan record of an iteration can hold a case label. Then the XML and the TeamCity service messages name
  each case of that iteration `<name> [<label>]`. A case is a scenario, a prologue failure, or a class that no record
  reached. The run report and the result of `lane-run` name a case without the label.
  [@test] community/tools/vm/crates/avl-junit/src/tests.rs (`the_case_label_of_a_plan_ends_the_name_of_each_case_of_its_iteration`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`the_case_label_of_a_plan_ends_the_name_of_each_case_of_its_iteration`)

### Requirement: Supervision and evidence: An iteration has its XML

The XML of each iteration MUST be beside its report.

#### Scenario: The iteration ends, or a write fails
- **WHEN** the iteration ends, or a write fails
- **THEN** the XML of each iteration is `<iterationId>.xml` beside the report of the iteration. The XML of the command
  goes to the file that `JB_XML_OUTPUT_FILE` names, else to the file that `XML_OUTPUT_FILE` names. The controller writes
  it again after each iteration and at the end of the run. A write that fails is a note, and the run goes on.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/results/tests.rs (`a_bazel_test_gets_the_xml_of_the_command_and_each_report_gets_its_own`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/results/tests.rs (`a_write_that_fails_is_noted_when_the_readers_detach`)
  [@test] community/tools/vm/crates/avl-junit/src/tests.rs (`the_named_file_wins_over_the_bazel_file_and_a_blank_name_is_none`)

### Requirement: Supervision and evidence: A TeamCity step gets messages

The controller MUST write the TeamCity messages as the records arrive.

#### Scenario: The controller is a build step, or a Bazel test
- **WHEN** the controller is a build step, or a Bazel test
- **THEN** the controller is the build step of a TeamCity build when `TEAMCITY_VERSION` is set and `XML_OUTPUT_FILE` is
  not. Then it writes the TeamCity service messages on stdout as the records arrive. A test class is a suite, and a case
  is `<testClassName>.<scenario>`. A failure is `testFailed` with the failure chain as its details. A skip is
  `testIgnored`. `testFinished` holds the duration. The flow of each message is its worker.
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`the_recorded_stream_renders_its_golden`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`each_worker_is_its_own_flow`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`the_build_step_is_a_teamcity_agent_outside_a_bazel_test`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/results/tests.rs (`a_teamcity_build_step_gets_the_messages_of_the_stream_and_of_each_trace`)

### Requirement: Supervision and evidence: A metric is metadata

A note and a metric of a scenario MUST be `testMetadata`.

#### Scenario: A scenario reports them, and a trace arrives
- **WHEN** a scenario reports them, and a trace arrives
- **THEN** a note of a scenario is a text `testMetadata`, and a metric of a scenario is a `number` one. A trace that
  arrives publishes its zip once under `air-traces/<worker>/<iterationId>`. It names the bundle as an `artifact` and its
  video as a `video`.
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`the_recorded_stream_renders_its_golden`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`a_zip_is_published_once_for_its_bundles`)

### Requirement: Supervision and evidence: A metric has an IJ Perf file

The controller MUST write the IJ Perf file of each scenario with a series.

#### Scenario: The scenario reported metrics
- **WHEN** the scenario reported metrics
- **THEN** for a run on the lane daemon, the controller writes the IJ Perf file `metrics.performance.json` of each
  scenario that reported metrics. `lane-run` writes the same file after its run. The lane document names the series of
  each such scenario. A series holds the test class, the scenario, the dashboard project and method, and an artifact
  path. The controller writes the file to `<iterationId>.performance/<artifactPath>` beside the report of the iteration.
  Its build is the `build.txt` of the IDE distribution without the product code. A macOS app holds the file in
  `Contents/Resources`, and every other distribution at its root, as production does. A TeamCity build step publishes
  the file once under its artifact path.
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`the_recorded_stream_renders_its_golden`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`a_macos_app_holds_the_build_file_in_its_resources_and_every_other_distribution_at_its_root`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`the_build_drops_the_product_code_and_keeps_every_other_form`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`a_file_is_published_once_into_its_directory`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`a_lane_that_names_series_plans_them_with_the_build_and_another_lane_plans_nothing`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`the_ide_build_of_a_build_file_drops_the_product_code_and_names_a_read_failure_and_an_empty_file`)
  [@test] community/tools/vm/crates/avl-junit/src/teamcity/tests.rs (`a_file_is_published_into_its_directory_with_its_path_escaped`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/results/tests.rs (`a_teamcity_build_step_writes_and_publishes_the_ij_perf_file_of_each_planned_scenario`)

### Requirement: Supervision and evidence: The passes give a median

The file of a series MUST hold the median of each metric over the passes.

#### Scenario: A pass fails, or runs again
- **WHEN** a pass fails, or runs again
- **THEN** a scenario can run in passes, and each pass is a case of its own. The lane document then names one series for
  each pass, all with the same artifact path. The file of the series holds the median of each metric over the passes. A
  rerun counts with its last attempt. Only the passes that passed count, and when no pass passed, every pass counts.
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`the_passes_of_a_scenario_write_one_file_with_their_median`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`the_median_of_the_passes_keeps_one_noisy_pass_out`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`a_failed_pass_does_not_count_while_another_pass_passed`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`the_last_attempt_of_a_rerun_counts`)
  [@test] community/tools/vm/crates/avl-wire/src/program/lane/tests.rs (`the_passes_of_one_scenario_share_the_artifact_path_of_their_series`)

### Requirement: Supervision and evidence: A name gives the metric kind

The suffix or the prefix of a metric name MUST give its kind.

#### Scenario: A metric is a duration, a growth or a counter
- **WHEN** a metric is a duration, a growth or a counter
- **THEN** a metric whose name ends with `Ms` is a duration. A metric whose name starts with `growth.` is the counter
  `<name>.x100` of its value times 100. Every other metric is a counter. The file keeps whole numbers, so each value is
  rounded, and a half goes up.
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`a_duration_a_growth_and_a_counter_keep_whole_numbers`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`a_value_out_of_the_range_of_an_int_is_held_to_it`)

### Requirement: Supervision and evidence: A scenario without a series has no file

A scenario without a series MUST get no file and no note.

#### Scenario: The scenario is a warm-up, or the plan is wrong
- **WHEN** the scenario is a warm-up, or the plan is wrong
- **THEN** a scenario that reported metrics and has no series, such as a warm-up, gets no file and no note. Its metrics
  still reach TeamCity as `testMetadata`. A plan that the controller or `lane-run` cannot read is a note. A lane
  document whose series collide or leave their directory is refused.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/results/tests.rs (`a_scenario_with_metrics_and_no_series_gets_no_file_and_no_note`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`a_case_with_metrics_and_no_series_writes_no_file`)
  [@test] community/tools/vm/crates/avl-junit/src/performance/tests.rs (`a_plan_that_cannot_be_made_says_why`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/performance/tests.rs (`a_plan_that_cannot_be_made_is_a_note`)
  [@test] community/tools/vm/crates/avl-wire/src/program/lane/tests.rs (`a_performance_series_that_would_collide_or_leave_its_directory_is_refused`)

### Requirement: Supervision and evidence: A report has one case for each scenario

The run report MUST hold one case for each scenario of the stream.

#### Scenario: A run passes, is killed, or has an old report
- **WHEN** a run passes, is killed, or has an old report
- **THEN** the run report is of schema 3. It holds one case for each scenario, each failed container and each skipped
  container of the run stream, in the order of their start. A case that never finished is an active test instead. The
  report holds no count of a JUnit XML, no source of one and no suite. A report of schema 2 is refused by its version.
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`a_healthy_run_is_passed_and_explains_nothing`)
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`the_cases_are_in_start_order`)
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`the_stream_names_the_test_a_killed_run_died_on`)
  [@test] community/tools/vm/crates/avl-wire/src/report/tests.rs (`a_report_of_schema_2_is_refused_by_its_version`)

### Requirement: Supervision and evidence: A report keeps the typed failure

A failure of the report MUST keep the type, the message and the detail of the stream.

#### Scenario: A test fails
- **WHEN** a test fails
- **THEN** a failure of the report keeps the type, the message and the detail that the stream sent
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`a_typed_failure_keeps_its_type_message_and_detail`)

### Requirement: Supervision and evidence: A summary matches its stream

Each count of the summary MUST equal the records of its stream.

#### Scenario: A count differs, or the run failed as a whole
- **WHEN** a count differs, or the run failed as a whole
- **THEN** each count of the summary is compared with the records of its stream. A count that differs is a diagnostic,
  so the run is an `infrastructure_error`.
- **AND** a run that failed as a whole has a `runFailed` or a `watchdogExpired` record and no failed case. Its record is
  its diagnostic, and its `hasFailures` contradicts nothing.
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`the_summary_and_the_stream_are_reconciled_field_by_field`)
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`a_run_that_failed_as_a_whole_explains_its_has_failures`)

### Requirement: Supervision and evidence: A skip has its reason

A skipped case MUST name the reason of its skip.

#### Scenario: A test is skipped
- **WHEN** a test is skipped
- **THEN** a skipped case names the reason of its `testSkipped` record as `reason`, as the JUnit XML does. A case that
  ran has no reason.
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`a_skipped_case_carries_the_reason_of_its_skip`)

### Requirement: Supervision and evidence: The recorder is a second account

Each case MUST name the status of its trace bundle.

#### Scenario: The recorder and the stream agree, or not
- **WHEN** the recorder and the stream agree, or not
- **THEN** the recorder is the second account of each case. The case names the status of its trace bundle as `recorded`.
  A status of the recorder's `done` that contradicts the stream is a diagnostic. A case with no bundle and a bundle the
  recorder never closed are not compared, and a traces error decides nothing.
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`the_recorder_is_the_second_account_of_each_case`)
  [@test] community/tools/vm/crates/avl-report/src/report/tests.rs (`traces_are_carried_and_never_decide_the_verdict`)

### Requirement: Supervision and evidence: A verdict merges the shards

A shard verdict MUST hold the cases of every shard in the order of their start.

#### Scenario: Several shards end
- **WHEN** several shards end
- **THEN** the controller reads no result file of the guest. A shard verdict and a flake summary are of aggregate schema
  2. A shard verdict holds the cases of every shard in the order of their start.
  [@test] community/tools/vm/crates/avl-report/src/aggregate/tests.rs (`merged_cases_are_ordered_by_instant_across_shards`)
  [@test] community/tools/vm/crates/avl-wire/src/report/aggregate/tests.rs

### Requirement: Supervision and evidence: A report tells the time

`report time` MUST say where the time of a run went.

#### Scenario: The user names a run, with or without a baseline
- **WHEN** the user names a run, with or without a baseline
- **THEN** `report time <run or iteration>` says where the time of a run went. It reads the journal of the run, the
  report of each iteration and the spans of the trace bundles, and needs no worker. The answer is the total, and the
  time inside the test cases and outside them. It adds the launches of the lane IDE and the time of the `restart` spans.
  It shows the time of each `relaunch` part, such as the wait for the process. It also names the ten longest test cases
  and the ten lane spans with the most self time. An iteration id names that iteration of the newest run that reported
  it. A file that cannot be read is a note of the answer.
- **AND** with `--baseline <run or iteration>`, `report time` adds the ratio of each test class, this run over the
  baseline. It also adds the median ratio over the classes that took more than 5 s in the baseline.
  [@test] community/tools/vm/crates/avl-vm/src/report/time/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/cli/tests.rs
