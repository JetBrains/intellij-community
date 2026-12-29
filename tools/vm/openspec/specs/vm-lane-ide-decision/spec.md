---
name: vm-lane-ide-decision
description: Requirements for the decision of the lane daemon about the lane IDE before an iteration — reuse, reload, relaunch or a fresh context — and for the readiness and the end of the IDE.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/ide.rs
  - community/tools/vm/crates/avl-guest/src/ide/prepare.rs
  - community/tools/vm/crates/avl-guest/src/ide/launch.rs
  - community/tools/vm/crates/avl-guest/src/ide/gc.rs
  - community/tools/vm/crates/avl-guest/src/ide/reap.rs
  - community/tools/vm/crates/avl-guest/src/lane/identity.rs
  - community/tools/vm/crates/avl-guest/src/lane/ide.rs
  - community/tools/vm/crates/avl-guest/src/lane/readiness.rs
  - community/tools/vm/crates/avl-guest/src/lane/recycle.rs
  - community/tools/vm/crates/avl-guest/src/lane/ide/restart.rs
  - community/tools/vm/crates/avl-bridge/src/lifecycle.rs
---

# vm-lane-ide-decision

Status: Accepted
Date: 2026-12-29

## Purpose

Before each iteration the lane daemon decides about the IDE of the lane. It reuses the IDE, reloads the bridge plugin in
it, relaunches it on its context, or makes a fresh context. The iteration starts when the IDE is ready.
[Lane context](../vm-lane-ide-context/spec.md#the-lane-identity-and-the-context-files) states the context of the IDE.

## Concepts

The verb owns the lane services of one config key. They bind once for the key and live until `/shutdown`. A run of
another key stops them and binds the services of the new key. Each iteration then decides about the IDE of the key:
| the IDE of the key | the decision |
| --- | --- |
| none, or the launch record names another product | `fresh`: every IDE run under the IDE root stops, and the context is made again |
| its run is live, its bridge answers, and it holds the wanted context plugins | `reuse` |
| its run ended, or its bridge does not answer | `relaunch` on the same context |
| only the bridge plugin directory of its context plugins changed | `reload` of the bridge plugin in the running IDE |
| another context plugin directory changed | `relaunch` on the same context |
A daemon that boots again keeps the IDE of a key when the launch record names the same product and the run is live. The
proof of the decisions is a lane run on a worker, because each one needs a real IDE process.
The output forms, the dashboard and the verdict card are in
[Supervision and evidence](../vm-lane-evidence/spec.md#supervision-and-evidence).
Each refusal has a code, and the requirement that names the refusal gives the code. Examples are `no_affected_suite`,
`worker_leased` and `recycle_incomplete`.

## Requirements

### Requirement: The lane-daemon verb: An install writes its manifest last

An install of the context plugins MUST write a manifest of each file and its digest.

#### Scenario: The set is complete, or lacks the bridge
- **WHEN** the set is complete, or lacks the bridge
- **THEN** the verb installs the context plugins with a manifest that names each file and its digest. A set without the
  bridge or its resident part is refused, and so is a plugin that the distribution also carries.
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`an_install_replaces_the_plugin_directories_and_writes_the_manifest_last`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`an_install_refuses_a_missing_bridge_and_a_doubled_plugin`)

### Requirement: The lane-daemon verb: Only a bridge change reloads

Only a change of the bridge directory alone MUST be a `reload`.

#### Scenario: The bridge or another plugin changes
- **WHEN** the bridge or another plugin changes
- **THEN** the decision compares the digest of each context plugin directory. A change of the bridge directory alone is
  a `reload`. Each other change is a `relaunch`, and its reason names the directories that changed. The controller, the
  verb and the resident plugin compute the digest of a directory by one formula.
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`only_a_change_of_the_bridge_directory_alone_is_a_reload`)
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`the_digest_of_a_plugin_directory_is_over_its_own_files_in_destination_order`)

### Requirement: The lane-daemon verb: A reload waits for its digest

A reload MUST wait until the lifecycle names the new digest.

#### Scenario: The resident plugin reloads the bridge
- **WHEN** the resident plugin reloads the bridge
- **THEN** a reload writes the bridge directory to `<context>/plugin-staging/<the first 12 hex digits of its digest>`,
  outside the plugin directory. It then asks the resident plugin to reload the bridge plugin from there. It waits up to
  30 s until the lifecycle state names the new digest. Readiness then pings the new copy. Each step writes a timed line
  into the run log.
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`the_staged_copy_holds_the_bridge_files_outside_the_plugin_directory`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`a_clean_reload_waits_for_the_new_digest_in_the_lifecycle`)
  [@test] community/tools/vm/crates/avl-bridge/src/client/tests.rs (`a_documented_post_answers_the_named_statuses_with_their_document`)

