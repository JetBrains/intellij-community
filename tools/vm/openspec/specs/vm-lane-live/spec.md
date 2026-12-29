---
name: vm-lane-live
description: Requirements for the live lane, which drives real agents on the JetBrains Central account of the developer — its inputs, its proxy, the account of the guest, and the removal of the credentials.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/lane/context.rs
  - community/tools/vm/crates/avl-guest/src/lane/context/remote.rs
  - community/tools/vm/crates/avl-guest/src/lane/context/remote/tar.rs
  - community/tools/vm/crates/avl-guest/src/lane/live.rs
  - community/tools/vm/crates/avl-guest/src/lane/live/central.rs
  - community/tools/vm/crates/avl-guest/src/lane/live/home.rs
  - community/tools/vm/crates/avl-guest/src/lane/context/options/*.xml
  - community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs
---

# vm-lane-live

Status: Accepted
Date: 2026-12-29

## Purpose

The lane `UI_LIVE` drives real agents on the JetBrains Central account of the developer. The login reaches the guest as
a run input, and nothing of it stays after the iteration.
[Lane context](../vm-lane-ide-context/spec.md#the-lane-identity-and-the-context-files) states the context of the other
lanes.

## Concepts

The lane `UI_LIVE` drives real agents on the JetBrains Central account of the developer. Its lane document states a live
context. The live context names the run input of the Central login and the host command that fills it. It also names the
declared Central runtime, the pinned proxy port and the agents that Central wires. Last, it names the live runtimes, the
unpack root of the project and the hosts that the agents reach. No field of the lane document holds a credential.

## Requirements

### Requirement: The live lane: One lane is live

Only the lane `UI_LIVE` MUST state a live context.

#### Scenario: A lane document states a live context, or lacks one
- **WHEN** a lane document states a live context, or lacks one
- **THEN** only the lane `UI_LIVE` states a live context, and it cannot launch without one
  [@test] community/tools/vm/crates/avl-wire/src/program/lane/tests.rs (`a_live_context_fits_the_live_lane_only`)
  [@test] community/tools/vm/crates/avl-wire/src/program/lane/tests.rs (`a_live_context_that_does_not_fit_its_lane_is_refused`)

### Requirement: The live lane: A live run has a Linux guest

A live run MUST be the lane daemon of a Linux guest.

#### Scenario: A host, a `lane-run` or a macOS guest asks for the lane
- **WHEN** a host, a `lane-run` or a macOS guest asks for the lane
- **THEN** a live run is the lane daemon of a Linux guest whose environment names the run secrets directory. A host, a
  `lane-run` and a macOS guest refuse the live lane by name with `lane_live_input`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`only_the_lane_daemon_of_a_linux_guest_has_a_guest_account`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_live_lane_outside_a_live_run_is_refused_by_name`)

### Requirement: The live lane: A live run needs its login

A live run without its login MUST be refused before any build.

#### Scenario: The caller pipes no login
- **WHEN** the caller pipes no login
- **THEN** `vm.cmd run` refuses a live run without the run input of its Central login before any build or lease. The
  refusal names the command that pipes the login.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests/lanes.rs (`a_live_run_without_its_login_input_is_refused_before_any_build`)

### Requirement: The live lane: A live run has its own descriptor

A live run MUST build the descriptor that adds the live CLIs.

#### Scenario: A live lane or another lane builds
- **WHEN** a live lane or another lane builds
- **THEN** a run that holds the live lane builds the descriptor `ui_daemon_linux_guest_live`, which adds the CLIs of the
  live lane, in place of `ui_daemon_linux_guest`. A build of another lane fetches none of them, and no build needs an
  option of its own. The lane test of `ui-live` runs over `ui_daemon_live`, which adds them to `ui_daemon`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests/lanes.rs (`a_live_run_builds_the_live_descriptor_and_another_run_the_one_of_the_lanes`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/build/tests.rs (`each_guest_builds_its_own_daemon_target`)
  [@test] plugins/air/tests/integration/vm-contract/daemon_runtime.rs (`only_the_descriptors_of_the_live_lane_carry_its_clis`)

### Requirement: The live lane: A macOS guest is refused early

A live run on a macOS guest MUST be refused before the build.

#### Scenario: The caller names a macOS guest
- **WHEN** the caller names a macOS guest
- **THEN** `vm.cmd run` refuses a run of the live lane on a macOS guest with `lane_live_input`, before the build and the
  lease
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests/lanes.rs (`a_live_run_on_a_macos_guest_is_refused_before_the_build_and_the_lease`)

### Requirement: The live lane: A missing runtime is refused

A descriptor without a live runtime MUST be refused before any Central step.

#### Scenario: The descriptor lacks a runtime
- **WHEN** the descriptor lacks a runtime
- **THEN** a runtime descriptor without the Central runtime or a live runtime is refused with `lane_live_input` before
  any Central step. The refusal names the missing runtimes and the descriptor of the live lane.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_descriptor_without_the_live_runtimes_is_refused_naming_the_live_descriptor`)

### Requirement: The live lane: The account is provisioned first

The daemon MUST provision the guest account before the lane IDE starts.

#### Scenario: The login is valid or empty, or the proxy has another port
- **WHEN** the login is valid or empty, or the proxy has another port
- **THEN** before the lane IDE launches, the lane daemon provisions the guest account with the declared Air CLI. It pins
  the release track, the analytics and the port, and imports the login on stdin. Then it starts the proxy, wires each
  agent and requires the proxy on the pinned port. The login file is deleted after the import, whatever its outcome.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`the_provisioning_pins_the_configuration_imports_on_stdin_starts_the_proxy_and_wires_every_agent`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`a_proxy_on_another_port_fails_the_provisioning`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`an_empty_login_input_fails_before_the_import_runs`)

### Requirement: The live lane: A failed step hides the login

A failed Central step MUST fail the iteration with the login redacted.

#### Scenario: A step fails or outlives its bound
- **WHEN** a step fails or outlives its bound
- **THEN** a failed Central step fails the iteration with `lane_live_central`. The refusal names the step and its exit,
  and quotes the last line of its standard error with every part of the login redacted.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`a_failed_import_names_the_step_and_its_exit_code_redacts_the_secret_and_still_deletes_the_input`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`a_step_that_outlives_its_bound_fails_by_its_name`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_rejected_login_fails_at_the_import_with_the_literal_prefix_and_the_end_still_clears_the_account`)

### Requirement: The live lane: A proxy limits the hosts

The proxy of a live run MUST take only the hosts that the live context names.

#### Scenario: The guest asks for an allowed and for another host
- **WHEN** the guest asks for an allowed and for another host
- **THEN** a live run on a host-only worker serves an HTTP proxy on the socket that the worker mounts, from its start to
  its end. The proxy takes only `CONNECT` to port 443 of a host that the live context names. The run ends with a note
  that names the hosts that the guest reached and those that the proxy refused. The socket file stays.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests/lanes.rs (`a_live_run_on_a_host_only_worker_serves_the_proxy_until_its_end`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/live_proxy/tests.rs (`an_allowed_host_gets_a_tunnel_with_the_bytes_after_the_head`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/live_proxy/tests.rs (`another_host_another_port_and_a_plain_request_are_refused`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/live_proxy/tests.rs (`the_end_of_the_proxy_closes_its_tunnels_and_keeps_the_socket_file`)

### Requirement: The live lane: The guest relays to the proxy

The daemon MUST relay a loopback port to the mounted proxy socket.

#### Scenario: The guest mounts the socket, or does not
- **WHEN** the guest mounts the socket, or does not
- **THEN** in a guest that mounts the proxy socket, the lane daemon relays a loopback port to it. The Air CLI and the
  launchers of the live agents get the port as their HTTPS proxy. The lane IDE gets it as its proxy setting. A guest
  without the socket uses its own network.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_live_run_over_a_mounted_proxy_gives_it_to_the_air_cli_the_agents_and_the_ide`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/proxy/tests.rs (`the_relay_carries_the_bytes_both_ways_until_it_ends`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/proxy/tests.rs (`a_guest_without_the_socket_has_no_proxy`)

### Requirement: The live lane: The lane home gets the wiring only

The lane home MUST get only the Central wiring of the account.

#### Scenario: The daemon writes the context
- **WHEN** the daemon writes the context
- **THEN** the lane home gets only the Central wiring of the guest account. That is the proxy variables and the key
  helper of Claude Code, and the model provider of Codex. The files that carry a token are readable by their owner only.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`a_central_launch_copies_only_the_wiring_keeps_the_trust_seed_and_writes_no_vendor_key`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`a_copied_wiring_that_names_no_local_proxy_fails_the_seed`)

### Requirement: The live lane: A guard passes reads only

The Central guard MUST pass only the subcommands that read.

#### Scenario: An agent calls the Air CLI
- **WHEN** an agent calls the Air CLI
- **THEN** the bin directory gets the launchers of the live runtimes, the Node executables of the guest, and the Central
  guard. The guard passes only the subcommands that read on to the Air CLI, with the account home.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`the_central_guard_passes_reads_to_the_air_cli_with_the_account_home_and_refuses_the_rest`)

### Requirement: The live lane: One proxy serves the agents

An agent of the lane MUST start no second Central proxy.

#### Scenario: An agent calls the wired CLI
- **WHEN** an agent calls the wired CLI
- **THEN** the wiring of the agents calls the Air CLI at `~/.local/bin/air` of the account. The provisioning puts a
  script there that runs the declared CLI with the account home. So an agent of the lane starts no second Central proxy.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`the_provisioning_pins_the_configuration_imports_on_stdin_starts_the_proxy_and_wires_every_agent`)

### Requirement: The live lane: Junie asks no question

The seed MUST answer the statistics question of Junie with no.

#### Scenario: The account has an answer, or none
- **WHEN** the account has an answer, or none
- **THEN** the seed answers the statistics question of Junie with no in the account home. An answer that is there stays.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`the_seed_answers_the_statistics_question_of_junie_and_keeps_an_answer`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`the_launchers_export_their_environment_and_the_node_executables_are_linked`)

### Requirement: The live lane: A live lane has no fake

The lane IDE of a live lane MUST get no fake registry and no mock model.

#### Scenario: The live lane launches
- **WHEN** the live lane launches
- **THEN** the lane IDE of a live lane gets no fake ACP registry and no Codex mock model. Its project unpacks outside
  the context, below no agent instruction or configuration.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_live_context_names_no_fake_registry_and_no_codex_mock`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`a_project_below_agent_instructions_is_refused`)

### Requirement: The live lane: Two host ids serve the reset

The host ids MUST copy a new wiring and hand the Junie sessions to the reset.

#### Scenario: The account re-wired, or Junie left a session
- **WHEN** the account re-wired, or Junie left a session
- **THEN** the host id `refresh-live-wiring` copies the wiring again when the account re-wired. The host id
  `adopt-leftover-junie-sessions` hands each Junie session of the live project to the reset.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`a_refresh_copies_the_wiring_again_only_after_the_account_re_wired`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`only_the_junie_sessions_of_the_lane_project_are_leftovers`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/program/tests/agents.rs (`the_live_host_ids_refresh_the_wiring_and_hand_the_junie_leftovers_to_the_reset`)

### Requirement: The live lane: The end removes each credential

The daemon MUST delete every credential copy at the end of each iteration.

#### Scenario: The iteration ends, or its launch fails
- **WHEN** the iteration ends, or its launch fails
- **THEN** at the end of each iteration, the lane daemon stops the proxy and ends the agent processes of the account. It
  deletes the Central state and the agent homes of the account. Then it deletes the credential copies of the lane home,
  because a live agent writes them again. This also occurs after a failed launch, and always before the verdict. It
  never runs `air logout`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_file_that_an_agent_writes_until_its_end_does_not_outlive_the_run`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/home/tests.rs (`the_end_of_a_run_deletes_the_copied_wiring_and_the_account_keeps_its_own`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/central/tests.rs (`the_teardown_stops_the_proxy_and_deletes_the_accounts_central_and_agent_homes_whole_never_logging_out`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`one_live_iteration_provisions_seeds_and_tears_down_with_fake_clis`)

### Requirement: The live lane: No output holds a secret

No output of a live run MUST hold a value of the login.

#### Scenario: A run writes its notes, its report and its log
- **WHEN** a run writes its notes, its report and its log
- **THEN** no note, refusal, report or log line of a live run holds a value of the login or of the copied wiring
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`one_live_iteration_provisions_seeds_and_tears_down_with_fake_clis`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_rejected_login_fails_at_the_import_with_the_literal_prefix_and_the_end_still_clears_the_account`)
