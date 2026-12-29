---
name: vm-lane-programs
description: Requirements for the scenario programs that a lane iteration runs — the selection of the documents, the prologue, the resets, the values and the parts, the restarts and the reloads, and the bare and the variant IDEs.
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
  - community/tools/vm/crates/avl-bridge/src/lifecycle.rs
  - community/tools/vm/crates/avl-wire/src/ide.rs
  - community/tools/vm/crates/avl-wire/src/supervisor.rs
  - community/tools/vm/crates/avl-wire/src/verb.rs
  - community/tools/vm/crates/avl-wire/src/pull.rs
  - community/tools/vm/crates/avl-wire/src/digest.rs
  - community/tools/vm/crates/avl-wire/src/daemon.rs
  - community/tools/vm/crates/avl-wire/src/remote_container.rs
  - community/tools/vm/crates/avl-wire/src/remote_container/docker.rs
  - community/tools/vm/crates/avl-wire/src/image.rs
  - community/tools/vm/crates/avl-wire/src/pins.rs
  - community/tools/vm/crates/avl-wire/src/runtime.rs
  - community/tools/vm/crates/avl-wire/src/report.rs
  - community/tools/vm/crates/avl-wire/src/report/aggregate.rs
  - community/tools/vm/crates/avl-wire/src/progress.rs
  - community/tools/vm/crates/avl-guest/src/lane/performance.rs
  - community/tools/vm/crates/avl-guest/src/lane/run_result.rs
  - community/tools/vm/crates/avl-vm/src/daemon/performance.rs
  - community/tools/vm/crates/avl-vm/src/daemon/results.rs
  - community/tools/vm/crates/avl-wire/src/runfiles.rs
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
  - community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs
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
---

# vm-lane-programs

Status: Accepted
Date: 2026-12-29

## Purpose

