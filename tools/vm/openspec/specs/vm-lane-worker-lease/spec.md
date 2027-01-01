---
name: vm-lane-worker-lease
description: Requirements for the lease of a worker and for the warm daemon on it — the acquisition, the release, the idle stop, the restarts of the daemon and of the lane IDE, and the repair of the pool.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/supervisor.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/launch.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/state.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/identity.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/supervise.rs
  - community/tools/vm/crates/avl-guest/src/ide.rs
  - community/tools/vm/crates/avl-guest/src/ide/prepare.rs
  - community/tools/vm/crates/avl-guest/src/ide/launch.rs
  - community/tools/vm/crates/avl-guest/src/ide/gc.rs
  - community/tools/vm/crates/avl-guest/src/ide/reap.rs
  - community/tools/vm/crates/avl-guest/src/supervisor/thread_dump.rs
  - community/tools/vm/crates/avl-base/src/report.rs
  - community/tools/vm/crates/avl-base/src/plain.rs
  - community/tools/vm/crates/avl-vm/src/console.rs
  - community/tools/vm/crates/avl-vm/src/console/**
  - community/tools/vm/crates/avl-base/src/history.rs
  - community/tools/vm/crates/avl-base/src/journal.rs
  - community/tools/vm/crates/avl-base/src/config.rs
  - community/tools/vm/crates/avl-base/src/phase.rs
  - community/tools/vm/crates/avl-host-sys/src/proc.rs
  - community/tools/vm/crates/avl-host-sys/src/proc/stream.rs
  - community/tools/vm/crates/avl-base/src/fs.rs
  - community/tools/vm/crates/avl-host-sys/src/fs.rs
  - community/tools/vm/crates/avl-base/src/lib.rs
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
  - community/tools/vm/crates/avl-base/src/format.rs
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

# vm-lane-worker-lease

Status: Accepted
Date: 2026-12-29

## Purpose

A run leases a worker, and a release keeps the warm daemon and its IDE for the next run. The controller restarts the daemon and the
lane IDE only when an input of them changed. A recycle repairs a worker.
[Daemon build](../vm-lane-daemon-build/spec.md#the-daemon-build-and-the-launch-identity) states the identities of the
inputs.

## Requirements

### Requirement: The worker lease and the warm daemon: A release keeps the daemon

A release of a lease MUST keep the warm daemon of the worker.

#### Scenario: The daemon holds the run slot
- **WHEN** the daemon holds the run slot
- **THEN** a release of a worker lease keeps the warm daemon of that worker. The daemon holds the run slot of the
  supervisor for the whole life of the daemon. A release that read only that slot could never give back a worker that
  has a warm daemon.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs

### Requirement: The worker lease and the warm daemon: A release keeps the IDE of the last product

A release MUST keep each live IDE of the product of the last iteration. It MUST stop each other lane IDE.

#### Scenario: The next run has the same product
- **WHEN** a run ends, its lease goes back, and the next run has the same product
- **THEN** the next run takes the live IDE. The lane daemon resets the state of that IDE before the first scenario.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests/release.rs (`a_release_keeps_the_ide_of_the_product_of_the_last_iteration`)

#### Scenario: No daemon record names a product
- **WHEN** the worker has no daemon record, or the record names no product
- **THEN** the release stops every lane IDE of the worker
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests/release.rs (`a_release_succeeds_while_a_warm_daemon_holds_the_slot`)

### Requirement: The worker lease and the warm daemon: An idle worker has a deadline

A release on Apple `container` MUST write an idle deadline.

#### Scenario: The grace is set, `off` or `0`
- **WHEN** the grace is set, `off` or `0`
- **THEN** on the Apple `container` engine, a release keeps the warm daemon until the idle deadline only. The release
  writes the deadline record and starts a detached `pool idle-stop` process, and the reply names `idleStopAt`.
  `AIR_VM_IDLE_STOP` sets the grace, 3600 s by default. `off` writes nothing, and `0` stops the worker inside the
  release.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-base/src/config/tests.rs

### Requirement: The worker lease and the warm daemon: An idle stop keeps a leased worker

The idle stop MUST stop only a running worker that no lease holds.

#### Scenario: The deadline ends
- **WHEN** the deadline ends
- **THEN** at the deadline the idle stop stops a running worker that no lease holds. It keeps a leased worker, and a
  worker whose record is gone or names another nonce. It never starts a server that is down.
- **AND** the detached `pool idle-stop` process runs in the directory of its worker, and never in the directory of the
  release. So it holds no checkout and no lease slot for the grace.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/docker/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/proc/tests.rs

### Requirement: The worker lease and the warm daemon: A release ends the overdue workers

A release MUST stop each other worker whose deadline passed.

#### Scenario: Another worker is overdue, leased or busy
- **WHEN** another worker is overdue, leased or busy
- **THEN** a release also stops each other worker whose record passed its deadline more than one poll (30 s) ago. No
  process waits for that record. It keeps a worker whose record passed its deadline by less, and a leased worker. It
  also keeps a worker whose lifecycle lock another operation holds, and a worker without a record. A failure is a note,
  and the release still succeeds.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/docker/tests.rs

### Requirement: The worker lease and the warm daemon: A warm worker comes first

An acquisition MUST prefer a running worker whose daemon serves the build.

#### Scenario: The pool has workers of each state
- **WHEN** the pool has workers of each state
- **THEN** an acquisition ranks the free slots. The first choice is a running slot whose daemon serves the build that
  asks. Then come a running slot, a stopped slot and an absent slot. Within one class the pool order stays, and a slot
  without a running state keeps its place. The probes start nothing. The holder recovery comes first. The reply names
  the class in `slotReason`.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/set/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs

### Requirement: The worker lease and the warm daemon: A busy worker is skipped

An acquisition MUST skip a busy worker and lease a free one.

#### Scenario: A worker is busy, or can hold a lease of the holder
- **WHEN** a worker is busy, or can hold a lease of the holder
- **THEN** an acquisition skips a busy worker and leases a free one. Another operation, such as a start, holds the
  lifecycle lock of a busy worker. A busy worker that may hold a lease of the holder refuses the acquisition as
  `worker_busy`, so the holder gets no second worker. A lease that the controller cannot read counts as such a lease. A
  busy worker can stop the placement of the lease, or of the full set of `--exact`. Then the refusal is `worker_busy`.
  Without a busy worker it is `pool_exhausted`. Both exit 75.
- **AND** a holder recovery refuses `worker_busy` while a live run of the holder is on the worker. A stale marker does
  not stop the recovery.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/set/tests.rs

### Requirement: The worker lease and the warm daemon: A new holder ends the deadline

An acquisition and a start MUST remove the deadline record.

#### Scenario: A worker waits for its idle stop
- **WHEN** a worker waits for its idle stop
- **THEN** a lease acquisition and a start remove the deadline record, so the worker keeps running for its new holder
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/docker/tests.rs

### Requirement: The worker lease and the warm daemon: The memory gives the pool size

The default pool size on Apple `container` MUST follow the memory of the host.

#### Scenario: The host has memory, or a variable names the size
- **WHEN** the host has memory, or a variable names the size
- **THEN** on the Apple `container` engine the default pool size follows the host memory. The workers get at most a
  quarter of it, from 2 to 16 slots. `AIR_VM_MAX_WORKERS` and `AIR_VM_WORKERS` win, and every other engine and backend
  keeps 2 slots. `status` names the size and its reason.
  [@test] community/tools/vm/crates/avl-base/src/config/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/host/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/status/tests.rs

### Requirement: The worker lease and the warm daemon: The builder stops

The builder VM MUST stop after each image build.

#### Scenario: The engine is Apple `container`, or Docker
- **WHEN** the engine is Apple `container`, or Docker
- **THEN** on the Apple `container` engine the builder VM stops after each image build. The Docker dialect has no
  builder to stop.
  [@test] community/tools/vm/crates/avl-vm/src/worker/container/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/tests.rs

### Requirement: The worker lease and the warm daemon: A running iteration keeps the lease

A release MUST be refused while an iteration runs.

#### Scenario: The slot is free, idle or in use
- **WHEN** the slot is free, idle or in use
- **THEN** a release succeeds when the run slot is free. A release also succeeds when the slot holds the idle daemon of
  this controller.
- **AND** a release is refused when an iteration is in flight. The refusal gives the name of that run. The lease stays
  in place, and the holder keeps the receipt for it.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/supervisor/tests.rs

### Requirement: The worker lease and the warm daemon: A run marks its worker

A run MUST write a marker with its run, its lease and its process.

#### Scenario: The run starts and ends
- **WHEN** the run starts and ends
- **THEN** a run takes the lifecycle lock of its worker twice: when it writes its run marker and when it removes it. The
  marker names the run, the lease and the process.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/run_marker/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/leased/tests.rs

### Requirement: The worker lease and the warm daemon: A live run blocks a change

A live run of another process MUST block each command that changes its worker.

#### Scenario: Another command changes the worker
- **WHEN** another command changes the worker
- **THEN** a live run of another process blocks the commands that change its worker. `lease release`, `pool start`,
  `pool stop`, `exec`, `peekaboo` and the `daemon` verbs `start`, `restart` and `stop` then refuse `lease_busy`. The
  refusal names the run.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/exec/tests.rs

### Requirement: The worker lease and the warm daemon: A dead marker goes

The next operation MUST remove the marker of a dead process.

#### Scenario: The process of a run died
- **WHEN** the process of a run died
- **THEN** a marker of a dead process is stale. The next operation under the lock removes it, and a note says so. The
  guest check of the release still decides about an iteration that the dead process left.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/run_marker/tests.rs

### Requirement: The worker lease and the warm daemon: A read works during a run

The reading commands MUST answer during a run.

#### Scenario: A run is live
- **WHEN** a run is live
- **THEN** `lease show`, `daemon status`, `daemon log`, `ls` and `pull` answer during a run. `lease show` with the
  receipt names the run.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/ls/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/observe/pull/tests.rs

### Requirement: The worker lease and the warm daemon: A silent daemon refuses the release

A daemon that does not answer MUST refuse the release.

#### Scenario: The daemon does not answer
- **WHEN** the daemon does not answer
- **THEN** a daemon that does not answer is not a parked daemon. The controller refuses the release for such a daemon.
  The refusal gives the name of the daemon record that the controller compared, and the name of the command that retires
  that daemon.
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/supervisor/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/slot/tests.rs

### Requirement: The worker lease and the warm daemon: An unrecorded daemon is found

`daemon stop` MUST ask the supervisor for the run when no record exists.

#### Scenario: The slot holds a daemon run, or another run
- **WHEN** the slot holds a daemon run, or another run
- **THEN** `daemon stop` without a daemon record asks the supervisor which run holds the slot. It cancels a daemon run,
  and it refuses any other run. A daemon start does the same.
- **AND** a release that finds a daemon run that no record names refuses. The refusal gives the name of `daemon stop`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs
  [@test] community/tools/vm/crates/avl-host-sys/src/guest/supervisor/tests.rs

### Requirement: The worker lease and the warm daemon: A failed stop keeps the record

`daemon stop` MUST keep the daemon record when its cancel fails.

#### Scenario: The run still holds the slot
- **WHEN** the run still holds the slot
- **THEN** `daemon stop` keeps the daemon record when the cancel fails and the recorded run still holds the slot. It
  refuses `daemon_retire_failed`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs

### Requirement: The worker lease and the warm daemon: A stopped worker gets no command

`daemon stop` of a stopped worker MUST send no guest command.

#### Scenario: The worker runs nothing
- **WHEN** the worker runs nothing
- **THEN** `daemon stop` of a worker that runs nothing sends no guest command. It forgets the daemon record and answers
  `stopped`, or `no daemon to stop` without a record.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests/daemon.rs (`a_daemon_stop_of_a_stopped_worker_forgets_the_record_and_sends_no_guest_command`)

### Requirement: The worker lease and the warm daemon: A stop needs no Tart gate

A guest command line MUST resolve the Tart executable itself.

#### Scenario: The user stops the daemon or reads its log
- **WHEN** the user stops the daemon or reads its log
- **THEN** a guest command line resolves the Tart executable itself. So `daemon stop` and `daemon log` reach the guest
  without the Tart gate.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/tart/pin_tests.rs

### Requirement: The worker lease and the warm daemon: A gone VM skips the check

A release of a worker without its VM MUST skip the guest check.

#### Scenario: Tart no longer lists the VM
- **WHEN** Tart no longer lists the VM
- **THEN** a release of a worker whose VM Tart no longer lists skips the guest check. A stop or a start ends its stale
  run process.
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/tests.rs

### Requirement: The worker lease and the warm daemon: The IDE has its own slot

A cancel of the daemon run MUST NOT stop the lane IDE.

#### Scenario: The daemon is canceled
- **WHEN** the daemon is canceled
- **THEN** a lane IDE is a supervisor run in the slot of its own context. A cancel of the daemon run does not stop it.
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs

### Requirement: The worker lease and the warm daemon: A supervisor starts from its image

The daemon MUST spawn a supervisor from its own image on Linux.

#### Scenario: An install replaces the binary
- **WHEN** an install replaces the binary
- **THEN** the lane daemon spawns the supervisor of a lane IDE from its own image, `/proc/self/exe` on Linux. An install
  of the guest agent renames a new binary onto the agent path while a lane daemon runs. The path of the running binary
  then names no file, and the image still starts. A macOS guest has no `/proc`. There the daemon spawns the binary at
  the path, which a rename makes the new build.
  [@test] community/tools/vm/crates/avl-guest/src/supervisor/tests.rs (`a_supervisor_is_spawned_from_the_image_of_this_process_on_linux`)

### Requirement: The worker lease and the warm daemon: A reinstalled agent restarts the daemon

A run MUST restart the daemon when its guest agent was reinstalled.

#### Scenario: Another checkout installed its agent
- **WHEN** another checkout installed its agent
- **THEN** a run restarts a healthy lane daemon before the run when the guest agent was reinstalled under it. An install
  by another checkout does that, such as the release of a lease there. The start of a daemon records the digest of the
  agent that it installed. A run of the lane daemon asks the guest which agent it holds now. Another digest restarts the
  daemon, and the start installs the agent of the checkout of the run. The restart keeps the lane IDE. A note of the run
  stream names both digests, and the decision says `restart`. A record without the digest decides nothing.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/decisions.rs (`a_lane_daemon_whose_guest_agent_was_reinstalled_restarts`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/decisions.rs (`the_run_asks_the_guest_for_its_agent_only_for_a_lane_daemon_with_a_recorded_agent`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests/starts.rs (`a_full_start_boots_polls_and_records_its_state`)

### Requirement: The worker lease and the warm daemon: A new agent gives a fresh IDE

A run MUST restart the daemon and the IDE when the build made another agent.

#### Scenario: The build made another agent
- **WHEN** the build made another agent
- **THEN** a run restarts a healthy lane daemon when the build made another guest agent than its start. The restart
  stops the lane IDE, so the new daemon makes a fresh context and writes its files. The reason is
  `the guest agent of the build changed`, and a note of the run stream names both digests. A restart for another launch
  digest also stops the lane IDE then.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/decisions.rs (`a_lane_daemon_whose_build_made_another_guest_agent_restarts_with_a_fresh_ide`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/decisions.rs (`the_run_reads_the_agent_of_the_build_only_for_a_lane_daemon_with_a_recorded_agent`)

### Requirement: The worker lease and the warm daemon: The same agent keeps the daemon

A daemon with the agent of the build MUST serve the run as it is.

#### Scenario: The agent is the same, or cannot be read
- **WHEN** the agent is the same, or cannot be read
- **THEN** a lane daemon whose build made the agent of its start serves the run as it is. So does one whose built agent
  the run cannot read.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/decisions.rs (`a_lane_daemon_whose_build_made_the_agent_of_its_start_is_reused`)

### Requirement: The worker lease and the warm daemon: A new launch keeps the IDE

A restart for another launch digest MUST keep each live IDE of the same product.

#### Scenario: A flag changed
- **WHEN** a flag changed
- **THEN** a daemon restart for another launch digest keeps each live lane IDE of the same product. Its reason is
  `the launch of the daemon changed`. The decision about the IDE and the timing line say `keep`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/ide/gc/tests.rs

### Requirement: The worker lease and the warm daemon: A missing IDE is launched

A run on a daemon without an IDE MUST launch the IDE again.

#### Scenario: The IDE exited
- **WHEN** the IDE of a healthy daemon exited
- **THEN** a run on a healthy daemon that holds no running lane IDE launches the IDE again. The decision and the timing line say `relaunch`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs

### Requirement: The worker lease and the warm daemon: A push sends the missing files

The push MUST upload only the files that the guest does not hold.

#### Scenario: A plugin or a lane input changes
- **WHEN** a plugin or a lane input changes
- **THEN** the push offers the context plugin files and the lane inputs, and uploads only the files that the guest does
  not hold. A change of only the context plugins leaves the IDE to the lane daemon, which compares the digest of each
  plugin directory itself. The controller then relaunches nothing and refreshes no share. No lane distribution carries
  the bridge plugin, so a bridge edit moves no product digest and needs no remount. A daemon record without a plugin
  identity decides nothing on it.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests.rs

### Requirement: The worker lease and the warm daemon: A plugin directory has a digest

Each context plugin directory MUST have a digest of its own.

#### Scenario: One plugin changes
- **WHEN** one plugin changes
- **THEN** the controller stamps each context plugin directory into a digest of its own. The run log names each
  directory with its digest. A change of only the context plugins leaves the IDE to the lane daemon. The timing line
  then says the action of its last decision about the IDE.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`each_context_plugin_directory_has_its_own_digest_and_a_note`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/warm.rs (`a_change_of_the_context_plugins_alone_leaves_the_ide_to_the_lane_daemon`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/decisions.rs (`the_ide_action_of_the_lane_daemon_is_its_last_decision_about_the_ide`)

### Requirement: The worker lease and the warm daemon: A stop of the worker stops every IDE

A daemon stop and a recycle MUST stop every lane IDE of the worker.

#### Scenario: The daemon starts for another product
- **WHEN** the daemon starts for another product
- **THEN** every other daemon start stops every lane IDE of the worker. A restart that remounts a VirtioFS share also
  stops them, because each IDE runs from the share.
- **AND** `daemon stop` stops every lane IDE of the worker. A pool recycle stops them too, before it unmakes the worker.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/lease/tests.rs

### Requirement: The worker lease and the warm daemon: A failed IDE stop refuses the start

A daemon start MUST refuse when its stop of the IDEs fails.

#### Scenario: An IDE does not stop
- **WHEN** an IDE does not stop
- **THEN** a daemon start whose stop of the lane IDEs fails refuses. It remounts nothing and starts no daemon.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/start/tests.rs

### Requirement: The worker lease and the warm daemon: A remount stops the IDEs

A remount MUST stop every lane IDE first.

#### Scenario: The mount digest changes
- **WHEN** the mount digest changes
- **THEN** a remount stops every lane IDE first. The daemon quits its IDE through `/ide/stop`, and `ide-gc --stop-all`
  cancels every other IDE run of the worker. No route of the daemon quiesces the shares.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/warm.rs (`a_mount_digest_mismatch_stops_the_ides_and_remounts`)

### Requirement: The worker lease and the warm daemon: A running IDE refuses the remount

A remount MUST fail while a lane IDE runs.

#### Scenario: An IDE run is not finished
- **WHEN** an IDE run is not finished
- **THEN** a remount fails closed while a lane IDE runs. After the stop, a run that is not finished refuses
  `daemon_remount_ide_running`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/warm.rs (`a_remount_refuses_while_a_lane_ide_still_runs`)

### Requirement: The worker lease and the warm daemon: A failed health poll frees the lease

A run without a receipt MUST give its lease back when its health poll fails.

#### Scenario: The daemon does not get healthy
- **WHEN** the daemon does not get healthy
- **THEN** a run without a receipt gives its lease back when its daemon start fails the health poll
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs

### Requirement: The worker lease and the warm daemon: A lease is told as it is

A command MUST NOT report or change a lease against its real state.

#### Scenario: A sharded run, a flake run or a recycle ends
- **WHEN** a sharded run, a flake run or a recycle ends
- **THEN** a sharded run takes the lease disposition of each worker from the answer that the release of that worker
  gave. A sharded run must not report a lease as released while the run still holds that lease.
- **AND** a flake run gives back only the workers which it leased. The run names every release which it could not
  complete. An interrupt keeps the leases it took, and `flake_interrupted` names each receipt.
- **AND** `pool recycle` repairs one worker. It stops the worker, deletes the clone, clones the worker again, starts it
  and provisions it. The caller names the target, and the controller never defaults that target. A name outside the pool
  is refused as `unknown_worker`, before the controller opens that worker's directory. The Parallels backend refuses a
  recycle as `unsupported_backend_operation`.
- **AND** a recycle never touches a worker that another holder leased. `pool recycle <worker>` on such a worker is
  refused as `worker_leased`. That refusal names the command which releases the lease, and the recycle of the holder.
  The worker keeps its lease, its machine and its clone.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/shard/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/flake/command/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/tests/recycle.rs (`recycle_refuses_a_leased_worker_and_deletes_nothing`)

### Requirement: The worker lease and the warm daemon: A holder repairs its worker

The holder MUST be able to recycle the worker of its lease.

#### Scenario: The guest refuses each command
- **WHEN** the guest refuses each command
- **THEN** the holder recycles the worker of its lease with `--lease-file FILE pool recycle <worker>`, and the recycle
  gives the lease back. A guest that refuses does not stop it, because the recycle discards that guest. This is the
  repair for a lease that `lease release` cannot give back.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/docker/tests.rs (`a_holder_recycles_its_leased_worker_under_its_receipt_and_gives_the_lease_back`)

### Requirement: The worker lease and the warm daemon: A receipt covers one worker

A receipt MUST authorize the recycle of its own worker only.

#### Scenario: The caller names another worker or `all`
- **WHEN** the caller names another worker or `all`
- **THEN** a receipt authorizes the recycle of its own worker only. A recycle of another worker or of `all` under that
  receipt is refused as `usage`, and nothing is deleted.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/docker/tests.rs (`a_receipt_does_not_authorize_the_recycle_of_another_target`)

### Requirement: The worker lease and the warm daemon: A partial recycle is a refusal

A recycle that did not reach every target MUST be refused as `recycle_incomplete`.

#### Scenario: A worker is leased, busy or broken
- **WHEN** a worker is leased, busy or broken
- **THEN** `pool recycle all` recycles the workers which it can, and reports each worker which it did not recycle. The
  answer names the recycled workers, and gives one refusal code for each other worker. A recycle which did not reach
  every target is refused as `recycle_incomplete`, and that answer is the refusal detail.
- **AND** `pool gc` keeps a busy worker and goes on with the other workers. Another operation holds the lifecycle lock
  of a busy worker, such as a start. The answer names that worker in `kept` as `busy`.
- **AND** `recycle_incomplete` exits 75 when a lease or another lifecycle operation was the only thing in the way. It
  exits 1 when a worker was broken. A caller must not read a partial recycle as a fresh pool.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/docker/tests.rs

### Requirement: The worker lease and the warm daemon: A partial start is a refusal

A start or a stop that did not reach every target MUST be refused.

#### Scenario: A worker refuses the command
- **WHEN** a worker refuses the command
- **THEN** `pool start all` and `pool stop all` change the workers which they can, and report each worker which they did
  not. The answer names the state of each changed worker, and gives one refusal code for each other worker. A start or a
  stop which did not reach every target is refused as `start_incomplete` or `stop_incomplete`, and that answer is the
  refusal detail. The refusal exits 75 when each refusal of a worker exits 75, as a lease or another lifecycle operation
  does. In all other cases it exits 1. `pool start <worker>` and `pool stop <worker>` answer the refusal of that worker.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/docker/tests.rs

### Requirement: The worker lease and the warm daemon: An interrupt ends the sweep

An interrupt MUST end a command over all workers at once.

#### Scenario: The user interrupts the command
- **WHEN** the user interrupts the command
- **THEN** an interrupt ends `pool start all`, `pool stop all` and `pool recycle all` at once. The answer is the refusal
  of the interrupted worker. The workers after it stay as they are.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/tests.rs
