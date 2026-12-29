---
name: vm-lane-suite-selection
description: Requirements for the selection of the UI-lane suites — which suites a changed path, a flow or a suite id reaches, and how a run splits them into lanes.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-testkit/src/tartfake.rs
  - community/tools/vm/crates/avl-affected/src/affected.rs
  - community/tools/vm/crates/avl-affected/src/affected/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs
  - community/tools/vm/crates/avl-vm/src/lane/affected.rs
  - community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs
  - community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs
---

# vm-lane-suite-selection

Status: Accepted
Date: 2026-12-29

## Purpose

The UI-lane controller runs the Air UI scenarios on a worker. It leases the worker and starts the lane daemon
there. Then it runs the suites that a change reaches, and it reports the verdict with the evidence.

[Flow UI Scenarios](../../../../../../plugins/air/openspec/specs/air-testing-ui-suite-documents/spec.md) specifies the scenario programs, the
lane harness and the daemon's side of the control channel. [Scenario Traces](../vm-trace-bundle/spec.md) specifies the
trace bundle.

## Goals

- A caller names the changed paths, and the controller runs every suite that those paths reach.
- One run gives one verdict, with the evidence of each failure and a rerun command.
- A failure names its cause, and never only a timeout.
- A worker lease and a warm daemon survive between runs, and the controller gives back what it took.

## Non-goals

- Writing the scenario programs. The generator and the lane harness own them.
- Deciding what counts as an intruder dialog. The IDE decides that.
- Recording the trace bundle. The recorder writes it.

## Concepts