An iteration of a lane runs suite documents. Each document holds the prologue, the scenarios and the bridge requests of
a suite. The runner resets the IDE before and after each scenario, and it recycles an IDE whose reset does not hold.
[Lane runner](../vm-lane-runner/spec.md#the-lane-daemon-verb) states how an iteration starts.

## Requirements

### Requirement: The lane-daemon verb: A run selects its documents

An iteration MUST run the suite documents of its lane.

#### Scenario: A selector, a filter or a whole lane is named
- **WHEN** a selector, a filter or a whole lane is named
- **THEN** an iteration runs the suite documents of its lane. A selector narrows them by the test class, with or without
  a package. A `#<scenario>` part keeps that scenario only.
- **AND** the JUnit5 filters of the run request narrow the documents by the `testClass` label of each one. A class
  pattern must match the whole class name. A filter that keeps no document is a refusal.
- **AND** the `lane` field selects the documents of the lane, and the documents carry no JUnit tag. So `--filter` of the
  controller takes no tag kind, and the verb refuses a tag filter.
- **AND** the controller sends the lane daemon every suite of the lane that the catalog names: each suite document, by
  test class
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`a_selection_is_the_documents_of_the_lane_narrowed_by_the_selectors`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`the_junit5_filters_narrow_the_documents_by_their_class`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/execution.rs (`the_lane_daemon_gets_the_class_filters_of_a_suite`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/parse.rs (`a_filter_is_typed_and_spelled_back_as_written`)
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs (`the_lane_classes_are_the_suite_documents_of_the_lane`)

### Requirement: The lane-daemon verb: A suite without a document fails

A suite without a suite document MUST end as a failed container.

#### Scenario: The catalog names a suite with no document
- **WHEN** the catalog names a suite with no document
- **THEN** the plan names each of these suites, also a suite with no suite document. The selectors and the class filters
  narrow such a suite by its test class, and a package filter drops it. `planStarted` names every planned class, and
  each suite with no document ends as a failed container `lane_unsupported` that names the reason. A class that no data
  file lists is outside the plan.
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`a_lane_class_without_a_suite_document_is_planned_and_narrowed_like_a_document`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`an_undocumented_suite_fails_as_unsupported_with_its_reason`)

### Requirement: The lane-daemon verb: A suite gets its Cloud agent

The prologue MUST attach the Agent Spawner to the Cloud agent of the suite.

#### Scenario: The suite has a Cloud agent, or none
- **WHEN** the suite has a Cloud agent, or none
- **THEN** the prologue of a suite attaches the Agent Spawner to the Cloud agent of its fixtures. A suite without one
  detaches it.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/agents.rs (`a_suite_with_a_cloud_agent_attaches_the_spawner_to_its_key_and_runs`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/agents.rs (`a_suite_with_a_local_agent_detaches_the_spawner_and_runs`)

### Requirement: The lane-daemon verb: A wrong suite sends no request

A suite with a wrong document MUST fail before its first request.

#### Scenario: The suite has two Cloud agents, or a live word outside the live lane
- **WHEN** the suite has two Cloud agents, or a live word outside the live lane
- **THEN** a suite with two Cloud agents, or with one that is not controlled, fails as one container `lane_document`
- **AND** the host ids `refresh-live-wiring` and `adopt-leftover-junie-sessions` run in a live lane only. A suite of
  another lane that runs one in its program or its prologue fails as one container `lane_document`. It fails before its
  first request, and the refusal names the word.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/agents.rs (`a_suite_with_two_cloud_agents_or_an_uncontrolled_one_is_refused_before_any_request`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/agents.rs (`a_suite_that_runs_a_live_host_id_outside_the_live_lane_is_refused_before_any_request`)

### Requirement: The lane-daemon verb: A reset is on both sides

A reset MUST run before each scenario and after it.

#### Scenario: A scenario runs
- **WHEN** a scenario runs
- **THEN** the program runner runs each scenario of each selected document. A reset runs before the scenario and after
  it.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_green_scenario_runs_between_two_resets_and_writes_the_golden_transcript`)

### Requirement: The lane-daemon verb: A document fits its vocabulary

A suite whose document does not fit its vocabulary MUST fail its prologue.

#### Scenario: The document lacks a request, or a selector removed a scenario
- **WHEN** the document lacks a request, or a selector removed a scenario
- **THEN** a suite whose document does not fit its vocabulary fails its prologue as one container failure. A document
  without its reset, or without the bridge requests of a story fixture, fails it too.
- **AND** the vocabulary check reads the whole document of a suite. A selection can remove scenarios from a selected
  suite, as a selector of one scenario does. Such a suite runs its other scenarios, although its vocabulary states the
  ids of the removed ones.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`a_suite_without_its_bridge_requests_fails_its_prologue`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_suite_that_lost_a_scenario_keeps_the_check_of_its_whole_document`)

### Requirement: The lane-daemon verb: The prologue resets the agents

The prologue MUST reset the managed agents of the lane in sorted order.

#### Scenario: A suite starts
- **WHEN** a suite starts
- **THEN** the prologue of a suite clears the registry fault and resets the managed agents of the lane, in sorted order
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_green_scenario_runs_between_two_resets_and_writes_the_golden_transcript`)

### Requirement: The lane-daemon verb: A suite installs its agents once

The prologue MUST send the managed agent install of the suite once.

#### Scenario: The install works, fails, or is missing
- **WHEN** the install works, fails, or is missing
- **THEN** a suite whose fixtures start with installed managed agents states `managedAgentInstall`, one bridge request.
  The prologue sends it once, after the managed-agent baseline. An answer other than null fails the suite as
  `lane_reset`. A suite with such a fixture and no request fails as `lane_document`, and a bare suite states none.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/install.rs (`a_suite_installs_its_managed_agents_once_after_the_baseline`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/install.rs (`a_failed_install_and_a_missing_install_request_fail_the_suite`)
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`the_managed_agent_install_is_read_verbatim_and_a_bare_suite_states_none`)

### Requirement: The lane-daemon verb: A failure restores the baseline

The reset after a failed scenario MUST send the managed agent baseline again.

#### Scenario: A scenario of such a suite fails or passes
- **WHEN** a scenario of such a suite fails or passes
- **THEN** the reset after a failed scenario of a suite with `managedAgentInstall` sends the managed-agent baseline
  again. It sends `ResetManagedAgents`, then the install, after the reset in the IDE. A green scenario sends neither. A
  baseline that does not hold is a reset that does not hold. So the IDE is recycled, and the reset and the baseline run
  again. The runner does not verify the installed state, because no lifecycle request asks the IDE for it.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/install.rs (`a_suite_installs_its_managed_agents_once_after_the_baseline`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/install.rs (`a_failed_scenario_restores_the_managed_agent_baseline_in_its_reset_after`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/install.rs (`a_failed_baseline_after_a_failed_scenario_recycles_the_ide_through_the_isolation`)

### Requirement: The lane-daemon verb: One chain prepares the IDE

A story scenario MUST prepare the IDE in one chain of bridge requests.

#### Scenario: A story scenario starts
- **WHEN** a story scenario starts
- **THEN** a story scenario prepares the IDE in one chain of the bridge requests of its document. The terminal tabs
  after the chain are the value `terminalBaseline`.
- **AND** an IDE id is one bridge request `<kind>/<id>`. It holds the arguments in camel case, the values it takes, and
  `timeoutMs`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_green_scenario_runs_between_two_resets_and_writes_the_golden_transcript`)

### Requirement: The lane-daemon verb: A late instruction is named

An instruction past its deadline MUST fail its scenario and be named.

#### Scenario: The IDE does not answer
- **WHEN** the IDE does not answer
- **THEN** the transport of an IDE id waits its deadline, 10 s and the grace of the bridge. A request without an answer
  then fails its scenario, and the failure names the instruction.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`an_instruction_past_its_deadline_fails_and_is_named`)

