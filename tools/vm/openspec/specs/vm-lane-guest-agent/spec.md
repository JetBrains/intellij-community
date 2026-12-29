---
name: vm-lane-guest-agent
description: Requirements for the guest agent and the control channel of the lane daemon — the replies, the relay, the self-check of a guest, the refusals, the run supervisor, and the launch and the end of a lane IDE.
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
  - community/tools/vm/crates/avl-guest/src/ide.rs
  - community/tools/vm/crates/avl-guest/src/ide/prepare.rs
  - community/tools/vm/crates/avl-guest/src/ide/launch.rs
  - community/tools/vm/crates/avl-guest/src/ide/gc.rs
  - community/tools/vm/crates/avl-guest/src/ide/reap.rs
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
  - community/tools/vm/crates/avl-guest/src/supervisor/thread_dump.rs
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
  - community/tools/vm/crates/avl-vm/src/console.rs
  - community/tools/vm/crates/avl-vm/src/console/**
  - community/tools/vm/crates/avl-wire/src/progress.rs
  - community/tools/vm/crates/avl-guest/src/lane/performance.rs
  - community/tools/vm/crates/avl-guest/src/lane/run_result.rs
  - community/tools/vm/crates/avl-vm/src/daemon/performance.rs
  - community/tools/vm/crates/avl-vm/src/daemon/results.rs
  - community/tools/vm/crates/avl-vm/src/report.rs
  - community/tools/vm/crates/avl-vm/src/report/time.rs
  - community/tools/vm/crates/avl-vm/src/worker/hypervisor.rs
  - community/tools/vm/crates/avl-guest/src/runfiles.rs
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

# vm-lane-guest-agent

Status: Accepted
Date: 2026-12-29

## Purpose

The controller installs a guest agent into each worker. The agent checks the guest, relays the requests of the
controller, supervises the runs, and prepares and launches the lane IDE. The controller and the agent share one
declaration of their contract. [Daemon build](../vm-lane-daemon-build/spec.md#the-daemon-build-and-the-launch-identity)
states what the controller builds.

## Requirements

### Requirement: Supervision and evidence: A record is read strictly

The controller MUST refuse a record with an unknown name or a field of the wrong type.

#### Scenario: A field is absent, null, unknown or wrong
- **WHEN** a field is absent, null, unknown or wrong
- **THEN** on the daemon control channel, a field that is absent is absent, and is not null. The controller tells the
  two apart. The controller refuses an explicit null on that channel.
- **AND** the controller refuses a record with an unknown name, or a declared field of the wrong type. It does not read
  such a record as an absent value. An unknown field is kept, because a new field is how the daemon grows.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs

### Requirement: Supervision and evidence: A broken state file ends the wait

The controller MUST stop its wait for a state file that it cannot read.

#### Scenario: The file is absent, or does not read
- **WHEN** the file is absent, or does not read
- **THEN** a state file that the daemon did not write yet, and a state file that the controller cannot read, are
  different results. The controller continues to wait for the first result. The controller stops for the second result,
  and gives the name of the failure. The controller must not use the full boot period before it reports the second
  result.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs

### Requirement: Supervision and evidence: The boot poll reads its own run

The boot poll MUST accept only a state file with the pid of its run.

#### Scenario: The file has another pid
- **WHEN** the file has another pid
- **THEN** the boot poll accepts only a state file that names the pid of its run. The supervisor gives that pid. The
  poll continues while the run has no pid or the file names another pid. A boot period that ends on a file of another
  pid refuses with `daemon_state_file_foreign`. The refusal gives both pids.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests/starts.rs (`the_boot_poll_reads_only_the_state_file_of_the_process_of_its_run`)

### Requirement: Supervision and evidence: A failed start cancels its run

A daemon start that fails MUST cancel the run that it started.

#### Scenario: The start fails before or after the state file
- **WHEN** the start fails before or after the state file
- **THEN** a daemon start that fails after the supervisor started its run cancels that run. A start that read the state
  file keeps the daemon record, so `daemon log` still works.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs

### Requirement: Supervision and evidence: A relay reaches the daemon

The controller MUST NOT connect to the network address of the guest.

#### Scenario: The controller sends one or several requests
- **WHEN** the controller sends one or several requests
- **THEN** the controller reaches the daemon through the hypervisor exec channel and the `relay` verb of the guest
  agent. On Apple `container` it uses a published socket instead. It never connects to the network address of the guest.
- **AND** the daemon answers each request of one connection, and the controller sends its next request on the connection
  that is idle. So a warm run pays one relay, and not one for each request.
- **AND** the `relay` verb bridges its standard input and output to one port on the loopback address of the guest
  [@test] community/tools/vm/crates/avl-vm/src/daemon/http/connector/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/proc/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`one_connection_carries_every_request_until_the_client_closes_it`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/http/connector/tests.rs (`two_requests_to_one_worker_reuse_one_relay`)
  [@test] community/tools/vm/crates/avl-guest/src/relay/tests.rs

### Requirement: Supervision and evidence: A health poll says its reason

The refusal of a health poll MUST give the reason of the last probe.

#### Scenario: The daemon does not answer in time
- **WHEN** the daemon does not answer in time
- **THEN** the health poll waits `AIR_VM_DAEMON_HEALTH_TIMEOUT`. Its refusal gives the reason of the last probe.
- **AND** a health poll whose relay never opened names the worker, the loopback port and `daemon log`
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/http/tests.rs

### Requirement: Supervision and evidence: A boot installs the agent first

The controller MUST install the guest agent before the self-check.

#### Scenario: A Docker worker boots
- **WHEN** a Docker worker boots
- **THEN** the controller installs the guest agent into a Docker worker on each boot. That install comes before the
  self-check. The agent goes into the state directory of the worker, and the controller makes that directory before the
  install.
- **AND** the boot of a Docker worker is the agent install, the self-check and the parity layout. The image installs the
  packages and the Node, and its entrypoint starts the display. So the boot runs no provisioning verb and no Node verb.
  The controller starts the self-check after the agent install, and it runs the self-check as root. A self-check which
  refuses the guest stops the boot of that worker.
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/storage/tests.rs

### Requirement: Supervision and evidence: A Linux boot has a self-check

The controller MUST require a self-check for each Linux boot.

#### Scenario: A check passes or refuses
- **WHEN** a check passes or refuses
- **THEN** the controller requires a self-check for each Linux boot. It refuses a boot which has no self-check as
  `linux_validation_unset`, and it touches no guest before that refusal.
- **AND** the self-check of a Linux worker is a verb of the guest agent. The verb answers the one status for a refusal.
  The class of the failure is the code and the message of that refusal.
- **AND** the self-check gives a separate code for each check which refuses. A display which does not answer, an absent
  window manager, and a stale window manager property are three of these codes. A C library which is not glibc is one
  more. The self-check has no Node check, because the image tag pins the Node of the image. It has no sweep of the
  shared objects, because the boot of a worker does not know the distribution of a run.
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/storage/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs

### Requirement: Supervision and evidence: The boot proves the libraries

The boot of the lane daemon on Linux MUST refuse a missing library of the distribution.

#### Scenario: A library is missing
- **WHEN** a library is missing
- **THEN** the lane daemon on a Linux guest proves the shared objects of its distribution at its boot. It runs `ldd`
  over each shared object below the distribution home. A library which the guest does not have refuses the boot with
  `linux_shared_object_unresolved`, and the refusal names the object and the library. A lane daemon on a macOS guest
  runs no `ldd`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/channel/tests.rs (`the_boot_on_a_linux_guest_refuses_a_distribution_whose_library_is_missing`)
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs (`the_sweep_refuses_a_shared_object_whose_library_the_guest_does_not_have`)
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs (`a_distribution_that_is_a_link_is_swept_through_the_link`)

### Requirement: Supervision and evidence: The check waits for the window manager

The self-check MUST wait up to one minute for a window manager.

#### Scenario: The window manager is late, absent or stale
- **WHEN** the window manager is late, absent or stale
- **THEN** the self-check waits for a window manager on the display. It probes once a second, for one minute. A window
  manager which registers in that time does not stop the boot. The report of the self-check gives the number of the try
  which found it. The self-check does not wait for a stale window manager property. It refuses that property at the
  first try.
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs

### Requirement: Supervision and evidence: A verb refuses a wrong argument

A verb MUST refuse a wrong argument before it touches the guest.

#### Scenario: An argument is wrong
- **WHEN** an argument is wrong
- **THEN** a verb of the guest agent refuses an argument which it cannot act on. That refusal is a usage refusal, and
  the verb touches no guest before it. For the self-check, a display of the wrong shape, a second argument and a
  trailing package list are such arguments. The retired runtime root is a second argument.
  [@test] community/tools/vm/crates/avl-guest/src/linux/validate/tests.rs

### Requirement: Supervision and evidence: A pull checks its bytes

A pull MUST refuse bytes that the agent did not name.

#### Scenario: The bytes arrive whole, or changed
- **WHEN** the bytes arrive whole, or changed
- **THEN** a pull copies one guest file to the host. On a Tart worker and on a Docker worker, the `read-file` verb of
  the guest agent writes the file unchanged. Then the verb names the size and the SHA-256 of the bytes. When the bytes
  that arrived are not the bytes that the agent named, the controller refuses the pull with `pull_digest_mismatch` and
  publishes nothing. On a Parallels worker, the guest sends the file in base64.
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/pull/tests.rs (`pull_refuses_bytes_the_receipt_does_not_name`)
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/pull/tests.rs (`a_pull_moves_raw_bytes_on_tart_docker_and_container_linux_and_base64_on_parallels`)
  [@test] community/tools/vm/crates/avl-guest/src/read_file/tests.rs

### Requirement: Supervision and evidence: An agent belongs to its checkout

A controller MUST install its agent again when another checkout installed it.

#### Scenario: Two checkouts use one worker
- **WHEN** two checkouts use one worker
- **THEN** the record of an installed guest agent names the checkout which installed it. A controller of a different
  checkout, and a controller which cannot resolve its own checkout, both refuse that record and install the agent again.
  The workers are shared between the checkouts of one host, and a record of another checkout names a build which this
  controller must not run. A controller which refuses the record of a different checkout also names the two checkouts. A
  record which the controller cannot read is no record, and the controller installs the agent again.
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/agent/tests.rs

### Requirement: Supervision and evidence: A status row has every field

Every field of a `status` row MUST be present.

#### Scenario: A question does not apply, or the check refused
- **WHEN** a question does not apply, or the check refused
- **THEN** a `status` row is an answer the controller gives to a caller, and not a record of the daemon control channel.
  Every field of the row is present. A verdict on the row is true, false or null. Null says that nothing asked the
  question, and false says that the check ran and refused.
- **AND** the controller answers one row for each worker of the pool. A question which does not apply to a guest is null
  on that row. A Linux guest has no TCC databases, no login session and no SSH host key, and it has no provenance
  receipt. These fields are then null on a Linux row: `provenanceReady`, `tccClean`, `tccError`, `consoleLogin`,
  `sshHostKeyFingerprint`, `sshHostKeyReady` and `sshHostKeyUnique`. The `--text` form of the row shows some of these
  fields, and it prints `n/a` for each one which it shows.
- **AND** each verdict which can carry a reason has an error field beside it on the same row. `parityReady` is such a
  verdict, and `parityError` gives the refusal code. A worker which the controller provisioned for a different Bazel
  output root reports `parityReady` false with `guest_init_stale`. The next run provisions that worker again. A worker
  which a different checkout provisioned is ready, because the layout names no checkout. The controller resolves the
  host paths of the pool one time. A host path which it cannot resolve is `hostPathsError` of the answer, and not a
  refusal on each row. Every `parityReady` of that pool is then null, and `parityError` gives only a code of the guest.
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/status/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/parity/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/tests.rs

### Requirement: Supervision and evidence: A phase report hides values

The report of a guest call MUST hold no element with a value.

#### Scenario: A phase reports its most expensive call
- **WHEN** a phase reports its most expensive call
- **THEN** a phase reports its most expensive guest call. That report holds no element which carries a value, because a
  guest command line can hold a secret.
  [@test] community/tools/vm/crates/avl-base/src/phase/tests.rs

### Requirement: Supervision and evidence: A refusal hides the output

A refusal of a guest command MUST hold no output of the guest process.

#### Scenario: The command fails, or the agent refuses
- **WHEN** the command fails, or the agent refuses
- **THEN** a refusal of a guest command names the command, and it holds no output of the guest process. A guest process
  can print the authentication token of a launch. The refusal reaches a JSON envelope, and an agent reads that envelope
  and can log it. A bullet below names each line shape which is an exception.
- **AND** a refusal names the arguments of the failed command. It holds no element which carries a value. The rendered
  list of arguments has a byte bound.
- **AND** the guest agent answers a structured refusal, and that refusal travels to the caller in full. That refusal is
  text which the agent declares, and not the output of another program.
- **AND** each verb of the guest agent answers a structured refusal. An agent which answers a bare line for such a verb
  is older than this controller. A refusal which names exit code 64 gives that diagnosis.
- **AND** the guest agent leaves with a closed set of exit statuses. A verb which fails inside the agent answers the one
  status for a refusal. The class of the failure is the code and the message of the refusal, and never a status of its
  own. The controller names each status of that set.
- **AND** the controller quotes an unstructured line only when a prefix of that line names the program which wrote it. A
  usage line of the guest agent is such a line, and a complaint of `sudo` is another. Each program writes such a line
  about itself, and before the work of the command starts. The controller quotes the first line alone, and it holds that
  line inside a byte bound.
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/supervisor/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/supervisor/tests.rs

### Requirement: Supervision and evidence: A warm builds without a worker

The controller MUST be able to warm the host build without a worker.

#### Scenario: The user warms the build, then starts a daemon
- **WHEN** the user warms the build, then starts a daemon
- **THEN** the controller warms the host build of the lane without a worker. A warm reports the configuration which it
  warmed.
- **AND** a warm and a daemon start prepare the build with the same options. One of them then cannot discard the
  analysis of the other.
- **AND** the host build of the lane also builds the guest agent, for the guest which that lane runs on. One invocation
  builds both. The agent which the controller installs is then an agent of this checkout. A lease-only operation
  installs the agent and builds nothing.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/bazel/tests.rs

### Requirement: Supervision and evidence: A run has one aggregate

One run identity MUST hold one aggregate.

#### Scenario: A run writes a second aggregate, or a flake run ends
- **WHEN** a run writes a second aggregate, or a flake run ends
- **THEN** one run identity holds one aggregate. The controller refuses a second aggregate for one run identity, and it
  keeps the first one.
- **AND** a flake run writes its summary to a file beside the aggregate of a sharded run. The duration baseline does not
  read that file.
  [@test] community/tools/vm/crates/avl-report/src/aggregate/persist/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/flake/command/tests.rs

### Requirement: Supervision and evidence: One declaration names the contract

The controller and the agent MUST name each field and verb from one declaration.

#### Scenario: The agent tells its contract
- **WHEN** the agent tells its contract
- **THEN** the host controller and the guest run supervisor name every field of the supervisor replies once each. The
  two ends share that one declaration. The guest binary tells its schema version, its phases, its outcomes and its
  run-id pattern when a caller asks for its contract. A test holds each of those names against its declared spelling.
- **AND** the guest agent and the controller name every verb of the agent from one declaration. A test holds each name
  against the spelling the installed agents already send.
  [@test] community/tools/vm/crates/avl-wire/src/supervisor/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/verb/tests.rs

### Requirement: Supervision and evidence: The daemon launches the IDE itself

The lane daemon MUST prepare and launch the lane IDE in its own process.

#### Scenario: A document is right, or wrong
- **WHEN** a document is right, or wrong
- **THEN** the lane daemon prepares and launches the lane IDE in its own process. The guest agent has no verb that reads
  a context document or a launch document. Neither document holds a secret.
- **AND** a preparation and a launch check their documents before they change a file, so the lane daemon gets these
  checks too. A preparation refuses a context document that it cannot act on, and a launch refuses such a launch
  document.
  [@test] community/tools/vm/crates/avl-guest/src/cli/tests.rs (`the_ide_verbs_check_their_flags`)
  [@test] community/tools/vm/crates/avl-wire/src/ide/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/ide/prepare/tests.rs (`a_context_document_that_the_preparation_cannot_act_on_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs (`a_launch_document_that_names_a_data_directory_is_refused`)

### Requirement: Supervision and evidence: A preparation makes the context

A preparation MUST make the directories of the context with the mode 0700.

#### Scenario: The daemon prepares the IDE
- **WHEN** the daemon prepares the IDE
- **THEN** a preparation lays out the context: the data directories, the project, the disabled plugins, and the `home`
  and `bin` directories. Each directory has mode 0700.
  [@test] community/tools/vm/crates/avl-guest/src/ide/prepare/tests.rs

### Requirement: Supervision and evidence: The IDE has a closed environment

The lane IDE MUST run in a closed environment from its context.

#### Scenario: The agent has other variables, or no UTF-8 locale
- **WHEN** the agent has other variables, or no UTF-8 locale
- **THEN** the lane IDE runs in a closed environment from its context. `HOME` is the `home` directory of the context,
  and `PATH` starts with its `bin` directory.
- **AND** Beside those two, the environment of the lane IDE holds the fixed constants of the supervisor and an allowlist
  of the agent's own environment. No other variable of the agent reaches the IDE.
- **AND** the lane IDE always runs under a UTF-8 locale. A UTF-8 locale of the agent's own environment stays as it is.
  When the agent has no locale, or one that is not UTF-8, the IDE gets `LC_ALL=C.UTF-8`.
- **AND** the run spec of the IDE records the environment policy and its context directory. It holds no variable value.
  A run spec without a policy inherits the environment of the agent, as the daemon run does.
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/supervisor/tests.rs

### Requirement: Supervision and evidence: The launch has fixed arguments

The IDE arguments MUST be the JVM, the argument file and the project directory.

#### Scenario: The daemon launches the IDE
- **WHEN** the daemon launches the IDE
- **THEN** the IDE argv is the JVM, the argument file of the context, and the project directory. The launch record of
  the context holds no property value.
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs

### Requirement: Supervision and evidence: The agent owns the data directories

A document that sets a data directory of the IDE MUST be refused.

#### Scenario: A launch document or a flags file sets one
- **WHEN** a launch document or a flags file sets one
- **THEN** the agent owns the data directories of the IDE. A launch document or a flags file that sets one of their
  paths is refused.
  [@test] community/tools/vm/crates/avl-wire/src/ide/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs (`a_launch_document_that_names_a_data_directory_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs (`a_flag_that_states_a_data_path_is_refused`)

### Requirement: Supervision and evidence: A launch needs its display

A launch on Linux without a `DISPLAY` MUST be refused.

#### Scenario: The display is missing, or the IDE runs
- **WHEN** the display is missing, or the IDE runs
- **THEN** a launch on a Linux guest refuses `ide_display_missing` when the agent's own environment has no `DISPLAY`. A
  preparation or a launch for a context whose IDE runs refuses `ide_running`.
  [@test] community/tools/vm/crates/avl-guest/src/ide/prepare/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs

### Requirement: Supervision and evidence: A launch kills its own helpers

A launch MUST kill only the JCEF helpers that name its context.

#### Scenario: Helpers of several contexts run
- **WHEN** helpers of several contexts run
- **THEN** a launch kills the JCEF helpers that name its context, and no other process
  [@test] community/tools/vm/crates/avl-guest/src/ide/reap/tests.rs

### Requirement: Supervision and evidence: A long poll reads the lifecycle

The bridge client MUST read the lifecycle state through the long poll.

#### Scenario: The state changes, or has another schema
- **WHEN** the state changes, or has another schema
- **THEN** the bridge client reads the lifecycle state of the lane IDE through the long poll of the bridge. Each poll
  names the sequence number of the last state that it read. A poll without a number gets the current state at once. The
  client asks for a wait of 30 s or less.
- **AND** the client reads a lifecycle state of schema 2 only, and it refuses an unknown field. The state names the
  digest of the loaded bridge plugin and the digest of the vocabulary.
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_reader_without_the_current_seq_gets_the_current_snapshot_at_once`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_current_reader_waits_for_the_next_snapshot`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_wait_ends_with_the_current_snapshot_and_the_client_cuts_it_to_the_cap`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`the_snapshot_of_the_ide_fixture_is_the_golden`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_snapshot_outside_the_contract_is_refused`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`the_bridge_plugin_and_the_vocabulary_digest_reach_the_reader`)

### Requirement: Supervision and evidence: A phase holds for its dwell

A wait for a phase MUST end only when the IDE stays in it for the dwell.

#### Scenario: The sequence has a gap, or the IDE restarts
- **WHEN** the sequence has a gap, or the IDE restarts
- **THEN** a wait for a phase ends when the IDE stays in that phase for the dwell. A gap of two or more in the sequence
  number starts the dwell again. A new process id and a failed poll also start it again.
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`the_dwell_starts_again_after_each_sign_of_a_missed_state`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_wait_reaches_the_phase_after_the_dwell`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_gap_in_the_sequence_starts_the_dwell_again`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_restarted_ide_starts_the_dwell_again`)

### Requirement: Supervision and evidence: A wait retries a transient failure

A wait MUST retry a transient failure until its deadline.

#### Scenario: A connect fails, the token is wrong, or the IDE quits
- **WHEN** a connect fails, the token is wrong, or the IDE quits
- **THEN** a wait retries a refused connect, a passed poll deadline and a bridge that unloads until its own deadline. A
  refused token ends the wait at once. An answer outside the contract, another launch and a quitting IDE also end it.
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_transient_failure_is_retried_within_the_deadline`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_refused_token_ends_the_wait_at_once`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`an_answer_outside_the_contract_ends_a_wait`)
  [@test] community/tools/vm/crates/avl-bridge/src/lifecycle/tests.rs (`a_quitting_ide_and_another_launch_refuse_the_wait`)

### Requirement: Supervision and evidence: An ended run leaves no process

The supervisor MUST kill the processes that stay in the group of its child.

#### Scenario: The child exits, or is canceled
- **WHEN** the child exits, or is canceled
- **THEN** when the child of a run exits, the supervisor kills the processes that stay in the process group of the
  child. The supervisor log of the run names each of them. The run then finishes with the exit of the child, and it is
  not orphaned.
- **AND** `cancel --thread-dump` writes a thread dump of the process before the signal. The dump of an IDE run goes into
  the log directory of its launch. A failed dump keeps its file.
- **AND** `ide-gc` keeps the newest log directories of each context. It always keeps the log directory of a live IDE.
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/thread_dump/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/ide/gc/tests.rs

### Requirement: Supervision and evidence: A cancel frees the slot

A cancel MUST NOT leave the run slot held.

#### Scenario: The supervisor passes its deadline
- **WHEN** the supervisor passes its deadline
- **THEN** a cancel never refuses with `cancel_timeout` and never leaves the slot held. When the supervisor does not end
  the cancel within its deadline, the agent kills the supervisor and the process group of the child. The run then
  finishes as canceled, and `ide-gc` reports the IDE as killed.
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/tests.rs (`a_cancel_past_its_deadline_kills_the_supervisor_and_the_group_and_frees_the_slot`)
  [@test] community/tools/vm/crates/avl-vm/src/lane/ide/tests.rs (`the_gc_note_names_what_the_gc_did`)

### Requirement: Supervision and evidence: A surviving group is abandoned

A process group that outlives the kill MUST be abandoned.

#### Scenario: A process does not die
- **WHEN** a process does not die
- **THEN** a process group that outlives the kill is abandoned. The run finishes as canceled with the survivors named,
  the slot is free, and `abandoned.json` in the context records the run. Only a recycle of the worker discards these
  processes.
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/tests.rs (`a_group_that_outlives_the_kill_is_abandoned_and_its_slot_freed`)

### Requirement: Supervision and evidence: An abandoned run is named

`ide-gc` MUST name each abandoned run while its group lives.

#### Scenario: The group lives, or is gone
- **WHEN** the group lives, or is gone
- **THEN** `ide-gc` names each abandoned run while its process group lives, and it removes the record of a group that is
  gone. The `status` row of the worker gives these runs in `abandonedIdeRuns`, and its text asks for a recycle.
  [@test] community/tools/vm/crates/avl-guest/src/ide/gc/tests.rs (`an_abandoned_run_is_named_while_its_group_lives`)
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/status/tests.rs (`a_guest_that_abandoned_an_ide_run_names_it_on_its_row`)

### Requirement: Supervision and evidence: A fresh preparation starts clean

A fresh preparation MUST delete the data and keep the logs.

#### Scenario: An earlier launch left its files
- **WHEN** an earlier launch left its files
- **THEN** a fresh preparation deletes the data directories, the project, the `home` and `bin` directories, the argument
  file and the launch record. It keeps the log directories and the run directories of earlier launches, and `ide-gc`
  trims them.
  [@test] community/tools/vm/crates/avl-guest/src/ide/prepare/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs

### Requirement: Supervision and evidence: A reply has its schema version

The controller MUST refuse a reply with an unknown version or phase.

#### Scenario: The agent is of another version
- **WHEN** the agent is of another version
- **THEN** the supervisor gives the schema version in each reply. The controller refuses a reply that has a version it
  does not know.
- **AND** the controller refuses a run phase it does not know, because the controller uses the phase to decide that a
  run stopped. The controller keeps an outcome it does not know, because the controller only reports the outcome.
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/supervisor/tests.rs

### Requirement: Supervision and evidence: A failure record keeps its bytes

A failure record MUST keep its bytes when the controller publishes it again.

#### Scenario: The journal is new or old
- **WHEN** the journal is new or old
- **THEN** a record of a failed test or container carries the kind, the message and the detail of the failure. The
  record keeps its bytes when the controller publishes it again. An `error` text of an older journal is no field of the
  record, so the controller reads that record with no failure.
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`a_failure_record_carries_the_typed_failure_and_no_error_text`)
