---
name: vm-lane-daemon-build
description: Requirements for the worker and the build of the lane daemon — the container engine, the inputs and their identities, the runtime descriptor, and the start of the daemon on the guest.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/supervisor.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/launch.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/state.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/identity.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/supervise.rs
  - community/tools/vm/crates/avl-guest/src/image.rs
  - community/tools/vm/crates/avl-guest/src/image/provision.rs
  - community/tools/vm/crates/avl-guest/src/image/validate.rs
  - community/tools/vm/crates/avl-guest/src/linux.rs
  - community/tools/vm/crates/avl-guest/src/linux/validate.rs
  - community/tools/vm/crates/avl-guest/src/relay.rs
  - community/tools/vm/crates/avl-guest/src/read_file.rs
  - community/tools/vm/crates/avl-guest/src/lane/build_log.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/thread_dump.rs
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
  - community/tools/vm/crates/avl-vm/src/console.rs
  - community/tools/vm/crates/avl-vm/src/console/**
  - community/tools/vm/crates/avl-wire/src/progress.rs
  - community/tools/vm/crates/avl-host-sys/src/proc.rs
  - community/tools/vm/crates/avl-host-sys/src/proc/stream.rs
  - community/tools/vm/crates/avl-host-sys/src/fs.rs
  - community/tools/vm/crates/avl-host-sys/src/lock.rs
  - community/tools/vm/crates/avl-host-sys/src/proc/identity.rs
  - community/tools/vm/crates/avl-vm/src/daemon/performance.rs
  - community/tools/vm/crates/avl-vm/src/daemon/results.rs
  - community/tools/vm/crates/avl-vm/src/report.rs
  - community/tools/vm/crates/avl-vm/src/report/time.rs
  - community/tools/vm/crates/avl-vm/src/worker/hypervisor.rs
  - community/tools/vm/crates/avl-host-sys/src/share.rs
  - community/tools/vm/crates/avl-host-sys/src/paths.rs
  - community/tools/vm/crates/avl-host-sys/src/runfiles.rs
  - community/tools/vm/crates/avl-host-sys/src/guest/runfiles.rs
  - community/tools/vm/crates/avl-wire/src/runfiles.rs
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
  - community/tools/vm/crates/avl-host-sys/src/guest.rs
  - community/tools/vm/crates/avl-host-sys/src/guest/parity.rs
  - community/tools/vm/crates/avl-host-sys/src/guest/agent.rs
  - community/tools/vm/crates/avl-host-sys/src/guest/supervisor.rs
  - community/tools/vm/crates/avl-host-sys/src/guest/storage.rs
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
  - community/tools/vm/crates/avl-host-sys/src/interrupt.rs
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

# vm-lane-daemon-build

Status: Accepted
Date: 2026-12-29

## Purpose

The controller builds the lane daemon on the host and starts it on a worker. Each input of the daemon and of the lane
IDE has an identity, so the controller knows what it must push, restart or keep.
[Suite selection](../vm-lane-suite-selection/spec.md) states which suites run.

## Concepts

The rest of the scenario matrix is in
[Flow UI Scenarios](../../../../../../plugins/air/openspec/specs/air-testing-ui-lanes/spec.md#coverage).

## Requirements

### Requirement: The daemon build and the launch identity: A worker has the host architecture

A Docker worker MUST run the architecture of its host.

#### Scenario: The engine has the same or another architecture
- **WHEN** the engine has the same or another architecture
- **THEN** a Docker worker runs the architecture of its host. The controller refuses an engine of another architecture.
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/tests.rs
  [@test] community/tools/vm/crates/avl-base/src/config/tests.rs

### Requirement: The daemon build and the launch identity: macOS chooses the engine

A macOS host without a named engine MUST use Apple `container` from macOS 26 on.

#### Scenario: The Mac is new, old, or names an engine
- **WHEN** the Mac is new, old, or names an engine
- **THEN** a macOS host that names no engine runs the Docker workers on Apple `container` from macOS 26 on Apple
  silicon. Another Mac keeps the engine of its host environment. Its first engine command refuses `docker_missing` when
  that engine does not answer. A host that names an engine in `DOCKER_BIN` or `DOCKER_HOST` keeps that engine. When that
  engine does not answer on a Mac that can run Apple `container`, the refusal says which variable to unset. A set
  `AIR_VM_DOCKER_ENGINE` is refused `invalid_environment`.
  [@test] community/tools/vm/crates/avl-base/src/config/tests/container_backend.rs (`the_macos_version_chooses_the_engine`)
  [@test] community/tools/vm/crates/avl-base/src/config/tests/container_backend.rs (`the_removed_engine_variable_is_refused`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/tests.rs (`an_older_mac_that_names_no_engine_is_told_the_two_ways_out`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/tests.rs (`a_silent_named_engine_is_told_to_unset_the_variable_that_names_it`)

### Requirement: The daemon build and the launch identity: The engine runs in the session

The controller MUST use the server of the login session and never stop it.

#### Scenario: The server is down, of another install, or on another volume
- **WHEN** the server is down, of another install, or on another volume
- **THEN** on Apple `container`, the controller uses the server of the login session and never stops it. It starts a
  server that is down. It refuses a server of another install with another major version.
- **AND** on Apple `container`, a pinned CLI on another volume than the runtime root runs from a copy under the runtime
  root. There is one copy per pin. The copy is made once, passes a signature check before it is used, and is reused
  without one. A copy that fails the check is refused and left nowhere. The copies of other pins go once the server of
  the session runs from the copy of this pin. A CLI that `CONTAINER_BIN` names runs as it is.
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/install/tests.rs

### Requirement: The daemon build and the launch identity: A worker is host-only

The workers on Apple `container` MUST share one host-only network.

#### Scenario: The network is absent, named, or of another mode
- **WHEN** the network is absent, named, or of another mode
- **THEN** on Apple `container`, the workers share one host-only network, so a worker leaves DNS port 53 of the host
  free. The controller makes the network when it is absent and never deletes it. A worker gets no nameserver. An
  explicit `AIR_VM_NETWORK=nat` keeps the default network of the engine with a nameserver. The modes `softnet` and
  `bridged` are refused `invalid_environment`. A network of that name with another mode is refused
  `container_network_conflict`. A worker with another network in its create record is made again.
  [@test] community/tools/vm/crates/avl-base/src/config/tests/container_backend.rs (`a_container_worker_is_host_only_by_default`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/tests.rs (`a_worker_on_the_nat_network_is_made_again_on_the_host_only_one`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/tests.rs (`an_explicit_nat_keeps_the_nameserver_and_makes_no_network`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/tests.rs (`a_network_of_the_name_with_another_mode_is_refused`)

### Requirement: The daemon build and the launch identity: A container has the limits of a worker

Each container MUST get the memory and the CPUs of one worker.

#### Scenario: A container starts, or stops at its start
- **WHEN** a container starts, or stops at its start
- **THEN** on Apple `container`, each build gets a nameserver, and each container gets the memory and the CPUs of one
  worker. A container that stops while it starts is refused with its log and its boot log.
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/tests.rs (`a_start_speaks_the_apple_dialect`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/tests.rs (`a_container_that_stops_while_starting_quotes_both_logs`)

### Requirement: The daemon build and the launch identity: No command keeps a pipe

The controller MUST NOT run `exec -i` on Apple `container`.

#### Scenario: The controller sends stdin to a guest command
- **WHEN** the controller sends stdin to a guest command
- **THEN** on Apple `container`, the controller never runs `exec -i`, because the engine keeps its pipe open until the
  container stops. A connection to the daemon goes through a Unix socket that the container publishes. The stdin of a
  guest command is a private file in a directory that the container mounts read-only. The file goes when the command
  ends.
  [@test] community/tools/vm/crates/avl-vm/src/worker/channel/container/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/relay/tests.rs (`the_socket_bridges_each_connection_and_ends_an_unanswered_one`)

### Requirement: The daemon build and the launch identity: A silent socket is a refusal

A published socket that no daemon answers MUST be a refused connection.

#### Scenario: The daemon does not listen, or the path is too long
- **WHEN** the daemon does not listen, or the path is too long
- **THEN** a published socket that no daemon answers is a refused connection. A socket path that macOS cannot use is
  refused `unsafe_share_path` before the create.
  [@test] community/tools/vm/crates/avl-vm/src/worker/channel/container/tests.rs (`a_daemon_that_does_not_listen_is_a_refused_connection`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/channel/container/tests.rs (`a_create_removes_a_stale_socket_and_refuses_a_path_it_cannot_declare`)

### Requirement: The daemon build and the launch identity: A directory is a data input

The daemon MUST accept declared directories as data inputs.

#### Scenario: A file, a permission or a link changes
- **WHEN** a file, a permission or a link changes
- **THEN** the daemon accepts declared directories as data inputs. A changed file, path, permission, or link changes
  their identity.
  [@test] community/tools/vm/crates/avl-report/src/digest/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs

### Requirement: The daemon build and the launch identity: The cache keeps its last sweep

The digest cache MUST keep only the files that its last sweep read.

#### Scenario: A sweep reads files, or none
- **WHEN** a sweep reads files, or none
- **THEN** the digest cache keeps only the files that its last sweep read. A sweep that read nothing keeps the whole
  cache.
  [@test] community/tools/vm/crates/avl-report/src/digest/tests.rs (`a_save_keeps_only_the_entries_of_its_sweep`)

### Requirement: The daemon build and the launch identity: A plugin file has its place

The runtime descriptor MUST name each file of a context plugin with its place.

#### Scenario: A file changes, or its place is wrong
- **WHEN** a file changes, or its place is wrong
- **THEN** the runtime descriptor names each file of a context plugin with its place below the plugin directory of the
  IDE context. A place that leaves that directory, or that two files claim, is refused. The files have an identity of
  their own, apart from the product and the mount identities. A changed file changes only that identity.
  [@test] community/tools/vm/crates/avl-wire/src/runtime/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs

### Requirement: The daemon build and the launch identity: A lane input is pushed by its digest

The controller MUST push the lane inputs by their digest.

#### Scenario: The fake agent changes
- **WHEN** the fake agent changes
- **THEN** the runtime descriptor names three lane inputs. They are the fake agent of the guest, and the jars of the
  suite documents and of the lane documents. The controller pushes them by digest with the context plugin files. No
  identity reads them, so an edit of the fake agent refreshes no share, keeps the IDE and keeps the daemon. The guest
  agent still gives the new fake agent to the next agent process, as
  [the context files](../vm-lane-ide-context/spec.md#the-lane-identity-and-the-context-files) state. The descriptor
  refuses a lane input that the data or another field of the descriptor also names. Each iteration names the digest of
  each lane input in the journal.
  [@test] community/tools/vm/crates/avl-wire/src/runtime/tests.rs (`every_way_the_descriptor_can_be_wrong_is_its_own_refusal`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`a_changed_fake_agent_changes_no_identity_and_only_its_pushed_digest`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/push.rs (`push_jars_uploads_only_missing_digests`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/warm.rs (`an_iteration_names_the_digests_of_the_lane_inputs`)

### Requirement: The daemon build and the launch identity: One reader reads the documents

One reader MUST read the suite and lane documents from a directory or a zip.

#### Scenario: The source is a directory, a zip, or neither
- **WHEN** the source is a directory, a zip, or neither
- **THEN** one reader reads the suite documents and the lane documents from a directory or from a zip. The zip can be
  the resource jar that the controller pushes. Both sources give the same names and the same bytes. A source with no
  document is refused, and so is a source that is neither a directory nor a zip.
  [@test] community/tools/vm/crates/avl-wire/src/program/documents/tests.rs
  [@test] plugins/air/tests/integration/vm-contract/lane_documents.rs (`the_jar_and_the_directory_give_the_committed_lane_documents`)

### Requirement: The daemon build and the launch identity: The vocabulary has a digest

The reader MUST give the digest of `flow-vocabulary.json`.

#### Scenario: The source has the file, or lacks it
- **WHEN** the source has the file, or lacks it
- **THEN** the same reader gives the digest of the flow vocabulary. It is the lowercase hex SHA-256 of the bytes of
  `flow-vocabulary.json` at the root of the source. A source without that file is refused by its name. No document
  states the digest, and the bridge module holds a copy of the file with the same bytes.
  [@test] community/tools/vm/crates/avl-wire/src/program/documents/tests.rs (`a_source_without_the_flow_vocabulary_file_is_refused_by_name`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`the_selection_carries_the_digest_of_the_flow_vocabulary_file_and_a_root_without_it_is_refused`)
  [@test] plugins/air/tests/integration/vm-contract/lane_documents.rs (`the_jar_the_directory_and_the_bridge_give_one_flow_vocabulary_file`)

### Requirement: The daemon build and the launch identity: A VM gets no agent CLI

The preparation of a VM MUST install no agent CLI.

#### Scenario: The image is new or old
- **WHEN** the image is new or old
- **THEN** VM preparation installs and probes no agent CLI. An existing image can keep an unused installation.
  [@test] community/tools/vm/crates/avl-vm/src/lane/env/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/image/provision/tests.rs

### Requirement: The daemon build and the launch identity: A static flag is in the identity

A changed static flag MUST restart the daemon.

#### Scenario: A flag of the descriptor changes
- **WHEN** a flag of the descriptor changes
- **THEN** the launch identity reads the static flags of the runtime descriptor, the boot settings of the controller and
  the daemon environment. A changed static flag restarts the daemon.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`the_launch_digest_is_composed_of_the_static_launch_the_boot_settings_and_the_environment`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`a_changed_static_flag_changes_the_launch_digest`)

### Requirement: The daemon build and the launch identity: The environment is in the identity

A changed value of the daemon environment MUST restart the daemon.

#### Scenario: A value changes
- **WHEN** a value changes
- **THEN** the daemon environment is part of the launch identity. A changed value restarts the daemon.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs

### Requirement: The daemon build and the launch identity: The event file names the descriptor and the agent

The controller MUST ask Bazel nothing after the lane build.

#### Scenario: The event file names the descriptor, or does not
- **WHEN** the event file names the descriptor, or does not
- **THEN** the event file of the lane build names the runtime descriptor and the guest agent. So the controller asks
  Bazel nothing between the build and the iteration. A build whose event file names no descriptor makes the controller
  ask Bazel, and a note says so. A command without a build asks Bazel where the agent is. The lane build builds no pinned
  tool.
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/agent/tests.rs (`the_agent_of_a_build_needs_no_query`)
  [@test] community/tools/vm/crates/avl-vm/src/lane/bazel/tests.rs (`a_lane_build_names_the_descriptor_and_the_agent_and_no_query_follows`)
  [@test] community/tools/vm/crates/avl-vm/src/lane/bazel/tests.rs (`a_failed_build_forgets_the_files_of_the_build_before_it`)
  [@test] community/tools/vm/crates/avl-vm/src/lane/bazel/tests.rs (`the_lane_build_builds_this_guests_agent`)

### Requirement: The daemon build and the launch identity: A pinned tool is recorded

The controller MUST record the path of each pinned tool.

#### Scenario: The pin changes, or the file is gone
- **WHEN** the pin changes, or the file is gone
- **THEN** the controller records the path of each pinned tool in its runtime root. The record is valid for the digest
  of the file that pins the tool and for the Bazel user root. A later process reads the record and asks Bazel nothing. A
  changed pin, or a recorded file that is gone, resolves the tool again with one query.
  [@test] community/tools/vm/crates/avl-vm/src/worker/pin/tests.rs (`a_recorded_path_answers_the_next_process_without_a_query`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/pin/tests.rs (`a_changed_pin_resolves_again`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/pin/tests.rs (`a_recorded_file_that_is_gone_resolves_again`)

### Requirement: The daemon build and the launch identity: A guest is a target

No Bazel command of the controller MUST carry a build option of its own.

#### Scenario: The controller builds for each guest
- **WHEN** the controller builds for each guest
- **THEN** no Bazel command of the controller carries a build option of its own. The guest is a target: the controller
  builds the daemon target of its guest OS. The lane builds no runfile links, and the controller reads the MANIFEST of
  the runtime descriptor on every host. A tree beside the MANIFEST is ignored, because it can be one of an earlier
  build.
  [@test] community/tools/vm/crates/avl-vm/src/lane/bazel/tests.rs (`every_invocation_carries_no_build_option_of_its_own`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`each_guest_builds_its_own_daemon_target`)
  [@test] community/tools/vm/crates/avl-host-sys/src/runfiles/tests.rs (`a_host_reads_the_manifest_even_beside_a_tree`)

### Requirement: The daemon build and the launch identity: The journal has the prepare phase

The journal MUST have the phase `prepare` after the host build.

#### Scenario: A run starts
- **WHEN** a run starts
- **THEN** the journal has the phase `prepare`, from the end of the host build to the end of the digest sweep. Its
  progress names the time of the descriptor lookup, the cache open, the digests, the cache save and the runfiles tree.
  The record `runStarted` names when the process started. So the journal shows the build of the `vm.cmd` wrapper before
  it.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs (`the_build_comes_before_the_lease`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs (`a_process_start_reads_as_rfc3339_in_utc`)

### Requirement: The daemon build and the launch identity: The journal has the worker phase

The journal MUST have the phase `worker` between the lease and the iteration.

#### Scenario: An iteration starts on a leased worker
- **WHEN** an iteration starts on a leased worker
- **THEN** the journal has the phase `worker`, from the lease to the start of the iteration. Its progress names the time
  of the container check, the daemon status, the agent digests, the free space check and the push.
- **AND** it holds the phase `daemon-start` when the daemon starts
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/warm.rs (`a_warm_iteration_times_the_steps_before_the_run`)

### Requirement: The daemon build and the launch identity: The IDE has its own JBR

The lane IDE MUST run on the JBR of its distribution.

#### Scenario: The daemon starts, or the JBR changes
- **WHEN** the daemon starts, or the JBR changes
- **THEN** the controller tells the daemon how to launch the lane IDE. It names the installed guest agent and the
  directory of the IDE contexts. It names no JVM, because the IDE runs on the JBR of its distribution.
- **AND** the lane daemon runs no JVM, and a daemon start copies no JBR to the guest. The `jbr` section of the runtime
  descriptor names only the platform of the guest. No identity reads a file of the JBR. The product identity reads the
  fingerprint of the distribution, and the fingerprint covers the JBR.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`a_changed_or_missing_jbr_moves_no_identity`)
  [@test] community/tools/vm/crates/avl-wire/src/runtime/tests.rs (`the_jbr_section_keys_are_the_ones_the_reader_reads`)

### Requirement: The daemon build and the launch identity: The guest reads no checkout

A worker MUST have one read-only share, the Bazel output root.

#### Scenario: Two checkouts use one worker
- **WHEN** two checkouts use one worker
- **THEN** the guest reads no checkout. A worker has one share, the Bazel output user root, read-only, on every backend.
  A path of the checkout does not map to a guest path. A set `AIR_VM_REPO_SHARE_NAME` is refused.
- **AND** the parity layout links the Bazel output root and makes the writable roots of a run. It makes no checkout
  directory and probes no `.git`. Its marker and its receipt name no checkout, so a worker serves every checkout of the
  host.
  [@test] community/tools/vm/crates/avl-host-sys/src/share/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/paths/tests.rs
  [@test] community/tools/vm/crates/avl-base/src/config/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/tests.rs (`a_second_checkout_declares_the_same_container`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/container_linux/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/parity/tests.rs

### Requirement: The daemon build and the launch identity: The manifest gives the runfiles

The guest MUST build its runfiles tree from the MANIFEST.

#### Scenario: A runfile is on the share, in the checkout, or in neither
- **WHEN** a runfile is on the share, in the checkout, or in neither
- **THEN** the guest builds its runfiles tree from the MANIFEST on every host. A runfile whose target is on the Bazel
  share is a link. A runfile whose real path lies in the checkout is a staged runfile, and the tree holds a copy of it.
  The guest checks each copy by its length and its sha256. A target under neither is refused. The first request carries
  no bytes, and the guest asks for the bytes only when it has no tree of the digest.
  [@test] community/tools/vm/crates/avl-host-sys/src/runfiles/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/runfiles/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/runfiles/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/runfiles/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`a_runfile_in_the_checkout_is_staged_with_its_digest`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs

### Requirement: The daemon build and the launch identity: The daemon has its own home

The lane daemon MUST have its home in its state directory.

#### Scenario: The daemon boots
- **WHEN** the daemon boots
- **THEN** the home of the lane daemon is the directory `home` in its state directory, and its IDE root is on the guest
  disk. Each one has its own flag, so no path derives from a checkout. The boot of the verb makes both.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`the_boot_makes_the_directories_of_the_run_readable_only_by_its_account`)

### Requirement: The daemon build and the launch identity: A full guest refuses the start

A daemon start MUST check the free space of the guest.

#### Scenario: The guest has space, or too little
- **WHEN** the guest has space, or too little
- **THEN** a daemon start stages no runtime generation. In the phase `free-space`, the start first removes the retired
  roots `daemon-runtime`, `out` and `build-download` of the guest data with one `rm -rf`. An older controller wrote
  them, and nothing reads them now. A missing directory is no error, and a failed removal is a note. Then the start
  checks the free space of the guest, before the supervisor start. A guest below the floor refuses the start with
  `guest_disk_full`. The check deletes nothing.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests/starts.rs (`a_full_start_boots_polls_and_records_its_state`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests/starts.rs (`a_full_guest_disk_refuses_the_start_before_the_supervisor_start`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/space/tests.rs (`the_retired_roots_go_with_one_rm_and_a_failure_is_a_note`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/space/tests.rs (`below_the_floor_the_run_is_refused_with_the_command_that_finds_the_culprit`)

### Requirement: The daemon build and the launch identity: A start removes the old state

The daemon start MUST remove the state file of the previous daemon.

#### Scenario: A daemon starts after another one
- **WHEN** a daemon starts after another one
- **THEN** the run of the lane daemon starts in its state directory. Before the supervisor start, the daemon start makes
  that directory and the directory of the guest agent. Then it removes the state file of the previous daemon.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests/starts.rs (`a_full_start_boots_polls_and_records_its_state`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests/starts.rs (`the_start_removes_the_state_file_of_the_previous_daemon_before_the_supervisor_start`)

### Requirement: The daemon build and the launch identity: A ruled-out class has a reason

The controller MUST give the reason of each class that a run rules out.

#### Scenario: The run rules out each class
- **WHEN** the run rules out each class
- **THEN** a run that rules out each of its classes is not a run that matched no class. The controller gives the reason
  of each class, and does not tell the person to look at the selector.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