### Requirement: The lane-daemon verb: A missing value is named

An id that takes a missing value MUST fail its scenario with the name of the value.

#### Scenario: No earlier instruction answered the value
- **WHEN** no earlier instruction answered the value
- **THEN** an id that takes a value that no earlier instruction answered fails its scenario. The failure names the value
  and the instruction.
  [@test] community/tools/vm/crates/avl-guest/src/lane/values/tests.rs (`a_request_gets_the_values_it_takes_and_a_missing_one_is_named`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`a_missing_take_fails_the_scenario_with_the_sentence_of_the_host`)

### Requirement: The lane-daemon verb: A part has declared values

An authored part MUST answer exactly the values that it declares.

#### Scenario: The part ends with notes and metrics
- **WHEN** the part ends with notes and metrics
- **THEN** an authored part gets the values it takes in one `values` object, and it answers exactly the values it
  declares. Its notes and its metrics go into the `report` of the `testFinished` of its scenario.
  [@test] community/tools/vm/crates/avl-guest/src/lane/values/tests.rs (`a_part_takes_and_answers_exactly_its_declared_values`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`an_authored_part_passes_its_values_and_reports_its_notes`)

### Requirement: The lane-daemon verb: A failed part keeps its metrics

The runner MUST report the metrics that a failed part wrote.

#### Scenario: A performance body fails, or answers
- **WHEN** a performance body fails, or answers
- **THEN** a failed part answers no report. A performance body rewrites `air-performance.json` in the artifacts of its
  part after each metric. So the verb reads that file after a failed part, and its numbers go into the same `report`.
  The IJ Perf file of the series then holds them too.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`a_failed_part_reports_the_metrics_of_its_performance_file`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`a_part_that_answered_reports_no_metric_of_its_performance_file`)

### Requirement: The lane-daemon verb: A body can abort

A failure with the mark `aborted` MUST end its scenario as `ABORTED`.

#### Scenario: The lane cannot give a precondition
- **WHEN** the lane cannot give a precondition
- **THEN** a body aborts its scenario when the lane cannot give a precondition. The bridge marks that failure `aborted`.
  The scenario then ends as `ABORTED`, and the run counts it as skipped. The after reset still runs. A failure without
  the mark ends as `FAILED`.
  [@test] community/tools/vm/crates/avl-bridge/src/failure/tests.rs (`a_failure_marked_aborted_decodes_as_an_abort_and_an_unmarked_one_does_not`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`an_authored_part_that_aborts_its_scenario_finishes_as_aborted_and_counts_as_skipped`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`a_failed_part_reports_the_metrics_of_its_performance_file`)