### Requirement: The lane-daemon verb: A failed reload is a relaunch

A reload that fails MUST be a `relaunch` with the reason.

#### Scenario: A step of the reload fails
- **WHEN** a step of the reload fails
- **THEN** a reload that fails is a `relaunch`, and its reason names the failure. A refused reload fails. So does an
  unload or a load that did not run. An old class loader that stays reachable fails too. A reason in the answer, another
  digest, and no new digest within 30 s also fail. The relaunch starts the new copy. Either the reload put the directory
  in place, or the install of the relaunch writes it.
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`each_answer_that_is_not_a_clean_reload_names_its_relaunch`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`a_refusal_a_leak_and_a_driver_failure_are_each_a_relaunch`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/reload/tests.rs (`a_digest_that_the_lifecycle_never_names_ends_the_wait`)

### Requirement: The lane-daemon verb: A decision is a record

Each decision about the IDE MUST be a `decision` record.

#### Scenario: The daemon decides
- **WHEN** the daemon decides
- **THEN** each decision about the IDE is a `decision` record of the run stream, and its line goes into the run log. The
  controller publishes the record as its own `decision` record.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`a_decision_record_of_the_lane_daemon_decodes_and_keeps_its_bytes`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/execution.rs (`a_decision_of_the_lane_daemon_is_published_as_a_decision`)

### Requirement: The lane-daemon verb: A ready IDE answers

An IDE MUST be ready only when its lifecycle, its robot and its ping agree.

#### Scenario: The bridge answers with another robot
- **WHEN** the bridge answers with another robot
- **THEN** an IDE is ready when the lifecycle says `READY`, the robot is the input-events robot, and the ping echoes its
  nonce
  [@test] community/tools/vm/crates/avl-guest/src/lane/readiness/tests.rs (`a_ready_ide_passes_the_gate_after_one_chain_of_the_robot_and_the_ping`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/readiness/tests.rs (`another_robot_is_refused`)

### Requirement: The lane-daemon verb: A vocabulary skew is refused

A bridge with another flow vocabulary MUST be refused.

#### Scenario: The bridge names another digest, or none
- **WHEN** the bridge names another digest, or none
- **THEN** a bridge that serves another flow vocabulary than the documents jar of the run is refused as
  `lane_vocabulary_skew`, which names both digests. A bridge that names no digest passes, and the daemon notes that
  once.
  [@test] community/tools/vm/crates/avl-guest/src/lane/readiness/tests.rs (`a_vocabulary_of_another_build_is_a_skew_and_a_missing_one_is_noted_once`)

### Requirement: The lane-daemon verb: A failed bind ends the wait

An IDE whose control server did not bind MUST NOT get ready.

#### Scenario: The port of the control server is taken
- **WHEN** the port of the control server is taken
- **THEN** an IDE whose control server of the controlled agents did not bind never gets ready. Readiness ends at the
  first state that names the failure, and it refuses as `lane_control_bind_failed` with the text of the failure.
  [@test] community/tools/vm/crates/avl-guest/src/lane/readiness/tests.rs (`a_failed_control_bind_ends_the_gate_at_once_with_its_text`)

### Requirement: The lane-daemon verb: An ended run ends the wait

An IDE whose run ended MUST end the readiness at once.

#### Scenario: The IDE dies before it is ready
- **WHEN** the IDE dies before it is ready
- **THEN** an IDE whose run ended never gets ready. Before each poll, the readiness asks the run supervisor whether the
  run of the held IDE ended. An ended run ends the gate at once with `lane_ide_not_ready`. So an IDE that the watchdog
  killed ends the run in seconds, and not after the 600 s of the gate.
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_wait_whose_process_ended_ends_at_once_with_the_reason`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/readiness/tests.rs (`a_wait_on_an_ide_whose_run_ended_is_refused_at_once`)
  [@test] community/tools/vm/crates/avl-guest/tests/cli.rs (`lane_run_writes_the_record_of_its_watchdog_thread_on_standard_output`)

### Requirement: The lane-daemon verb: A quit asks first

A quit MUST ask the IDE through its bridge before a kill.

#### Scenario: The IDE quits, or stays
- **WHEN** the IDE quits, or stays
- **THEN** a quit asks the IDE through its bridge and waits one minute for the run to end. Then a kill with a thread
  dump follows. A process that survives both is a refusal, and no launch lands beside it.
  [@test] community/tools/vm/crates/avl-guest/src/lane/readiness/tests.rs (`a_quit_is_one_request`)
