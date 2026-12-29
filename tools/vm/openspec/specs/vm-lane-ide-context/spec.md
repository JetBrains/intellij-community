---
name: vm-lane-ide-context
description: Requirements for the context of a lane IDE — the identity of the lane, its ports and secrets, and the files that the lane daemon writes before a launch.
style: openspec-1
targets:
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
  - community/tools/vm/crates/avl-guest/src/lane/performance.rs
  - community/tools/vm/crates/avl-guest/src/lane/run_result.rs
---

# vm-lane-ide-context

Status: Accepted
Date: 2026-12-29

## Purpose

The lane daemon derives the identity of a lane IDE from the lane document. It writes the derived ports, secrets and
settings into the context of the IDE as files. So the IDE computes no secret, and a held IDE keeps its identity.
[Daemon build](../vm-lane-daemon-build/spec.md#the-daemon-build-and-the-launch-identity) states the build of the daemon.

## Concepts

The lane daemon of the guest agent derives the identity of a lane IDE from the lane document. It hands the derived
values to the IDE as files, so the IDE computes no secret.
The port of each lane service derives from the key, inside the window of the service:
| service | window |
| --- | --- |
| the fake ACP registry | 26000 to 29999 |
| the control server in the IDE | 30000 to 30499 |
| the feedback capture | 30500 to 30999 |
| the JetBrains Cloud emulator | 32000 to 32499 |
The UI-test bridge has the fixed port 31347, and the Codex mock model has the fixed port 31500.
Before a launch, the lane daemon writes these files into the context:
| file | content |
| --- | --- |
| `config/options/*.xml` | the five option files |
| `config/air-ui-test/token` | the token of the UI-test bridge |
| `config/air-ui-test/lane-services.json` | the lane-service token and the URL of each lane service |
| `config/air-ui-test/control.json` | the control server in the IDE and its credentials |
| `home/.air-lane/acp-fake-agent` | the copy of the fake agent of the guest, executable by the owner |
| `home/.jetbrains/acp.json` | one entry for each local agent |
| `bin/<runtime>` | one launcher for each CLI runtime |
| `home/.codex/config.toml` | the Codex mock model, the trusted project and the home configuration of the Codex runtime |
| `project/<name>/.git`, `project/<name>-origin.git` | the Git remote of the project, for a lane with a Cloud agent |
The lane daemon reads the other launch inputs from the runtime descriptor at its boot:

## Requirements

### Requirement: The lane identity and the context files: One line for each input gives the key

The config key MUST hash one line for each input.

#### Scenario: The document, the stamp and the runtimes are given
- **WHEN** the document, the stamp and the runtimes are given
- **THEN** the config key hashes one line for each input. The first lines are the lane, the digest of the lane document
  and the product stamp. Then come each CLI runtime by its name and the digest of the option file templates.
- **AND** a blank product stamp is no stamp. The key is `air-`, the lowercase lane, a dash and 16 hex digits.
  [@test] community/tools/vm/crates/avl-guest/src/lane/identity/tests.rs (`the_identity_of_the_fixed_key_is_the_golden`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/identity/tests.rs (`a_lane_without_a_stamp_states_no_stamp_line_and_its_prefix_is_the_lowercase_lane`)

### Requirement: The lane identity and the context files: A changed input changes the key

A change of any input of the key MUST change the key.

#### Scenario: One input changes
- **WHEN** one input changes
- **THEN** a change of any input of the key changes the key
  [@test] community/tools/vm/crates/avl-guest/src/lane/identity/tests.rs (`every_input_changes_the_key`)

### Requirement: The lane identity and the context files: A port avoids the daemon

A derived port that is the port of the daemon MUST move to the next port.

#### Scenario: The two ports are equal
- **WHEN** the two ports are equal
- **THEN** a derived port that is the port of the lane daemon moves to the next port of its window
  [@test] community/tools/vm/crates/avl-guest/src/lane/identity/tests.rs (`a_derived_port_steps_over_the_daemon_port_and_wraps_at_the_end_of_its_window`)

### Requirement: The lane identity and the context files: A window has one server

The windows of the ports MUST NOT overlap.

#### Scenario: The control server and the services take their ports
- **WHEN** the control server and the services take their ports
- **THEN** the control server in the IDE takes the port that `<key>|ide-control` picks in its window. No other server
  reserves a port of that window.
- **AND** the windows do not overlap, and they hold no fixed port
  [@test] community/tools/vm/crates/avl-guest/src/lane/identity/tests.rs (`the_ide_control_port_is_the_port_that_its_seed_picks`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/identity/tests.rs (`every_window_stays_clear_of_the_fixed_ports_and_of_the_ephemeral_floor`)

### Requirement: The lane identity and the context files: A secret has a purpose

A lane secret MUST derive from the key and a purpose.

#### Scenario: Two purposes ask for a secret
- **WHEN** two purposes ask for a secret
- **THEN** a lane secret derives from the key and a purpose. Two purposes give two secrets.
  [@test] community/tools/vm/crates/avl-guest/src/lane/identity/tests.rs (`a_secret_tells_two_purposes_apart`)

### Requirement: The lane identity and the context files: A golden holds the context

The files of the context of the `UI` lane MUST be the golden files.

#### Scenario: The daemon writes the context
- **WHEN** the daemon writes the context
- **THEN** the files of the context of the `UI` lane are the golden `testdata/lane-context/ui-context.txt`
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`the_context_of_the_ui_lane_is_the_golden`)

### Requirement: The lane identity and the context files: Codex starts without a question

The Codex configuration MUST end with the home configuration of its runtime.

#### Scenario: The runtime has the configuration, or lacks it
- **WHEN** the runtime has the configuration, or lacks it
- **THEN** the Codex configuration ends with the home configuration of the Codex runtime: the answers to the one-time
  screens of the pinned Codex. A Codex runtime without a home configuration is refused, because its TUI could stop at
  such a screen.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`the_codex_configuration_ends_with_the_home_configuration_of_the_runtime`)

### Requirement: The lane identity and the context files: The templates have a digest

The option file templates MUST have a pinned digest.

#### Scenario: A template changes
- **WHEN** a template changes
- **THEN** the option file templates have a pinned digest
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`the_option_templates_have_the_pinned_digest`)