### Requirement: The lane-daemon verb: A variable names recorded sessions

A run MUST take the recorded sessions that `AIR_UI_REAL_SESSION_LOGS` names.

#### Scenario: The variable names files, directories, or a wrong entry
- **WHEN** the variable names files, directories, or a wrong entry
- **THEN** a run of the lane daemon takes the recorded sessions that `AIR_UI_REAL_SESSION_LOGS` names on the host. Each
  entry is an `events.jsonl` or a thread directory that holds one, and the path separator divides the entries. The label
  of a log is the name of its thread directory, or its file name without the extension. A label keeps the ASCII letters,
  the digits, `.`, `_` and `-` of the URL-decoded name, and every other character becomes `_`. A variable that names no
  events file, or two logs of one label, is refused.
  [@test] community/tools/vm/crates/avl-wire/src/session_log/tests.rs (`the_variable_names_files_and_thread_directories`)
  [@test] community/tools/vm/crates/avl-wire/src/session_log/tests.rs (`a_label_is_the_thread_directory_or_the_file_name_url_decoded_and_safe`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/session_logs/tests.rs (`no_variable_packs_nothing_and_a_wrong_entry_is_refused`)

### Requirement: The lane-daemon verb: A session goes as a zip

The controller MUST push each recorded session as one zip by its digest.

#### Scenario: The run has recorded sessions
- **WHEN** the run has recorded sessions
- **THEN** the controller packs each log as one zip of stored entries, with its `attachments` and `outputs` directories.
  It pushes the zips by digest, and the run request names them in `sessionLogs`. The zips then leave the host.
  [@test] community/tools/vm/crates/avl-wire/src/session_log/tests.rs (`a_log_packs_its_events_and_siblings_and_unpacks_to_the_same_tree`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/session_logs/tests.rs (`each_named_log_is_one_zip_of_the_push_and_leaves_the_host_after_it`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/execution.rs (`the_lane_daemon_gets_the_recorded_sessions`)

### Requirement: The lane-daemon verb: A session leaves with the run

The copies of the sessions MUST leave the context at the end of the run.

#### Scenario: The run starts and ends
- **WHEN** the run starts and ends
- **THEN** the lane daemon unpacks each log into `<context>/air-real-session-logs/<label>/` before the first suite. The
  zip then leaves the jar store, and the copies leave the context at the end of the run. `lane-run` reads the variable
  on its own host and stages the logs the same way.
  [@test] community/tools/vm/crates/avl-guest/src/lane/session_logs/tests.rs (`the_logs_go_into_the_context_and_leave_it_when_the_run_ends`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/session_logs/tests.rs (`no_log_no_context_or_a_bad_label_stages_nothing`)
  [@test] community/tools/vm/crates/avl-wire/src/session_log/tests.rs (`an_unpack_refuses_an_entry_outside_and_a_zip_without_events`)

### Requirement: The lane-daemon verb: A missing value skips a scenario

A scenario that needs a missing runner value MUST be skipped before its reset.

#### Scenario: The runner has the value, or lacks it
- **WHEN** the runner has the value, or lacks it
- **THEN** the runner answers `realSessionLogs` as a list of `{label, eventsPath}` when it has a log, and no value when
  it has none. A scenario names the runner values that it needs in `requiresRunnerValues`. When the runner does not have
  one of them, the scenario is `testSkipped` before its reset. The reason is
  `scenario '<name>' never ran: the runner has no value '<value>'`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`the_recorded_sessions_are_the_runner_value_of_a_part_that_takes_them`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`a_scenario_that_requires_an_absent_runner_value_is_skipped_before_its_reset`)
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`a_required_runner_value_is_one_of_the_runner_answers`)

### Requirement: The lane-daemon verb: The queued files join the trace

The runner MUST attach the files that the IDE queued to the trace.

#### Scenario: A part ends, or the IDE restarts
- **WHEN** a part ends, or the IDE restarts
- **THEN** after each part of an authored program, and before its `restart-ide` or `reload-air`, the verb lists the
  trace attachments that the IDE queued. It fetches each listed id at once. Each still, capture or file goes to the span
  of the instruction as a named attachment. The run log notes a count of dropped stills and each fetch that fails, and
  neither fails the part.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`an_authored_part_files_the_stills_and_the_captures_that_the_ide_queued`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`the_recycle_proof_recycles_once_and_resets_the_replacement_on_a_new_pid`)

### Requirement: The lane-daemon verb: A wrong list is refused

The runner MUST refuse an attachment list with an unknown field or a wrong id.

#### Scenario: The IDE answers a wrong list
- **WHEN** the IDE answers a wrong list
- **THEN** the verb reads the list in the shape of the IDE side. It refuses an unknown field, and an id that is no path
  segment.
  [@test] community/tools/vm/crates/avl-trace/src/bridge/tests.rs (`the_attachment_list_reads_and_writes_the_document_of_the_kotlin_side`)
  [@test] community/tools/vm/crates/avl-trace/src/bridge/tests.rs (`an_attachment_id_that_is_no_path_segment_and_an_unknown_field_are_refused`)

### Requirement: The lane-daemon verb: A failure has a type

A failed scenario MUST have a typed failure with its stack and its causes.

#### Scenario: An instruction fails
- **WHEN** an instruction fails
- **THEN** a failed scenario has a typed failure. The type is the class of the failure in the IDE, and the detail is its
  stack and its causes.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/scenarios.rs (`a_failed_slow_instruction_is_typed_photographed_and_dumped`)

### Requirement: The lane-daemon verb: A dirty reset recycles the IDE

A reset that does not hold MUST recycle the IDE and run again.

#### Scenario: The reset leaves state behind
- **WHEN** the reset leaves state behind
- **THEN** a reset that does not hold recycles the IDE on its context, and the reset runs again. The scenario then runs
  on the new IDE.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`a_dirty_reset_recycles_once_and_the_scenario_passes_on_a_new_pid`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/recycle/tests.rs (`a_dirty_reset_recycles_once_and_the_next_reset_holds`)

### Requirement: The lane-daemon verb: A run has three recycles

A run MUST have a budget of three recycles.

#### Scenario: The resets never hold
- **WHEN** the resets never hold
- **THEN** a run has a budget of three recycles. Each scenario after the budget is `testSkipped` with the reason
  `scenario '<name>' never ran: <reason>`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/recycle/tests.rs (`the_fourth_dirty_reset_exhausts_the_budget_of_three_recycles`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`resets_that_never_hold_spend_the_budget_and_skip_the_rest`)

### Requirement: The lane-daemon verb: An action proves the recycle

The action `recycle-through-failed-reset` MUST pass only on a new IDE process.

#### Scenario: The IDE recycles, or keeps its process
- **WHEN** the IDE recycles, or keeps its process
- **THEN** the host action `recycle-through-failed-reset` proves the recycle. It fails the next reset on purpose, so the
  IDE recycles and the reset runs again on the replacement. The action fails unless that reset passed on a new IDE
  process that answers the bridge. The proof spends no recycle of the run. An authored program may run this action,
  `restart-ide` and `reload-air`, and no other host id.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`the_recycle_proof_recycles_once_and_resets_the_replacement_on_a_new_pid`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`a_recycle_that_keeps_the_ide_process_fails_the_proof`)