The generator publishes the suite facts that the controller reads, as
[Flow UI Scenarios](../../../../../../plugins/air/openspec/specs/air-testing-ui-suite-documents/spec.md#generation)
states.

## Requirements

### Requirement: The suites a change reaches: A path reaches its suites

The controller MUST answer which generated suites the named paths reach.

#### Scenario: The caller names paths
- **WHEN** the caller names paths
- **THEN** the controller answers which generated suites the paths a caller names reach. It reads the flow tags in those
  paths and the committed suite documents. The caller names the paths, and the controller reads no diff.
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs

### Requirement: The suites a change reaches: A story flow links the suites

A declared flow MUST reach the suites of the story flows that it implements.

#### Scenario: One, several or no story flows claim the flow
- **WHEN** one, several or no story flows claim the flow
- **THEN** a declared flow reaches the suites of the story flows it implements. So a path which declares only an
  implementation flow reaches a suite. The controller joins, and it derives that link no second time.
- **AND** one implementation flow reaches the suites of every story flow which claims it. The link is many to many.
- **AND** an implementation flow which no story flow claims reaches no suite, and keeps the reason for it
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs

### Requirement: The suites a change reaches: Five relations have an order

A path MUST reach a suite by the first of the ordered relations.

#### Scenario: A path is a suite document, a harness file, a profile or a source
- **WHEN** a path is a suite document, a harness file, a profile or a source
- **THEN** a path reaches a suite in five ways, in this order of precedence. The suite's own document or test class
  reaches that suite. A path in a lane harness module reaches every suite of the lanes that module serves. A profile's
  `[suite: <id>]` attribute names one suite. A declared flow reaches every suite which walks that flow. A path reaches
  every suite whose routes walk its own module.
- **AND** the lane harness modules are the bridge and the fake agents. The bridge holds the state reset and the authored
  bodies. The lane-wide paths are the controller and the lane files of `plugins/air/tests/integration`. A change there
  can break every suite of its lanes, so a narrower answer would hide a failure.
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs

### Requirement: The suites a change reaches: A tag answers first

A path whose tag answered MUST use no spec and no module relation.

#### Scenario: A path has a flow tag, or none
- **WHEN** a path has a flow tag, or none
- **THEN** the two tag relations answer before the spec and module relations, and a path whose tag answered uses no
  other relation. The module relation is the coarse one, because a `module:` endpoint covers its own module and every
  module under it.
- **AND** a path which no tag answered reaches the suites of its owning specs. A spec owns a path through its `targets`,
  and its test links name the suites. For a path with no tag, the spec relation and the module relation answer together.
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs

### Requirement: The suites a change reaches: An authored suite is mapped the same way

An authored suite MUST be mapped through its suite document.

#### Scenario: A path reaches an authored suite
- **WHEN** a path reaches an authored suite
- **THEN** an authored suite is mapped the same way as a generated suite, through its suite document
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs

### Requirement: The suites a change reaches: A directory stands for its files

A named directory MUST stand for the files that git tracks or would track under it.

#### Scenario: The directory has files, or none
- **WHEN** the directory has files, or none
- **THEN** a named directory stands for the files that git tracks or would track under it. A directory with no such file
  reaches no suite, and gives its own reason.
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs

### Requirement: The suites a change reaches: An answer has its reason

The answer MUST give the fact and the lane of each suite, and a reason for each other path.

#### Scenario: Some paths reach a suite, and others do not
- **WHEN** some paths reach a suite, and others do not
- **THEN** the answer gives the authored fact which matched each suite. That fact is a suite id, a lane harness module,
  a flow id, a spec or a module.
- **AND** the answer gives the lane of each suite, in the lane vocabulary of the controller
- **AND** the answer names each path which reaches no suite, and gives one reason for it. The reasons are separate
  because the next action differs. A path in a module no route walks gives that module with the reason. The other
  reasons are a path with no flow tag and no module, and a flow which declares no suite. A path the controller cannot
  read gives its own reason.
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs

### Requirement: The suites a change reaches: A run takes changed paths

`run --changed` MUST run the suites that the paths reach.

#### Scenario: The user names changed paths
- **WHEN** the user names changed paths
- **THEN** `run --changed` runs the suites those paths reach. Every bare argument after `--changed` is a changed path.
  For each lane, the selection is the lane and one class filter for each suite. `--base <rev>` compares a Kotlin file of
  the test bridge with that revision, as `suites --base` does, and the next command of `suites` repeats it.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs

### Requirement: The suites a change reaches: A run splits into lanes

A `run` MUST run one iteration for each reached lane.

#### Scenario: The answer reaches several lanes
- **WHEN** the answer reaches several lanes
- **THEN** without `--lane`, a `run` whose answer reaches several lanes runs one iteration for each lane. The order is
  `ui`, `ui-real`, `gui-chat`, on one worker, and every lane runs on the selected backend. `--lane` runs one lane only.
- **AND** a run of several lanes gives one reply, with one entry for each lane. The worst lane gives the exit code. An
  iteration which leaves no report stops the run, and the reply names each later lane as not run.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs

### Requirement: The suites a change reaches: A shard refuses two lanes

`shard` and `flake` MUST refuse an answer of two lanes.

#### Scenario: The paths reach two lanes
- **WHEN** the paths reach two lanes
- **THEN** `shard` and `flake` run one lane, so they refuse an answer of two lanes as `affected_lanes_ambiguous`. The
  refusal names the lanes and the number of suites of each lane. It orders the lanes as the controller declares them,
  and it recommends no lane.
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs
  [@test] community/tools/vm/crates/avl-affected/src/suites/tests.rs

### Requirement: The suites a change reaches: A wide answer says so

The answer MUST say when every reached suite came from a `module:` endpoint.

#### Scenario: No path has a flow tag
- **WHEN** no path has a flow tag
- **THEN** the answer says when every reached suite came from a `module:` endpoint. Such an answer covers whole modules,
  so a flow tag on the path narrows it.
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs

### Requirement: The suites a change reaches: An uncovered change is refused

A change that no suite covers MUST be refused as `no_affected_suite`.

#### Scenario: No suite covers the paths
- **WHEN** no suite covers the paths
- **THEN** a change which no suite covers is refused as `no_affected_suite`. The refusal names each path with the reason
  for it. An iteration which runs no test is not a passing iteration.
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs

### Requirement: The suites a change reaches: An id selects suites

A flow id MUST select every suite whose scenarios tell or walk that flow.

#### Scenario: The user names a flow or a suite
- **WHEN** the user names a flow or a suite
- **THEN** a flow id selects every generated suite whose scenarios tell or walk that flow. It also selects every suite
  whose story flows implement that flow. A suite id selects that one suite, generated or authored. `vm.cmd run` accepts
  both.
- **AND** a flow or a suite selector makes the selection that `run --changed` makes, one lane or several
  [@test] community/tools/vm/crates/avl-affected/src/suites/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs

### Requirement: The suites a change reaches: An explicit lane stays out

A path, a flow or a suite id MUST NOT reach a suite of an explicit-only lane.

#### Scenario: The suite is of `ui-perf`
- **WHEN** the suite is of `ui-perf`
- **THEN** the suite catalog table names the document lane of each explicit-only lane, `UI_PERF` for `ui-perf`. A
  changed path, a flow and a suite id never reach a suite of such a lane. A suite id of one is refused as
  `explicit_only_lane`, and the refusal names `--lane <lane>`. The table refuses a lane that states both a catalog lane
  and a document lane.
  [@test] community/tools/vm/crates/avl-affected/src/suites/tests.rs (`no_flow_or_suite_id_reaches_a_suite_of_an_explicit_only_lane`)
  [@test] community/tools/vm/crates/avl-affected/src/catalog_table/tests.rs (`the_parser_refuses_a_suite_lane_that_contradicts_its_lane`)
  [@test] community/tools/vm/crates/avl-affected/src/affected/tests.rs (`a_harness_path_reaches_no_suite_of_an_explicit_only_lane`)

### Requirement: The suites a change reaches: An unknown id is refused

An unknown flow id or suite id MUST be refused as `usage`.

#### Scenario: The user names an unknown id, or an untested flow
- **WHEN** the user names an unknown id, or an untested flow
- **THEN** an unknown flow id or suite id is refused as `usage`, and the refusal names the nearest known ids. A story
  flow which no generated suite tests is refused as `no_affected_suite`, with the reason "no e2e suite tests this flow".
  The two refusals come before a build and before a lease.
  [@test] community/tools/vm/crates/avl-affected/src/suites/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs

### Requirement: The suites a change reaches: A build comes before the lease

A `run` without a receipt MUST build on the host before it leases a worker.

#### Scenario: The build passes, fails, or the user interrupts
- **WHEN** the build passes, fails, or the user interrupts
- **THEN** `run` without `--lease-file` builds on the host first, and then leases one worker for the iteration. It
  releases that lease on every exit, and its reply gives the holder, the worker and the disposition as `lease`. An
  interrupt keeps the lease, and the refusal names its receipt. `run` with `--lease-file` runs on the worker of that
  receipt, and it releases nothing.
- **AND** `shard` and `flake` build on the host before they lease, as `run` does, so a failed build costs no acquisition
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs

### Requirement: The suites a change reaches: Suites answers without a run

`suites` MUST answer the same resolution and run no test.

#### Scenario: The user asks for the suites, or an iteration failed
- **WHEN** the user asks for the suites, or an iteration failed
- **THEN** `suites` answers the same resolution, and runs no test. It takes no receipt, and it touches no worker. Its
  last line gives the number of suites, the number of suites of each lane, and the lanes a `run` runs.
- **AND** a failed iteration gives one command for each failed class. A failure which names no class gives no command.
  [@test] community/tools/vm/crates/avl-vm/src/lane/affected/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs

## Testing / Local Run

- Ask which suites a change reaches with `./community/tools/vm.cmd suites <changed-path>...`.
- Run those suites with `./community/tools/vm.cmd run --changed <changed-path>...`.
- Run the suites of one flow with `./community/tools/vm.cmd run flow-rename-session`, or one suite with
  `./community/tools/vm.cmd run rename-session`.

## Open Questions / Risks

The [controller to-do list](../../../docs/ui-lane-controller-todo.md) holds the open work.

## References

- [A flow id and a suite id are test selectors, and run takes its own lease](../../changes/archive/2026-09-24-a-flow-is-a-test-selector/design.md)
- [The UI-lane tooling is one Rust implementation in one cargo workspace that Bazel builds](../../changes/archive/2026-09-26-the-ui-lane-tooling-is-rust/design.md)
- [A lease release keeps a parked warm daemon, and an acquisition prefers the warm slot](../../changes/archive/2026-10-10-a-warm-daemon-survives-a-lease-release/design.md)
- [The controller reaches the guest daemon and the image-build SSH through the exec channel](../../changes/archive/2026-11-08-the-controller-reaches-the-guest-through-the-exec-channel/design.md)
- [A worker on Apple container is reached without `exec -i`](../../changes/archive/2026-12-28-a-worker-on-apple-container-is-reached-without-exec-i/design.md)
- [The lane IDE runs closed under the guest agent, and the HTTP bridge is the only way in](../../../../../../plugins/air/openspec/changes/archive/2026-10-09-the-lane-ide-is-a-closed-process-that-the-http-bridge-reaches/design.md)
- [Flow UI Scenarios](../../../../../../plugins/air/openspec/specs/air-testing-ui-suite-documents/spec.md)
- [Scenario Traces](../vm-trace-bundle/spec.md)