### Requirement: The lane identity and the context files: The agent file is a golden

`acp.json` MUST equal its golden except the derived values.

#### Scenario: The daemon writes the context
- **WHEN** the daemon writes the context
- **THEN** `acp.json` equals the golden `testdata/lane-context/ui-acp-json.dump`, except the values that derive from the
  key
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`acp_json_equals_the_recorded_dump_except_the_key_derived_values`)

### Requirement: The lane identity and the context files: The private files are private

Only the account MUST be able to read `config/air-ui-test`.

#### Scenario: The daemon writes the files
- **WHEN** the daemon writes the files
- **THEN** only the account can enter `config/air-ui-test` and read its files. Each launcher is executable.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`the_private_files_and_the_launchers_get_their_modes`)

### Requirement: The lane identity and the context files: An agent gets its control server

A controlled agent MUST get the URL and the credential of its control server.

#### Scenario: The IDE or the daemon controls the agent
- **WHEN** the IDE or the daemon controls the agent
- **THEN** a controlled agent gets the URL and the credential of the control server that serves it
- **AND** `control.json` lists each agent whose control owner in the lane document is the IDE, and the terminal sign-in
  of each one
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`the_files_carry_the_values_of_the_identity`)

### Requirement: The lane identity and the context files: A cloud project has an origin

A lane with a Cloud agent MUST make its project a Git repository with an origin.

#### Scenario: The lane has a Cloud agent
- **WHEN** the lane has a Cloud agent
- **THEN** a lane with a Cloud agent makes its project a Git repository with one commit on `main`
- **AND** the bare repository `<name>-origin.git` beside the project is its `origin`, and it holds that commit
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_lane_with_a_cloud_agent_makes_its_project_a_repository_with_an_origin`)

### Requirement: The lane identity and the context files: An old control file goes

The daemon MUST delete the `control.json` of a lane without a served agent.

#### Scenario: The context is written again
- **WHEN** the context is written again
- **THEN** a lane whose IDE serves no agent has no `control.json`. The daemon deletes an earlier one.
- **AND** the daemon never writes or deletes `control-next-start.json`. An existing `ide.general.xml` stays.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_second_write_keeps_the_general_settings_and_the_next_start_file_and_drops_a_stale_control_file`)

### Requirement: The lane identity and the context files: A held IDE gets the new agent

A held IDE MUST get a changed fake agent for its next agent process.

#### Scenario: The fake agent changes between two iterations
- **WHEN** the fake agent changes between two iterations
- **THEN** each iteration on a held IDE compares the copy of the fake agent with the pushed binary. A rename replaces a
  copy that differs, so a running agent process keeps its old file. The next process runs the new copy, and the IDE
  keeps running. A fresh launch writes the copy with the other files.
- **AND** before each decision about the IDE, the fake registry of the lane takes the package of the pushed fake agent.
  A suite installs a registry agent again after its reset, so that install gets the new fake agent.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_changed_input_replaces_its_copy_and_a_running_process_keeps_the_old_file`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`a_held_ide_gets_a_changed_fake_agent_before_each_decision_but_fresh`)

### Requirement: The lane identity and the context files: A wrong document is refused

The daemon MUST refuse a lane document that it cannot launch.

#### Scenario: The document states other runtimes or services
- **WHEN** the document states other runtimes or services
- **THEN** the daemon refuses with `lane_context_input` other CLI runtimes and other services, and a live lane outside a
  live run. The reader of the lane document refuses a controlled agent without a control owner.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_document_that_the_daemon_cannot_launch_as_it_states_is_refused`)

### Requirement: The lane identity and the context files: The distribution has the JBR

A home of the distribution without its JBR MUST be refused.

#### Scenario: The IDE config names a home
- **WHEN** the IDE config names a home
- **THEN** the home of the distribution is `home.path` of the IDE config. The IDE runs on the JBR below that home, and a
  home without the JBR is refused.
  [@test] community/tools/vm/crates/avl-guest/src/lane/inputs/tests.rs (`the_distribution_home_and_its_jbr_come_from_the_ide_config`)

### Requirement: The lane identity and the context files: A flag names a runtime

A runtime flag MUST name the manifest of one CLI runtime.

#### Scenario: The descriptor has a runtime flag
- **WHEN** the descriptor has a runtime flag
- **THEN** a flag `-Dair.test.<name>.runtime` names the manifest of one CLI runtime. Its identity hashes the manifest,
  the interpreter and the lock. The optional `home_config` of the manifest names the home configuration of the runtime.
  [@test] community/tools/vm/crates/avl-guest/src/lane/inputs/tests.rs (`a_runtime_flag_names_the_manifest_of_one_cli_runtime`)

### Requirement: The lane identity and the context files: A broken runtime is refused

A runtime that cannot run MUST be refused by its name.

#### Scenario: The entry point is missing
- **WHEN** the entry point is missing
- **THEN** a runtime whose entry point is missing, or cannot run, is refused by name
  [@test] community/tools/vm/crates/avl-guest/src/lane/inputs/tests.rs (`a_runtime_whose_entry_cannot_run_is_refused`)