### Requirement: The lane-daemon verb: Air reloads in place

The action `reload-air` MUST reload Air and keep the IDE process.

#### Scenario: The reload completes, or does not
- **WHEN** the reload completes, or does not
- **THEN** the host action `reload-air` reloads Air in place, and the IDE keeps its process. The verb reads the bridge
  digest from the lifecycle first. It posts the reload of `com.intellij.air` to the resident route, with no staged
  directory, within the deadline of the action. It then waits until the lifecycle names that digest again, and it pings
  the new copy. A refusal fails the action, and so does an unload or a load that did not happen. Old class loaders fail
  nothing, because the next part counts them.
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`a_reload_of_air_waits_for_the_same_bridge_plugin_and_counts_no_loader`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`a_reload_of_air_that_did_not_complete_fails_with_its_reason`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/parts.rs (`a_reload_of_air_runs_between_two_parts_on_the_same_ide`)

### Requirement: The lane-daemon verb: A bare suite has its own IDE

A bare suite MUST run last on an IDE of its own.

#### Scenario: The lane has shared and bare suites
- **WHEN** the lane has shared and bare suites
- **THEN** a suite document may state `launch: {profile: "bare", key: <launch key>}`. Such a suite runs after the suites
  of the shared IDE, on an IDE of its own. The verb quits the IDE of the lane and launches a bare IDE on a fresh context
  of the launch key. The next run launches the IDE of the lane again on its context.
