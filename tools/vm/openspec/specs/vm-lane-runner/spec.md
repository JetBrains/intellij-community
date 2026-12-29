---
name: vm-lane-runner
description: Requirements for the lane daemon and for `lane-run` — the protocol of the daemon, one iteration, the reruns, the split of a lane over runners, and the host, the display and the remote container of a direct run.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/lane/identity.rs
  - community/tools/vm/crates/avl-guest/src/lane/context.rs
  - community/tools/vm/crates/avl-guest/src/lane/context/remote.rs
  - community/tools/vm/crates/avl-guest/src/lane/context/remote/tar.rs
  - community/tools/vm/crates/avl-guest/src/lane/channel.rs
  - community/tools/vm/crates/avl-guest/src/lane/ide.rs
  - community/tools/vm/crates/avl-guest/src/lane/inputs.rs
  - community/tools/vm/crates/avl-guest/src/lane/iteration.rs
  - community/tools/vm/crates/avl-guest/src/lane/readiness.rs
  - community/tools/vm/crates/avl-guest/src/lane/program.rs
  - community/tools/vm/crates/avl-guest/src/lane/values.rs
  - community/tools/vm/crates/avl-guest/src/lane/host_ids.rs
  - community/tools/vm/crates/avl-guest/src/lane/live.rs
  - community/tools/vm/crates/avl-guest/src/lane/live/central.rs
  - community/tools/vm/crates/avl-guest/src/lane/live/home.rs
  - community/tools/vm/crates/avl-guest/src/lane/recycle.rs
  - community/tools/vm/crates/avl-guest/src/lane/watchdog.rs
  - community/tools/vm/crates/avl-guest/src/lane/stream.rs
  - community/tools/vm/crates/avl-guest/src/lane/build_log.rs
  - community/tools/vm/crates/avl-guest/src/lane/remote_project.rs
  - community/tools/vm/crates/avl-guest/src/lane/ide/restart.rs
  - community/tools/vm/crates/avl-guest/src/lane/context/options/*.xml
  - community/tools/vm/crates/avl-vm/src/console.rs
  - community/tools/vm/crates/avl-vm/src/console/**
  - community/tools/vm/crates/avl-guest/src/lane/performance.rs
  - community/tools/vm/crates/avl-guest/src/lane/run_result.rs
  - community/tools/vm/crates/avl-vm/src/daemon/performance.rs
  - community/tools/vm/crates/avl-vm/src/daemon/results.rs
  - community/tools/vm/crates/avl-vm/src/report.rs
  - community/tools/vm/crates/avl-vm/src/report/time.rs
  - community/tools/vm/crates/avl-vm/src/worker/hypervisor.rs
  - community/tools/vm/crates/avl-vm/src/worker/tart.rs
  - community/tools/vm/crates/avl-vm/src/worker/docker.rs
  - community/tools/vm/crates/avl-vm/src/worker/docker/remote.rs
  - community/tools/vm/crates/avl-vm/src/worker/container.rs
  - community/tools/vm/crates/avl-vm/src/worker/channel/container.rs
  - community/tools/vm/crates/avl-vm/src/worker/channel/container/published.rs
  - community/tools/vm/crates/avl-vm/src/worker/container/install.rs
  - community/tools/vm/crates/avl-vm/src/worker/parallels.rs
  - community/tools/vm/crates/avl-vm/src/daemon/build.rs
  - community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/command.rs
  - community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/host.rs
  - community/tools/vm/crates/avl-vm/src/daemon/state.rs
  - community/tools/vm/crates/avl-vm/src/daemon/http.rs
  - community/tools/vm/crates/avl-vm/src/daemon/http/connector.rs
  - community/tools/vm/crates/avl-vm/src/daemon/testing.rs
  - community/tools/vm/crates/avl-vm/src/daemon/fixture.rs
  - community/tools/vm/crates/avl-vm/src/daemon/leased.rs
  - community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/iterate.rs
  - community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/run.rs
  - community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/slot.rs
  - community/tools/vm/crates/avl-vm/src/daemon/slot/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/space.rs
  - community/tools/vm/crates/avl-vm/src/daemon/space/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/start.rs
  - community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/verdict.rs
  - community/tools/vm/crates/avl-vm/src/lane/lanes.rs
  - community/tools/vm/crates/avl-vm/src/lane/env.rs
  - community/tools/vm/crates/avl-vm/src/lane/ide.rs
  - community/tools/vm/crates/avl-vm/src/lane/bazel.rs
  - community/tools/vm/crates/avl-vm/src/lane/affected.rs
  - community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/pool.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/lifecycle.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/tart.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/docker.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/remote.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/parallels.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/tests.rs
  - community/tools/vm/crates/avl-vm/src/worker/lease.rs
  - community/tools/vm/crates/avl-vm/src/worker/lease/set.rs
  - community/tools/vm/crates/avl-vm/src/worker/run_marker.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/exec.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/ls.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/pull.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/peekaboo.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/vnc.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/status.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/exec/tests.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/ls/tests.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/testing.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/pull/tests.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/peekaboo/tests.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/vnc/tests.rs
  - community/tools/vm/crates/avl-vm/src/lane/observe/status/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/plan.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/baseline.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/plan/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/baseline/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/command.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/flake/plan.rs
  - community/tools/vm/crates/avl-vm/src/daemon/flake.rs
  - community/tools/vm/crates/avl-vm/src/daemon/flake/plan/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/flake/command.rs
  - community/tools/vm/crates/avl-vm/src/daemon/flake/command/tests.rs
  - community/tools/vm/crates/avl-vm/src/main.rs
  - community/tools/vm/crates/avl-vm/src/cli.rs
  - community/tools/vm/crates/avl-vm/src/viewer.rs
  - community/tools/vm/crates/avl-vm/src/cli/tests.rs
---

# vm-lane-runner

Status: Accepted
Date: 2026-12-29

## Purpose

The `lane-daemon` verb of the guest agent runs the iterations of a lane on a worker. `lane-run` runs one iteration from
a runfiles tree with no control channel, for a Bazel test and for a TeamCity build.
[Worker lease](../vm-lane-worker-lease/spec.md#the-worker-lease-and-the-warm-daemon) states when the daemon starts
again.

## Requirements

### Requirement: The lane-daemon verb: The run slot holds the verb

The run slot MUST hold the `lane-daemon` verb of the installed agent.

#### Scenario: The controller starts the daemon
- **WHEN** the controller starts the daemon
- **THEN** the run slot of a worker holds the `lane-daemon` verb of the installed guest agent, for every lane
- **AND** the run slot holds the verb. It gets the state directory, the port, the launch digest, the runtime descriptor,
  the runfiles root, the IDE root and the home. The home is in the state directory.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests/launch.rs (`the_daemon_runner_starts_the_lane_daemon_verb_of_the_installed_agent`)

### Requirement: The lane-daemon verb: The runner option is gone

A command line with `--runner` MUST be a usage refusal.

#### Scenario: The caller names a runner
- **WHEN** the caller names a runner
- **THEN** the controller has no `--runner` option any more. A command line that still names it is a usage refusal.
  [@test] community/tools/vm/crates/avl-vm/src/cli/tests.rs (`a_command_line_with_the_retired_runner_option_is_refused`)

### Requirement: The lane-daemon verb: The daemon speaks one protocol

The controller MUST refuse a daemon of another protocol.

#### Scenario: The daemon speaks another protocol
- **WHEN** the daemon speaks another protocol
- **THEN** the verb speaks protocol 6. The controller refuses a daemon that speaks another protocol, and it names both
  versions.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`the_lane_daemon_speaks_protocol_6`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/http/tests.rs (`daemon_status_answers_only_the_daemon_this_controller_launched`)

### Requirement: The lane-daemon verb: An old daemon is retired

The controller MUST retire the JVM daemon of an older controller.

#### Scenario: The guest holds the older daemon
- **WHEN** the guest holds the older daemon
- **THEN** a guest can still hold the JVM daemon of an older controller, which speaks protocol 5. The controller retires
  it as a daemon of another launch, and a run starts the lane daemon in its place. The status of that daemon still
  decodes, and the slot probe never reads it as parked.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/http/tests.rs (`a_leftover_jvm_daemon_is_another_daemon`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/warm.rs (`a_leftover_jvm_daemon_is_retired_and_the_lane_daemon_started`)
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`a_status_of_either_runner_decodes`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/slot/tests.rs (`only_an_answering_idle_daemon_reads_as_parked`)

### Requirement: The lane-daemon verb: An old record still reads

The reader MUST ignore the runner fields of an older daemon record.

#### Scenario: The record is of an older controller
- **WHEN** the record is of an older controller
- **THEN** a daemon record of an older controller can name the runner of its daemon and a runtime digest. The reader
  ignores both fields, and `daemon status` names no runner.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/state/tests.rs (`a_state_reads_only_with_every_field`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests/daemon.rs (`command_daemon_status_reports_the_daemons_own_account`)

### Requirement: The lane-daemon verb: No route quiesces a share

Protocol 6 MUST have no route that quiesces the shares.

#### Scenario: The controller reads a status
- **WHEN** the controller reads a status
- **THEN** Protocol 6 has no route that quiesces the shares, and its status has no quiesce field and no metaspace field
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`routes_are_matched_the_way_the_daemon_routes_them`)
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`a_status_of_either_runner_decodes`)

### Requirement: The lane-daemon verb: A run names its lane

The run request MUST name the lane and the digests of the lane inputs.

#### Scenario: The selection has a lane, or none
- **WHEN** the selection has a lane, or none
- **THEN** the run request of the verb names the lane and the digests of the three lane inputs. A selection of no lane
  is refused before the request goes out.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`the_run_request_names_the_lane_inputs_for_the_lane_daemon_only`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/execution.rs (`the_lane_daemon_gets_the_lane_and_the_digests_of_the_lane_inputs`)

### Requirement: The lane-daemon verb: A boot publishes its state file

The daemon MUST publish a private state file at its boot.

#### Scenario: The daemon boots
- **WHEN** the daemon boots
- **THEN** at its boot the verb empties its jar store and removes the state file of the previous daemon. It then
  publishes a state file with the mode 0600, which names the protocol, the port and the token.
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`the_state_file_names_the_channel_and_the_status_answers_protocol_6`)

### Requirement: The lane-daemon verb: A token and a digest are checked

The daemon MUST refuse a request with another token.

#### Scenario: The token or the digest is wrong
- **WHEN** the token or the digest is wrong
- **THEN** a request with another token gets 401. The verb stores a pushed file only under the digest of its bytes.
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`the_state_file_names_the_channel_and_the_status_answers_protocol_6`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`the_jar_push_stores_a_file_under_the_digest_of_its_bytes`)

### Requirement: The lane-daemon verb: One iteration runs at a time

The daemon MUST run one iteration at a time.

#### Scenario: A second run, a stale run or a shutdown arrives
- **WHEN** a second run, a stale run or a shutdown arrives
- **THEN** the verb runs one iteration at a time, and it refuses a run of another launch digest as `stale-daemon`. After
  `/shutdown` it refuses each run as `shutting-down`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`one_run_at_a_time_and_an_ide_stop_without_an_ide`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`a_run_streams_its_records_and_a_stale_one_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`a_shutdown_wakes_the_verb_and_refuses_later_runs`)

### Requirement: The lane-daemon verb: A run streams its records

`/run` MUST stream one record per chunk.

#### Scenario: An iteration runs
- **WHEN** an iteration runs
- **THEN** `/run` streams one record per chunk, from `runStarted` to `summary`. A run that names no lane is a failed
  iteration.
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`a_run_streams_its_records_and_a_stale_one_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/http/tests.rs (`a_streamed_answer_sends_one_chunk_per_write_and_skips_an_empty_one`)

### Requirement: The lane-daemon verb: An iteration writes its XML

An iteration MUST write the JUnit XML of its stream.

#### Scenario: The reader of the stream goes away
- **WHEN** the reader of the stream goes away
- **THEN** an iteration writes the JUnit XML of its run stream to `test.xml` of its iteration directory, and `/results`
  serves that file. The stream keeps its records for the XML, also after the reader of the stream went away.
  [@test] community/tools/vm/crates/avl-guest/src/lane/stream/tests.rs (`the_cases_of_a_broken_stream_still_render_the_junit_xml`)

### Requirement: The lane-daemon verb: A direct run has one iteration

`lane-run` MUST run one iteration with no control channel.

#### Scenario: The iteration passes, or fails
- **WHEN** the iteration passes, or fails
- **THEN** `lane-run` runs one iteration of a lane from a runfiles tree, with no control channel. It stores the lane
  inputs and the context plugins of the descriptor in the jar store by digest. It then runs the iteration that a `/run`
  runs. It quits the IDE at the end, and it exits 0 only for a summary with no failure. A stream without a summary is
  not green.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`only_a_summary_without_failures_is_green`)

### Requirement: The lane-daemon verb: A direct run writes the XML

`lane-run` MUST write the JUnit XML to the file of the Bazel test.

#### Scenario: The iteration ends, or the write fails
- **WHEN** the iteration ends, or the write fails
- **THEN** `lane-run` writes the JUnit XML of the iteration into its run directory. It also writes the XML to the file
  that `JB_XML_OUTPUT_FILE` names, else to the file that `XML_OUTPUT_FILE` names. Bazel and bt count the cases of that
  file, so a write that fails fails the run.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_junit_xml_goes_to_the_run_directory_and_to_the_file_of_the_bazel_test`)

### Requirement: The lane-daemon verb: A failed scenario runs again

`lane-run` MUST run each failed scenario once more on a new IDE process.

#### Scenario: A scenario fails once, or twice
- **WHEN** a scenario fails once, or twice
- **THEN** `lane-run` runs each failed scenario of the lane IDE once more. The reruns start after the last suite of the
  lane IDE and before the suites of a variant. The failed scenarios of a variant rerun after the last suite of that
  variant. The IDE is recycled once before the first rerun. So each rerun runs on a new IDE process on the same context,
  after the reset of its scenario. The prologue of a suite runs again before the reruns of the suite. A note on the run
  stream names the scenarios, and a note at the end says how many passed. The lane daemon of a worker reruns no
  scenario, so a run of the controller shows each flake.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/reruns.rs (`a_failed_scenario_runs_once_more_on_a_recycled_ide_and_its_pass_clears_the_failure`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/reruns.rs (`a_scenario_that_fails_twice_stays_failed_after_one_rerun`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/reruns.rs (`a_runner_without_a_rerun_reruns_nothing_and_injects_nothing`)

### Requirement: The lane-daemon verb: A break has no rerun

No scenario MUST run again when more than 3 failed.

#### Scenario: Many scenarios fail, or the budget is short
- **WHEN** many scenarios fail, or the budget is short
- **THEN** no scenario reruns when more than 3 scenarios and suite prologues failed, because that is a break and not a
  flake. No scenario reruns after the watchdog ended the run, on an exhausted isolation, or in the live lane. No
  scenario reruns either when the budget left is shorter than what one recycle can take, 13 minutes. A note names the
  reason. A failed suite prologue, an aborted scenario, a skipped scenario and a scenario of a bare IDE get no rerun. A
  recycle before the reruns that fails ends the reruns, and a prologue that fails ends the reruns of its suite. A note
  names each, and the failures stay.
  [@test] community/tools/vm/crates/avl-guest/src/lane/rerun/tests.rs (`no_rerun_past_the_limit_after_an_expiry_on_an_exhausted_isolation_in_the_live_lane_or_short_of_budget`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/reruns.rs (`more_failed_scenarios_than_the_limit_or_too_little_budget_rerun_none`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/reruns.rs (`a_recycle_that_fails_before_the_rerun_leaves_the_failure`)

### Requirement: The lane-daemon verb: A passed rerun clears the failure

A pass of the rerun MUST take the first failure out of the counts.

#### Scenario: The rerun passes, or fails
- **WHEN** the rerun passes, or fails
- **THEN** a rerun is a second case of the same id on the run stream. A pass of the rerun takes the failure of the first
  attempt out of the counts of the summary. So a run whose every failure passed on its rerun is green, and `lane-run`
  exits 0. A scenario that fails both attempts counts as one failure. The JUnit XML keeps both attempts in the order of
  the stream, under the same class and name. The result of the run names no test that passed on its rerun. A failed case
  that a later case of the same class and name passed is flaky for bt, and not a failure.
  [@test] community/tools/vm/crates/avl-guest/src/lane/stream/tests.rs (`a_later_pass_of_a_failed_scenario_clears_its_failure_in_the_counts`)
  [@test] community/tools/vm/crates/avl-junit/src/tests.rs (`a_failure_that_a_later_pass_follows_is_no_failed_case_and_the_xml_keeps_both_attempts`)
  [@test] community/tools/bt/crates/bt-core/src/result/tests.rs (`a_failed_case_that_a_later_case_of_its_name_passed_is_flaky`)

### Requirement: The lane-daemon verb: A rerun uses the run budget

A rerun MUST spend the budget of the run.

#### Scenario: The budget ends during a rerun
- **WHEN** the budget ends during a rerun
- **THEN** the rerun spends the budget of the run. The watchdog ends a rerun at the end of the budget as it ends any
  scenario. The run then keeps its `lane-run-budget` build problem, and the hard stop writes the open rerun as
  unfinished.
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`the_run_budget_caps_every_deadline_and_ends_the_run_as_run_budget_timeout`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/monitor/tests.rs (`a_cut_off_run_gets_its_open_case_unfinished_and_its_planned_cases_skipped`)

### Requirement: The lane-daemon verb: A failure can be injected

`AIR_LANE_INJECT_FAILURE` MUST fail the named scenarios on purpose.

#### Scenario: The value is right, or wrong
- **WHEN** the value is right, or wrong
- **THEN** `AIR_LANE_INJECT_FAILURE` fails named scenarios on purpose, so a run proves the rerun with a real lane IDE.
  Its value is a list of `first:<scenario>` and `every:<scenario>`, separated by `;`. The scenario is a name or a key.
  `first` fails the first attempt, and `every` fails each attempt. The injected failure has the type
  `lane_injected_failure`, and it comes after the body of the scenario and before its reset after. A note at the start
  of the run names each injection. Another value is refused with `lane_run_inject_failure`, and the refusal names the
  part.
  [@test] community/tools/vm/crates/avl-guest/src/lane/rerun/tests.rs (`the_injected_failures_come_from_the_variable_and_a_malformed_one_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/reruns.rs (`a_failed_scenario_runs_once_more_on_a_recycled_ide_and_its_pass_clears_the_failure`)

### Requirement: The lane-daemon verb: A run directory has an order

`lane-run` MUST take its run directory from the flag, the variable or the test directory.

#### Scenario: The caller gives some of them
- **WHEN** the caller gives some of them
- **THEN** `lane-run` takes its run directory from `--runtime-root`, then `$AIR_LANE_RUNTIME_ROOT`, then
  `$TEST_TMPDIR/air-lane`. A Bazel `--test_filter` adds selectors, and `$JB_TEST_JUNIT5_FILTERS` adds JUnit5 filters.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_run_directory_comes_from_the_flag_the_variable_or_the_test_directory`)

### Requirement: The lane-daemon verb: A Bazel shard is refused

`lane-run` MUST refuse a run of more than one Bazel shard.

#### Scenario: Bazel splits the test
- **WHEN** Bazel splits the test
- **THEN** `lane-run` refuses a run that Bazel splits into more than one shard, because a lane IDE takes the fixed
  bridge port. The lane test touches no shard status file, so Bazel refuses such a run too where its check is on.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`a_run_of_more_than_one_shard_is_refused`)

### Requirement: The lane-daemon verb: A TeamCity flag is taken

`lane-run` MUST take the JVM flags of a TeamCity UI job.

#### Scenario: A flag is known, ignored or unknown
- **WHEN** a flag is known, ignored or unknown
- **THEN** `lane-run` takes the `--jvm_flag` arguments of a TeamCity UI job, in the joined and in the two-token form.
  The runner index and count of the job split the selected suites of the lane. `lane-run` ignores `java.awt.headless`,
  with a note in the run stream. It refuses another flag with `lane_run_jvm_flag`, and the refusal names the property
  and never its value.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`lane_run_takes_the_jvm_flags_of_the_teamcity_ui_job_in_both_forms`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_runner_flags_split_the_lane_and_each_ignored_flag_gives_one_note`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`an_unknown_jvm_flag_or_a_split_that_is_not_one_is_refused_by_name`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`the_notes_of_a_lane_run_follow_the_start_of_the_run`)

### Requirement: The lane-daemon verb: The durations split the lane

The runners MUST split the lane by the durations of its season.

#### Scenario: The season file is there, or missing
- **WHEN** the season file is there, or missing
- **THEN** with `idea.tests.duration.bucketing.enabled=true` and the season of `idea.bucketing.season`, the runners
  split the lane by the durations of `<season>.csv` of `--season-dir`. `air_lane_test` names
  `tests/classes-duration/seasons`, the season files of the JVM duration bucketing. A row is
  `<test class>,<milliseconds>`, keyed by the simple class name. `lane-run` skips a row in another form. The longest
  suite goes first, to the runner with the least expected total. Equal durations go in the order of the class name, and
  equal totals to the lower index. A suite that the file does not name takes the median of the selected suites that it
  names. A split run splits by position when it has one of the two properties alone or no `--season-dir`. It also splits
  by position without the file, or with a file that names no selected suite. In the order of the lane, a runner then
  takes each suite whose position is its index modulo the count. Each case gives a note, and no case fails the run.
  Every runner computes the same split from the same selection and file, so the runners of one job run each selected
  suite once. A runner keeps the lane order of its suites. A note at the start of the run names the split, the share of
  the runner and the expected total of each runner.
  [@test] community/tools/vm/crates/avl-guest/src/lane/split/tests.rs (`a_season_file_keys_each_duration_by_the_simple_class_name_and_skips_a_malformed_row`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/split/tests.rs (`reading_a_season_names_the_file_and_a_missing_or_empty_file_is_a_note_and_no_durations`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/split/tests.rs (`the_greedy_split_gives_the_longest_suite_first_to_the_runner_with_the_least_total`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/split/tests.rs (`a_suite_without_a_duration_takes_the_median_and_equal_durations_go_by_class_name`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/split/tests.rs (`the_runners_of_a_duration_split_take_each_selected_suite_once_and_compute_the_same_split`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/split/tests.rs (`the_position_split_runs_without_durations_and_when_the_season_names_no_selected_suite`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`a_season_without_the_duration_flag_or_the_flag_without_a_season_splits_by_position_with_a_note`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_durations_of_the_season_come_from_the_season_directory_and_their_absence_is_a_note`)

### Requirement: The lane-daemon verb: A variant stays on one runner

A split MUST keep the suites of one variant on one runner.

#### Scenario: The lane has a variant
- **WHEN** the lane has a variant
- **THEN** both splits keep the suites of one variant of the lane on one runner. So only that runner switches to the IDE
  of the variant. The position split puts the suites of a variant at the position of the first of them. The duration
  split gives them the sum of their durations.
  [@test] community/tools/vm/crates/avl-guest/src/lane/split/tests.rs (`the_suites_of_one_variant_stay_on_one_runner_in_both_splits`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`the_runners_of_a_split_run_each_selected_suite_once_and_one_runner_runs_the_whole_lane`)
  [@test] community/tools/vm/crates/avl-guest/tests/cli.rs (`lane_run_plan_only_writes_the_plan_and_launches_no_ide`)

### Requirement: The lane-daemon verb: A host is proved first

`lane-run` MUST prove an unprepared Linux host before the IDE starts.

#### Scenario: The host lacks a display, a library or `git`
- **WHEN** the host lacks a display, a library or `git`
- **THEN** before the lane IDE starts, `lane-run` on a Linux host that no controller prepared proves the host. A
  TeamCity agent and a developer host are such hosts. `lane-run` skips the probe under `--plan-only` and on a worker,
  which names the run secrets directory. The probe refuses a host without `DISPLAY`. It runs the checks of
  `validate-guest`, and then the sweep of the shared objects of the distribution. A host without an answering display, a
  window manager or a library of the distribution is refused with the code of that check. The refusal names the host.
  The probe then refuses a host without `git` with `lane_host_git_missing`. A screen smaller than 1920x1080 and a
  distribution without a shared object are notes in the run stream, not refusals.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`only_a_linux_run_on_a_host_that_no_controller_prepared_probes_the_host`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`a_host_without_a_display_is_refused_by_name`)
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs (`a_host_that_has_what_the_lane_ide_needs_passes_the_probe_with_no_note`)
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs (`a_host_without_a_window_manager_or_a_library_is_refused_with_the_code_of_the_guest_check`)
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs (`a_host_without_git_is_refused_by_name`)
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs (`a_smaller_screen_is_a_note_and_not_a_refusal`)
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs (`a_distribution_without_a_shared_object_sweeps_nothing_and_the_probe_notes_it`)

### Requirement: The lane-daemon verb: A build has its own display

`lane-run` on a TeamCity Linux build MUST start an X display of its own.

#### Scenario: The host has Xvfb, or lacks it
- **WHEN** the host has Xvfb, or lacks it
- **THEN** on a TeamCity build on Linux that lets the recorder read the screen, `lane-run` starts an X display of its
  own before the probe. The display of the build is the desktop of the agent, and the recorder would show it around the
  IDE frame. Xvfb picks a free display at 1920x1080x24. `lane-run` sets `DISPLAY` to that display, so the probe, the
  lane IDE and the recorder use it. A note in the run stream names the display. Only a host without Xvfb keeps the
  display of the build. A warning in the run stream and a TeamCity message of the status `WARNING` then name Xvfb and
  IJAI-4779. An Xvfb that names no display is refused with `lane_run_display`. `lane-run` stops Xvfb at its end. On
  Linux Xvfb also ends with the process.
  [@test] community/tools/vm/crates/avl-guest/src/lane/own_display/tests.rs (`the_run_owns_its_display_only_with_xvfb`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/own_display/tests.rs (`the_displayfd_line_names_the_display`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/own_display/tests.rs (`the_display_starts_xvfb_on_a_free_display_and_its_drop_stops_it`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/own_display/tests.rs (`an_xvfb_that_names_no_display_is_refused`)

### Requirement: The lane-daemon verb: The display has a window manager

The display of `lane-run` MUST have the window manager `air-lane-wm`.

#### Scenario: The IDE maps, activates and closes windows
- **WHEN** the IDE maps, activates and closes windows
- **THEN** the display of `lane-run` has a window manager of `lane-run`, `air-lane-wm`, so the host needs no window
  manager program. It does what the probe and the driver need. It selects the substructure redirect of the root and
  paints the root `#2b2d30`. It maps each window that asks and applies each configure request, so `toFront()` raises a
  window. It gives the input focus to a window that it maps or that `_NET_ACTIVE_WINDOW` names, by `XSetInputFocus` and
  by `WM_TAKE_FOCUS`. A window whose hints refuse the input does not get it. A closed window gives the focus to the
  topmost window that takes it. The window manager sets `_NET_SUPPORTING_WM_CHECK` with its name, `_NET_SUPPORTED`,
  `_NET_ACTIVE_WINDOW`, `_NET_CLIENT_LIST`, and a zero `_NET_FRAME_EXTENTS`. It does not reparent and draws no
  decoration, so the lane IDE gets `_JAVA_AWT_WM_NONREPARENTING=1`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/window_manager/tests.rs (`a_map_request_maps_raises_and_focuses_a_window_that_takes_the_focus`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/window_manager/tests.rs (`an_active_window_message_raises_and_focuses_a_managed_window`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/window_manager/tests.rs (`a_gone_window_with_the_focus_gives_it_to_the_topmost_window_that_takes_it`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/window_manager/tests.rs (`a_raise_moves_the_window_to_the_top_of_the_stack`)
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/supervise/tests.rs (`the_context_environment_is_the_layout_and_the_allowlist`)

### Requirement: The lane-daemon verb: A variable asks for a remote project

`AIR_LANE_REMOTE_PROJECT=1` MUST start a remote container for the run.

#### Scenario: The variable is set, empty or wrong
- **WHEN** the variable is set, empty or wrong
- **THEN** with `AIR_LANE_REMOTE_PROJECT=1`, `lane-run` starts a remote container of its own after the probe. The
  container runs on the Docker engine of the host. A TeamCity build passes the variable with `--test_env`. A run without
  the variable, with an empty value or with `0` has no remote container. Another value is refused
  `lane_run_remote_project`. `lane-run` sends the access to the container in `remoteContainer` of its run request, as a
  controller does. Under `--plan-only` it starts no container.
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`only_the_value_1_of_the_variable_asks_for_the_remote_container`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`a_run_on_an_engine_with_the_image_starts_the_container_and_reads_its_access`)
  [@test] community/tools/vm/crates/avl-guest/tests/cli.rs (`lane_run_plan_only_writes_the_plan_and_launches_no_ide`)
  [@test] community/tools/vm/crates/avl-guest/tests/cli.rs (`lane_run_with_a_remote_project_is_refused_before_the_ide_on_a_host_without_an_engine`)

### Requirement: The lane-daemon verb: The image matches its tag

`lane-run` MUST take the image of the remote container with the tag of the controller.

#### Scenario: The image is on the engine, pulled or built
- **WHEN** the image is on the engine, pulled or built
- **THEN** `lane-run` takes the image of the remote container with the tag of the controller. An image on the engine is
  used. Else `lane-run` pulls the image from the default registry path by its tag. It builds the image when the pull
  fails, or when the pulled image does not say the digest of the tag. It removes such a pulled image from the engine. A
  build that fails is refused `lane_run_remote_project`. `lane-run` publishes no image.
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`an_image_that_the_engine_lacks_is_pulled_and_checked_against_its_tag`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`a_pulled_image_of_another_revision_is_removed_and_the_image_is_built`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`a_failed_pull_is_a_build_and_a_failed_build_is_the_refusal`)

### Requirement: The lane-daemon verb: The container ends with the run

`lane-run` MUST remove its remote container when it ends.

#### Scenario: The run ends, is killed, or the container does not start
- **WHEN** the run ends, is killed, or the container does not start
- **THEN** the name of the container is `air-lane-remote-` and eight hex digits of a digest of the path of the run
  directory. `lane-run` first removes a container of that name, which an earlier run of the directory left. It creates
  the container with the create arguments of the controller. A container that does not start, or that has no network
  address, is removed and refused `lane_run_remote_project`. So is a container that made no keys within 30 s. The log of
  the run then shows the last 50 lines of the log of that container.
- **AND** `lane-run` removes its remote container when it ends. A run that the hard stop of its budget ends leaves its
  container, and so does a run that the host kills. The next run of the run directory removes that container.
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`the_name_of_the_container_is_of_the_run_directory`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`a_container_that_an_earlier_run_left_is_removed_before_the_new_one`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`the_run_waits_for_the_keys_and_refuses_a_container_that_makes_none`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`a_container_that_does_not_start_or_has_no_address_is_removed_and_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`the_end_of_the_run_removes_the_container`)

### Requirement: The lane-daemon verb: An engine command has a timeout

Each engine command of `lane-run` MUST have a timeout.

#### Scenario: The engine does not answer, or a command is slow
- **WHEN** the engine does not answer, or a command is slow
- **THEN** each engine command of `lane-run` has a timeout. The pull has 10 minutes, the build has 20 minutes, and every
  other command has at most 2 minutes. A command that runs longer is killed, and the run is refused
  `lane_run_remote_project`. The first command asks the engine for its version, so a host without a running engine is
  refused before the image.
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`an_engine_that_does_not_answer_is_refused_before_the_image`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`a_run_on_an_engine_with_the_image_starts_the_container_and_reads_its_access`)
  [@test] community/tools/vm/crates/avl-guest/src/step.rs (`a_step_with_a_timeout_answers_in_time_and_a_slow_command_is_killed`)

### Requirement: The lane-daemon verb: A remote container needs a Linux host

Only `lane-run` on a Linux host MUST start a remote container.

#### Scenario: The host is a Mac, or has no Docker CLI
- **WHEN** the host is a Mac, or has no Docker CLI
- **THEN** only `lane-run` on a Linux host starts a remote container, because only that host routes to the network of
  the engine. Another host is refused `lane_run_remote_project`, and the refusal names `run --remote-project`. A host
  without the Docker CLI is refused too. `lane-run` looks for it on the `PATH`, then in `/usr/bin` and `/usr/local/bin`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`a_host_that_is_not_linux_or_has_no_docker_is_refused`)

### Requirement: The lane-daemon verb: A run has a budget

The budget of `lane-run` MUST be the smaller of its flag and the Bazel timeout, less a reserve.

#### Scenario: The run has a flag, a timeout, both or none
- **WHEN** the run has a flag, a timeout, both or none
- **THEN** the budget of a `lane-run` is the smaller of `--run-budget-sec` and `$TEST_TIMEOUT` of a Bazel test, less a
  teardown reserve of 180 s. A run that names neither has no budget. A `$TEST_TIMEOUT` that is no whole number is
  refused with `lane_run_budget`, and so is a budget that the reserve leaves nothing of. The rule `air_lane_test` passes
  a budget of 2700 s, because a lane job of TeamCity ends at 60 minutes. The lanes ui-perf, ui-live and ui-real pass
  none, because their parts run longer. Their budget is the timeout of the Bazel test.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_run_budget_is_the_smaller_of_the_flag_and_test_timeout_less_the_reserve`)

### Requirement: The lane-daemon verb: The budget caps every deadline

The budget of the run MUST cap every deadline of the watchdog.

#### Scenario: The budget ends during a scenario or a reset
- **WHEN** the budget ends during a scenario or a reset
- **THEN** the budget of the run caps every deadline of the watchdog. At its end the watchdog ends the run as
  `run_budget_timeout`. No instruction waits past it: the deadline of a part is cut to the budget left, and the IDE gets
  the cut deadline as `timeoutMs`. A reset that fails gets no recycle that cannot end inside the budget left, and each
  scenario left is skipped with the reason.
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`the_run_budget_caps_every_deadline_and_ends_the_run_as_run_budget_timeout`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`a_part_deadline_is_cut_to_the_budget_left`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/recycle/tests.rs (`a_recycle_that_cannot_fit_the_budget_skips_the_scenarios_left`)

### Requirement: The lane-daemon verb: A monitor reports a hang

A monitor of `lane-run` MUST write a hang report every 3 minutes.

#### Scenario: The run goes on for more than 3 minutes
- **WHEN** the run goes on for more than 3 minutes
- **THEN** a monitor thread of `lane-run` writes a hang report on the standard error every 3 minutes. The report names
  the scenario that runs, the open steps of the run thread and the budget left. It also names each thread of the process
  with its state, its wait channel and its system call. A call on a file descriptor names the target of the descriptor.
  The thread that writes the report is named as the monitor, because its own system call is the read of its own
  `syscall` file. The monitor thread and the watchdog thread have names of their own.
  [@test] community/tools/vm/crates/avl-guest/src/lane/monitor/tests.rs (`each_thread_is_named_with_its_state_its_wait_and_the_target_of_its_descriptor`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`a_snapshot_names_the_scenario_the_open_steps_and_the_budget_left`)

### Requirement: The lane-daemon verb: A hard stop ends the process

The monitor MUST end a run thread that does not return after the budget.

#### Scenario: The run thread hangs
- **WHEN** the run thread hangs
- **THEN** one minute after the end of the budget, a run thread that did not return gets the hard stop of the monitor.
  The monitor writes the JUnit XML of the records so far. The open scenario is unfinished there, and each planned
  scenario that never ran is skipped with the reason. The monitor then cancels each IDE run that the stream launched and
  did not end, and it kills each recorder. It writes the hang report and one line, and the process exits 1.
  `planStarted` names each planned scenario for it.
  [@test] community/tools/vm/crates/avl-guest/src/lane/monitor/tests.rs (`the_hard_stop_writes_the_partial_xml_cancels_the_live_ide_run_and_kills_the_recorder`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/monitor/tests.rs (`a_cut_off_run_gets_its_open_case_unfinished_and_its_planned_cases_skipped`)

### Requirement: The lane-daemon verb: A red run keeps its evidence

`lane-run` MUST keep the evidence of a run that is not green under a Bazel test.

#### Scenario: The run is red, green, or green after a rerun
- **WHEN** the run is red, green, or green after a rerun
- **THEN** under a Bazel test, `lane-run` keeps the evidence of a run that is not green in
  `$TEST_UNDECLARED_OUTPUTS_DIR/lane`, because Bazel deletes `$TEST_TMPDIR`. The run end does it, and the hard stop does
  it after its cancels. A green run that failed an attempt keeps its evidence too, because the rerun passed the
  scenario. Another green run keeps nothing, and the lane daemon of a worker keeps nothing, because the controller pulls
  its iterations. The copy holds `ide/<launchKey>/<launchName>/`, the log directory of each affected IDE launch. That
  directory holds each `idea.log`, the thread dump of a kill, the other IDE logs and the heartbeat screenshots. Its
  `run/` holds `run.log` and `supervisor.log` of the IDE process, also when the log directory is gone. The copy also
  holds `iterations/<iterationId>/slow-steps/` and `iterations/<iterationId>/authored-artifacts/`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/evidence/tests.rs (`the_copy_keeps_the_logs_of_the_affected_launches_and_the_files_of_the_iterations`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/evidence/tests.rs (`the_process_output_is_kept_when_the_log_directory_is_gone`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/monitor/tests.rs (`the_hard_stop_keeps_the_evidence_of_the_ide_run_that_it_canceled`)

### Requirement: The lane-daemon verb: A case has its performance files

`lane-run` MUST write the IJ Perf file of each case with a metric and a series.

#### Scenario: A case passes or fails, and its parts wrote files
- **WHEN** a case passes or fails, and its parts wrote files
- **THEN** after each run, green or not, `lane-run` writes the IJ Perf file of each case that reported a metric and has
  a series. The file goes to `$TEST_UNDECLARED_OUTPUTS_DIR/performance/<artifactPath>`, or to
  `<runDirectory>/performance/<artifactPath>` outside a Bazel test. A failed case keeps its metrics in the file.
- **AND** Beside the IJ Perf file, `lane-run` copies the result files of the authored parts of the case. These are
  `summary.txt`, `air-performance.json`, `watchdog.ndjson`, `trace.ndjson` and `report.json`, each when a part wrote it.
  The parts are copied in the order of the program. When two parts wrote the same file, the later part wins, and a log
  line names the file.
  [@test] community/tools/vm/crates/avl-guest/src/lane/performance/tests.rs (`off_teamcity_the_files_are_written_and_not_published`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/performance/tests.rs (`without_bazel_outputs_the_files_go_to_the_run_directory`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/performance/tests.rs (`a_failed_part_keeps_its_metrics_in_the_file`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/performance/tests.rs (`the_part_files_are_copied_beside_the_file_and_the_later_part_wins`)

### Requirement: The lane-daemon verb: An agent publishes the files

`lane-run` on a TeamCity agent MUST publish each file that it wrote.

#### Scenario: The run is on TeamCity, or elsewhere
- **WHEN** the run is on TeamCity, or elsewhere
- **THEN** on a TeamCity agent, `lane-run` writes one `publishArtifacts` line on standard output for each file that it
  wrote. The line publishes the file into the artifact path of its series. Off TeamCity, it writes one log line with the
  directory. A file that cannot be written is a log line, and it never changes the verdict.
  [@test] community/tools/vm/crates/avl-guest/src/lane/performance/tests.rs (`the_files_are_written_and_published_on_teamcity`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/performance/tests.rs (`off_teamcity_the_files_are_written_and_not_published`)

### Requirement: The lane-daemon verb: A run writes its result

`lane-run` MUST write the result of the run after each run.

#### Scenario: The run is green or red
- **WHEN** the run is green or red
- **THEN** after each run that is not `--plan-only`, green or not, `lane-run` writes the result of the run. The file is
  `$TEST_UNDECLARED_OUTPUTS_DIR/lane/run-result.json`, or `<runDirectory>/run-result.json` outside a Bazel test. A
  TeamCity step reads it and posts it as the failure event of the build, so its field names are a contract. The result
  holds `lane`, `green`, `failedTests`, `summaries` and `performance`. Each failed test is `test`, the class and the
  case name, and `failure`, the text of the failure in the JUnit XML. A summary is the `summary.txt` of a part, by
  `<scenario>/<part>`. A failure and a summary keep at most 4000 bytes, cut at a character boundary. `performance` names
  each file of the IJ Perf bullets above with its artifact path.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run_result/tests.rs (`the_run_result_names_the_failed_tests_and_the_summaries`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run_result/tests.rs (`a_green_run_has_no_failed_test`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run_result/tests.rs (`the_run_result_goes_to_the_lane_outputs_or_to_the_run_directory`)
  [@test] community/tools/vm/crates/avl-junit/src/tests.rs (`the_failed_cases_are_those_that_fail_the_xml_with_its_failure`)

### Requirement: The lane-daemon verb: A refused run has a result

A run that `lane-run` refuses under a Bazel test MUST write a result with its refusal.

#### Scenario: The host probe refuses the run
- **WHEN** the host probe refuses the run
- **THEN** under a Bazel test, a run that `lane-run` refuses before its end writes a result also. A host probe that
  finds no window manager is such a refusal. Then `green` is false, no test fails, and `refusal` holds the `code` and
  the `message` of the refusal, capped as a failure is. The result that the end of a run writes has no `refusal`, and it
  stays when a later step refuses. A `--plan-only` run writes no result.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run_result/tests.rs (`a_refused_run_names_its_refusal`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`a_refused_run_under_a_bazel_test_writes_its_refusal_as_the_run_result`)

### Requirement: The lane-daemon verb: A hard stop writes the result

The hard stop MUST write the performance files and the result.

#### Scenario: The hard stop ends the run
- **WHEN** the hard stop ends the run
- **THEN** the hard stop of the monitor writes the IJ Perf files and the result of the run too, from the records so far.
  Then `green` is false, and the open scenario is a failed test. A metric of a scenario that ended before the hard stop
  keeps its IJ Perf file.
  [@test] community/tools/vm/crates/avl-guest/src/lane/monitor/tests.rs (`the_hard_stop_writes_the_ij_perf_files_and_the_result_of_the_run`)

### Requirement: The lane-daemon verb: A launch near a failure is affected

A launch MUST be affected when it ran during a scenario that did not pass.

#### Scenario: A scenario fails, or the watchdog expires
- **WHEN** a scenario fails, or the watchdog expires
- **THEN** a launch is affected when it ran during a scenario that did not pass. A launch that runs at a watchdog
  expiry, a failed class, a failed run or the hard stop is affected too. A failure when no launch runs affects the
  newest launch. A run that is not green and has no affected launch keeps every launch.
  [@test] community/tools/vm/crates/avl-guest/src/lane/evidence/tests.rs (`a_failed_scenario_affects_each_launch_that_ran_during_it`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/evidence/tests.rs (`an_expiry_a_failed_class_and_the_hard_stop_affect_the_running_launch_or_else_the_newest`)

### Requirement: The lane-daemon verb: The evidence has a cap

The copy of the evidence MUST take at most 32 MiB of a file and 256 MiB in all.

#### Scenario: A log is large, or the total is full
- **WHEN** a log is large, or the total is full
- **THEN** the copy takes at most 32 MiB of a file and 256 MiB in all. A log or a text above the cap per file keeps its
  tail, and any other file above it is left out. The kill dumps go first, then each `idea.log` and the output of each
  IDE process. The rotated `idea.<n>.log` files follow, the newest first. The slow steps come next, then the other IDE
  logs, the screenshots newest first, and the authored artifacts last. In each kind, the newest launch comes first. A
  file that does not fit in what is left of the total is left out. `evidence.txt` names each file that was cut or left
  out.
  [@test] community/tools/vm/crates/avl-guest/src/lane/evidence/tests.rs (`the_caps_keep_the_tail_of_a_large_log_and_leave_out_the_files_of_least_worth`)

### Requirement: The lane-daemon verb: A lost list of cuts is told

The line of the copy MUST name the reason of a missing `evidence.txt`.

#### Scenario: The file cannot be written
- **WHEN** the file cannot be written
- **THEN** when `evidence.txt` cannot be written, the line of the copy names the reason instead of the file
  [@test] community/tools/vm/crates/avl-guest/src/lane/evidence/tests.rs (`a_manifest_that_cannot_be_written_is_named_in_the_line`)

### Requirement: The lane-daemon verb: A cut-off run is a build problem

A run that its budget ended MUST be a TeamCity build problem.

#### Scenario: The budget or the hard stop ends the run
- **WHEN** the budget or the hard stop ends the run
- **THEN** on a TeamCity agent, `lane-run` also writes a `buildProblem` with the identity `lane-run-budget` on standard
  output. It does so when the budget ends the run, naming the case and the budget, and at the hard stop, naming its
  line. TeamCity mutes a failed case but not a build problem, so a cut-off run cannot leave the build green.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`a_run_that_its_budget_ended_is_a_teamcity_build_problem_with_the_case_and_the_budget`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/monitor/tests.rs (`the_hard_stop_writes_the_partial_xml_cancels_the_live_ide_run_and_kills_the_recorder`)
  [@test] community/tools/vm/crates/avl-junit/src/teamcity/tests.rs (`a_build_problem_names_its_escaped_description_and_its_identity`)

### Requirement: The lane-daemon verb: No thread waits for the output

No thread of the run MUST wait for a lock of the main thread.

#### Scenario: The watchdog writes a record
- **WHEN** the watchdog writes a record
- **THEN** `lane-run` writes the run stream on standard output from the run thread and from the watchdog thread. The
  agent locks standard output for each write, not for the whole run. So no thread of the run waits for a lock of the
  main thread.
  [@test] community/tools/vm/crates/avl-guest/tests/cli.rs (`lane_run_writes_the_record_of_its_watchdog_thread_on_standard_output`)

### Requirement: The lane-daemon verb: The build log shows the progress

`lane-run` MUST append the progress of each scenario to the live log file.

#### Scenario: A scenario starts, ends, or runs again
- **WHEN** a scenario starts, ends, or runs again
- **THEN** on a TeamCity build, `lane-run` appends service messages to the file that `AIR_LANE_LIVE_LOG` names. The
  build streams that file into its build log, so the messages show while the test runs. At the start of each scenario
  `lane-run` writes `progressMessage '<lane> <n>/<total>: <scenario>'`. At its end the message also names the status and
  the duration. A rerun is `<lane> rerun: <scenario>`. Each message is one line in one write, and its values are escaped
  as TeamCity reads them. The file carries no test event, because the results come from the JUnit XML.
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`a_run_with_a_passed_and_a_failed_scenario_writes_the_golden_lines`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`a_rerun_names_itself_in_the_progress_messages`)

### Requirement: The lane-daemon verb: A failure is published early

`lane-run` MUST publish the video and the last picture of a failed scenario.

#### Scenario: A scenario fails once, or twice
- **WHEN** a scenario fails once, or twice
- **THEN** for a failed or aborted scenario, `lane-run` publishes the video and the last picture of the bundle with
  `publishArtifacts`. A scan of the trace root after each scenario and at the summary of the run finds the bundle. The
  paths are the ones of `air-trace teamcity-publish`: `video.mp4` and `failure.<ext>` in
  `air-traces-failed/<lane>/<runId>/<TestClass>/<stem>/`. The lane is the directory of the `test.xml`. A later bundle of
  the same path takes the stem `<scenario>.<n>`. So the publish after the test replaces the same files. Both files are
  staged under their artifact names beside the file of the variable, because Bazel can remove `test.outputs` after the
  test.
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`a_run_with_a_passed_and_a_failed_scenario_writes_the_golden_lines`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`a_second_failed_attempt_publishes_under_the_next_stem`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`the_summary_publishes_a_bundle_that_the_recorder_finished_late`)
  [@test] community/tools/vm/crates/avl-trace-tools/src/artifacts/tests.rs

### Requirement: The lane-daemon verb: A failed write closes the channel

A failed write of the live log MUST NOT change the verdict.

#### Scenario: The variable is missing, or the write fails
- **WHEN** the variable is missing, or the write fails
- **THEN** the channel is off without `TEAMCITY_VERSION`, without the variable, and when the file does not open. Inside
  a Bazel test the channel is on, although Bazel sets `XML_OUTPUT_FILE` there. A failed write is one line of the log,
  and the channel stays off for the rest of the run. A write that takes a part of a line ends that line first. The run
  keeps its verdict and its run file. The lane daemon of a worker opens no channel.
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`the_channel_is_on_only_on_teamcity_with_the_variable`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`the_channel_is_on_in_a_bazel_test_of_a_teamcity_build`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`a_failed_write_to_the_build_log_keeps_the_run_file_whole_and_green`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/build_log/tests.rs (`a_short_write_ends_its_line_and_turns_the_channel_off`)

### Requirement: The lane-daemon verb: A variable chooses the videos

`lane-run` MUST take the kept videos from `AIR_LANE_VIDEO`.

#### Scenario: The value is `failed`, empty or wrong
- **WHEN** the value is `failed`, empty or wrong
- **THEN** `lane-run` takes which scenarios keep their video from `AIR_LANE_VIDEO`. The value `failed` keeps the video
  of a scenario that did not pass only, and the hello says `keepVideo` `failed`. Unset, empty or `always`, every
  scenario keeps its video. Another value is refused with `lane_run_video`, and the refusal names the value. A TeamCity
  build passes the variable with `--test_env`. It sets `failed` on a branch other than `master` and in a personal build.
  So a passed scenario keeps its video only in a build of `master`. The lane daemon of a worker keeps every video.
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`air_lane_video_keeps_every_video_unless_it_says_failed`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/trace/tests.rs (`the_hello_keeps_the_videos_that_the_inputs_keep`)

### Requirement: The lane-daemon verb: A plan launches no IDE

`lane-run --plan-only` MUST write the plan and launch no IDE.

#### Scenario: A runner of a job asks for its plan
- **WHEN** a runner of a job asks for its plan
- **THEN** `lane-run --plan-only` stages the inputs and selects the documents as a run does. It then writes the plan on
  standard output: the key of the lane IDE, the digests of the inputs, and the suites in run order. The plan also holds
  the notes that the run stream gives before the first suite. The last note of a plan of a runner of a TeamCity job
  names the split and the expected total of each runner. Each suite of a variant names its variant. It launches no IDE,
  and a plan of suites of a bare IDE alone names no lane key.
  [@test] community/tools/vm/crates/avl-guest/tests/cli.rs (`lane_run_plan_only_writes_the_plan_and_launches_no_ide`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/run/tests.rs (`the_selectors_and_the_filters_come_from_the_flags_and_the_environment`)