- **AND** the profile is a word of the verb, and `launch` has no third field, so a document of another profile does not
  parse. The launch key is a name of lowercase letters, digits and dashes. A bare suite runs an authored program and no
  host id.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/bare.rs (`a_bare_suite_runs_last_on_its_own_ide_and_its_one_request_is_its_instruction`)
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`a_bare_launch_is_a_profile_word_and_a_section_with_no_other_field`)
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`a_launch_key_that_is_no_plain_name_is_refused`)
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`a_bare_launch_of_a_story_suite_or_of_a_host_id_is_refused`)

### Requirement: The lane-daemon verb: A variant runs after the lane

The suites of a variant MUST run after the suites of the lane and before the bare suites.

#### Scenario: The lane has variants
- **WHEN** the lane has variants
- **THEN** a lane document may state `variants`, sorted by name: each one `{name, properties}`. A suite document may
  state `variant: <name>`, and the lane document must declare that variant. The suites of a variant run after the suites
  of the IDE of the lane and their reruns, and before the bare suites. The variants run in name order, so a run switches
  the IDE once for each variant.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/variants.rs (`the_suites_of_a_variant_run_after_the_lane_suites_and_their_reruns_and_before_the_bare_suites`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/variants.rs (`the_run_order_is_the_lane_then_each_variant_by_name_then_the_bare_suites`)

### Requirement: The lane-daemon verb: A wrong variant is refused

A suite of an undeclared variant MUST be one failed container.

#### Scenario: The lane does not declare the variant
- **WHEN** the lane does not declare the variant
- **THEN** a variant name is a word of uppercase letters, digits and underscores, and a variant states at least one
  launch property. A suite of a variant that its lane document does not declare is one container failure
  `lane_document`. The verb switches no IDE for it. A bare suite states no variant.
  [@test] community/tools/vm/crates/avl-wire/src/program/lane/tests.rs (`a_variant_that_does_not_fit_the_document_is_refused`)
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`a_suite_on_a_variant_that_its_lane_does_not_declare_is_refused`)
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`a_bare_suite_with_a_variant_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/variants.rs (`a_suite_of_a_variant_that_the_lane_does_not_declare_is_a_failed_container`)

### Requirement: The lane-daemon verb: A variant adds properties

The IDE of a variant MUST get the launch properties of the lane and then its own.

#### Scenario: The run switches between the IDEs
- **WHEN** the run switches between the IDEs
- **THEN** the IDE of a variant is an IDE of the lane with the launch key `<lane key>-<variant in lowercase>`. It gets
  the lane services, the context files, the bridge token and the launch properties of the lane. The properties of the
  variant come last, so a property of the variant wins. A switch quits the held IDE and keeps its record, so the next
  switch to that IDE relaunches it on its context. A switch keeps the lane services. The verb quits the IDE of a variant
  after the suites of the variant. The next run then launches the IDE of the lane again on its context.
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`a_variant_ide_gets_the_lane_properties_and_then_those_of_its_variant`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`a_switch_keeps_the_record_of_the_ide_that_it_quits_and_holds_the_kept_record_of_the_other`)

### Requirement: The lane-daemon verb: A failed variant IDE fails its suites

A variant IDE that does not get ready MUST fail each suite of the variant.

#### Scenario: The IDE does not start
- **WHEN** the IDE does not start
- **THEN** an IDE of a variant that does not get ready fails each suite of the variant as a container failure
  `lane_launch`
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/variants.rs (`a_variant_ide_that_does_not_get_ready_fails_each_suite_of_the_variant`)

### Requirement: The lane-daemon verb: A document has one version

The runner MUST read a suite document of version 2 only.

#### Scenario: The document is of another version
- **WHEN** the document is of another version
- **THEN** a suite document states its schema version, and the verb reads version 2 only. A document of another version
  fails to parse, so the verb never reads a field that it does not know as an absent field.
  [@test] community/tools/vm/crates/avl-wire/src/program/tests.rs (`a_document_of_another_schema_version_is_refused`)

### Requirement: The lane-daemon verb: A bare IDE has a small context

A bare IDE MUST get the option files and the token of the bridge alone.

#### Scenario: The daemon launches a bare IDE
- **WHEN** the daemon launches a bare IDE
- **THEN** a bare IDE gets the option files, its own `config/options/other.xml` and the token of the bridge, and no
  other context file. It gets the stated launch properties of the lane document without the internal mode, and no
  property of a requirement or a lane service.
- **AND** the `other.xml` of a bare IDE holds the Air onboarding as completed, in the form that Air writes. A bare IDE
  measures a normal start, and the first start of a new user does work that no later start does.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_bare_context_holds_the_option_files_and_the_token_alone`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`a_bare_ide_gets_the_stated_defaults_without_the_internal_mode_or_the_requirements`)

### Requirement: The lane-daemon verb: No IDE opens a README

Every launched IDE MUST open no README at its start.

#### Scenario: The project has a README
- **WHEN** the project has a README
- **THEN** every IDE that the daemon launches opens no README at the start, so the editor area starts empty and the
  empty-state composer shows. No lane tests the opening of a README. The option files of every context hold
  `config/options/advancedSettings.xml` with `ide.open.readme.md.on.startup` set to false, the bytes of the start-up
  bench.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_bare_context_holds_the_option_files_and_the_token_alone`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_lane_context_opens_no_readme`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`the_option_templates_have_the_pinned_digest`)

### Requirement: The lane-daemon verb: A recycle opens no old tab

A recycle MUST start the IDE with no editor tab of the earlier run.

#### Scenario: The IDE recycles, or restarts for its scenario
- **WHEN** the IDE recycles, or restarts for its scenario
- **THEN** a recycle of a lane IDE starts on its context with no editor tab of the run before it. A reset that did not
  hold recycles the IDE. The decision of a run recycles it too. It does so for an IDE that exited or does not answer,
  and for a change of the context plugins. It also does so for a failed reload, after a bare suite and after the suites
  of a variant. While no IDE runs, the daemon removes the components `FileEditorManager`, `DockManager`,
  `WorkspaceFileEditorManager` and `WorkspaceDockManager` from each product workspace file of the context,
  `config/workspace/*.xml`. The platform reopens the tabs of a project from these components. A file of an older build
  holds the first two names. Every other component stays, and a file that does not parse goes as a whole. A
  `restart-ide` keeps the tabs, because its scenario tests what a restart restores. A fresh context and a bare context
  hold no such file.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/editors/tests.rs (`the_clear_removes_the_restored_tabs_and_keeps_every_other_component`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/editors/tests.rs (`a_file_with_a_component_that_does_not_close_goes_as_a_whole`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/editors/tests.rs (`the_clear_removes_the_workspace_components_and_the_old_ones`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`a_recycle_removes_the_restored_tabs_and_a_restart_keeps_them`)

### Requirement: The lane-daemon verb: A bare IDE keeps its plugins

A bare IDE MUST keep the plugin set of the product.

#### Scenario: The lane document disables a plugin
- **WHEN** the lane document disables a plugin
- **THEN** a bare IDE keeps the plugin set of the product, as the IDE of a user does. So it disables no plugin of the
  lane document, and AI Assistant stays on.
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`a_bare_context_disables_no_plugin_and_a_lane_context_disables_those_of_the_document`)

### Requirement: The lane-daemon verb: A bare IDE gets no early request

A bare IDE MUST get its first bridge request from its suite.

#### Scenario: The IDE gets ready
- **WHEN** the IDE gets ready
- **THEN** the readiness of a bare IDE is the lifecycle and the vocabulary digest only. Its scenarios run no reset, and
  the watchdog sends it no probe and no dump. So the first request of the bridge that a bare IDE gets is the first
  instruction of its suite. The trace of its scenario opens after the program, because the recorder asks the IDE for its
  facts. Its log slice starts at the first byte of the fresh log, so it holds the records of the start-up.
  [@test] community/tools/vm/crates/avl-guest/src/lane/readiness/tests.rs (`the_readiness_of_a_bare_ide_sends_no_request_of_the_bridge`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/watchdog/tests.rs (`a_quiet_hold_sends_the_ide_no_probe_and_no_dump`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/bare.rs (`a_bare_suite_runs_last_on_its_own_ide_and_its_one_request_is_its_instruction`)

### Requirement: The lane-daemon verb: A failed bare IDE fails its suite

A bare IDE that does not get ready MUST fail its suite.

#### Scenario: The IDE does not start
- **WHEN** the IDE does not start
- **THEN** a bare IDE that does not get ready fails its suite as one container failure `lane_launch`
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/bare.rs (`a_bare_ide_that_does_not_get_ready_fails_its_suite_and_the_lane_takes_its_ide_back`)

### Requirement: The lane-daemon verb: An instruction attaches its files

An instruction that answers `attachments` MUST get each file attached to the trace.

#### Scenario: The instruction answers files
- **WHEN** the instruction answers files
- **THEN** an instruction that answers `attachments` gets each file attached to the trace of its scenario. The text of
  each file goes into the run log.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/bare.rs (`a_bare_suite_runs_last_on_its_own_ide_and_its_one_request_is_its_instruction`)

### Requirement: The lane-daemon verb: A restart works while the IDE is down

`restart-ide` MUST do the file operations while the IDE is down.

#### Scenario: A scenario restarts the IDE
- **WHEN** a scenario restarts the IDE
- **THEN** `restart-ide` performs the file operations of `whileDown` while the IDE is down, and it answers
  `whileDownReads`. It then states the fixture to the new IDE.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`a_restart_performs_while_down_and_states_the_fixture_again`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/host_ids/tests.rs (`a_restart_performs_while_down_and_answers_the_reads`)

### Requirement: The lane-daemon verb: A relaunch has a name

A relaunch MUST have the name of its cause.

#### Scenario: The IDE restarts or recycles
- **WHEN** the IDE restarts or recycles
- **THEN** a relaunch for `restart-ide` launches as `restart-<n>`, and a recycle launches as `recycle-<n>`. Its line in
  the run log names the cause.
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`a_restart_performs_while_down_and_states_the_fixture_again`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/recycle.rs (`a_dirty_reset_recycles_once_and_the_scenario_passes_on_a_new_pid`)

### Requirement: The lane-daemon verb: A registry id holds a download

The registry host ids MUST hold, fail and release a package download.

#### Scenario: A scenario arms a fault
- **WHEN** a scenario arms a fault
- **THEN** the registry host ids hold, fail and release a package download, and they count the package requests after a
  mark
  [@test] community/tools/vm/crates/avl-guest/src/lane/host_ids/tests.rs (`the_registry_ids_arm_hold_release_and_check_the_package_fault`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/host_ids/tests.rs (`the_request_count_reads_the_package_requests_after_the_mark`)

### Requirement: The lane-daemon verb: An approval signs the user in

`account-approve-sign-in` MUST approve the sign-in in the JetBrains Cloud emulator.

#### Scenario: The URL is of the emulator, or of another server
- **WHEN** the URL is of the emulator, or of another server
- **THEN** `account-approve-sign-in` approves the sign-in in the JetBrains Cloud emulator. The URL must start with the
  base URL of the emulator. The emulator must answer a redirect, and the callback of the IDE must answer 200 to 399. A
  callback URL with a query and no path keeps its query, and each address of its host is tried in turn.
  [@test] community/tools/vm/crates/avl-guest/src/lane/host_ids/tests.rs (`the_sign_in_approval_follows_the_redirect_to_a_callback_with_a_query_and_no_path`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/host_ids/tests.rs (`a_url_with_a_query_and_no_path_splits_after_its_port`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/host_ids/tests.rs (`a_sign_in_url_of_another_server_is_refused`)
