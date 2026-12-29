---
name: vm-lane-remote-project
description: Requirements for a UI-lane run whose project is in a remote container — the container and its image, its SSH access, the project and the agents in it, and the scenarios that such a run skips.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/lane/context/remote.rs
  - community/tools/vm/crates/avl-guest/src/lane/context/remote/tar.rs
  - community/tools/vm/crates/avl-guest/src/lane/remote_project.rs
  - community/tools/vm/crates/avl-wire/src/remote_container.rs
  - community/tools/vm/crates/avl-wire/src/remote_container/docker.rs
  - community/tools/vm/crates/avl-vm/src/worker/docker.rs
  - community/tools/vm/crates/avl-vm/src/worker/docker/remote.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/docker.rs
  - community/tools/vm/crates/avl-vm/src/worker/worker/remote.rs
---

# vm-lane-remote-project

Status: Accepted
Date: 2026-12-29

## Purpose

A run with `--remote-project` opens its project in a remote container through the SSH Eel of the platform. The IDE stays
on the worker. The guest agent puts the project, the fake agent and the CLI runtimes into the container.
[Lane context](../vm-lane-ide-context/spec.md#the-lane-identity-and-the-context-files) states the context of the other
runs.

## Requirements

### Requirement: The lane-daemon verb: A flag starts the container

An iteration with `--remote-project` MUST start the remote container of its worker.

#### Scenario: The worker has the container, or needs a new one
- **WHEN** the worker has the container, or needs a new one
- **THEN** `run`, `shard` and `flake` take `--remote-project`. An iteration with the flag starts the remote container of
  its worker before the run request. The remote container has the name of its worker and the suffix `-remote`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/parse.rs (`parse_run_composes_a_lanes_filters`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_remote_container_is_created_recorded_and_started_once`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`a_remote_container_without_a_current_record_is_made_again`)

### Requirement: The lane-daemon verb: The container has SSH only

The remote container MUST run an SSH server and nothing else.

#### Scenario: The controller creates the container
- **WHEN** the controller creates the container
- **THEN** the remote container runs an SSH server and nothing else. Its create names no share, no volume and no port.
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_remote_create_argv_declares_the_name_and_the_image_alone`)
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/docker/tests.rs (`the_create_names_the_container_and_the_image_alone_and_one_exec_reads_the_keys`)
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/docker/tests.rs (`the_dockerfile_reads_the_build_arguments_and_makes_the_account`)

### Requirement: The lane-daemon verb: One Node serves both images

The image of the remote container MUST carry the Node of the worker image.

#### Scenario: The Node release changes
- **WHEN** the Node release changes
- **THEN** the image of the remote container carries the Node of the worker image in `/usr/local`. Its stage `node`
  equals the stage of the worker image, so one release and one pair of checksums serve both images.
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_remote_image_carries_the_node_of_the_worker_image`)

### Requirement: The lane-daemon verb: The image has a tag of its own

The image of the remote container MUST have a tag of its inputs.

#### Scenario: The image is on the engine, in the registry, or in neither
- **WHEN** the image is on the engine, in the registry, or in neither
- **THEN** the image of the remote container has its own tag, a digest of its Dockerfile, its entrypoint and the base
  pin. The controller takes the image as it takes the worker image. An image on the engine is used. Else the controller
  pulls the image from the registry by its tag digest. It builds the image when the pull fails, or when the pulled image
  does not say that digest. With `AIR_VM_DOCKER_PUSH` the controller builds the image and publishes it for both
  platforms.
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/docker/tests.rs (`the_image_tag_is_a_digest_of_the_dockerfile_the_entrypoint_and_the_base_pin`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_remote_image_tag_is_the_shared_tag_for_the_settings_of_the_controller`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_remote_image_is_pulled_or_else_built_once`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`a_registry_remote_image_that_says_the_digest_is_pulled_and_not_built`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`a_pulled_remote_image_whose_label_is_not_the_digest_is_built`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`a_remote_image_build_pushes_when_asked`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`a_registry_of_off_pulls_no_remote_image`)

### Requirement: The lane-daemon verb: The image holds no key

The image MUST hold no SSH key.

#### Scenario: A container starts for the first time
- **WHEN** a container starts for the first time
- **THEN** the image holds no SSH key. A remote container makes the host keys of its SSH server and the key pair of its
  client at its first start. The SSH server accepts that client key and no other.
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/docker/tests.rs (`the_entrypoint_makes_the_keys_that_the_access_reads`)

### Requirement: The lane-daemon verb: An iteration sends the access

An iteration with the flag MUST send the access to the lane daemon.

#### Scenario: The container made its keys, or did not
- **WHEN** the container made its keys, or did not
- **THEN** an iteration with the flag reads the access to the remote container. The access is the account, the network
  address, the public host key and the private key of the client. The iteration sends the access to the lane daemon in
  `remoteContainer` of the run request. An iteration without the flag sends no access. A remote container that made no
  keys within 30 s is refused `remote_container_unreachable`. The refusal names the log of the container and what the
  last read said. A cancellation of that wait is refused `worker_interrupted`.
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_access_is_the_address_and_the_keys_that_the_container_made`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_read_of_the_keys_repeats_until_the_container_made_them`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`a_remote_container_without_keys_is_refused_with_its_log_named`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/remote/tests.rs (`a_cancelled_wait_for_the_keys_of_the_remote_container_is_an_interrupted_start`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/run/tests/execution.rs (`the_lane_daemon_gets_the_access_to_the_remote_container`)
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/tests.rs (`an_access_is_one_json_object_that_reads_back`)

### Requirement: The lane-daemon verb: A key is in no text

The private key of the client MUST NOT be in a text that a program prints.

#### Scenario: The controller logs the access
- **WHEN** the controller logs the access
- **THEN** the private key of the client appears in no text that the controller or the guest agent prints
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/tests.rs (`the_debug_text_of_an_access_leaves_the_client_key_out`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/remote_project/tests.rs (`the_keys_reach_no_log_no_note_and_no_refusal`)

### Requirement: The lane-daemon verb: The context holds the SSH files

The guest agent MUST write the SSH files of the access into the context.

#### Scenario: The access is right, or has a wrong name
- **WHEN** the access is right, or has a wrong name
- **THEN** for a run with an access, the guest agent writes the SSH files of the access. It writes them into the context
  of each IDE that it launches or reuses. The files are the private key, a `known_hosts` file with the host key at the
  address, and a configuration. The configuration names the account and both files for that address alone. Only the
  account of the IDE reads the files. The `bin` directory of the context gets the launcher `ssh`, which runs the `ssh`
  of the machine with that configuration. The home of the account gets no SSH file. The guest agent refuses an access
  whose account or address is not a plain name, and it then writes no file.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`a_run_with_a_remote_container_writes_the_access_and_names_the_container_after_the_login`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`a_path_of_the_configuration_is_quoted_and_a_path_that_ssh_cannot_read_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`an_access_that_the_ssh_files_cannot_state_is_refused`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`the_ssh_of_the_machine_reads_the_configuration_through_the_launcher`)

### Requirement: The lane-daemon verb: The container ends with its worker

The remote container MUST stop with the container of its worker.

#### Scenario: The worker stops or goes
- **WHEN** the worker stops or goes
- **THEN** the remote container stops with the container of its worker, and a removal of that container removes it too.
  A worker without a remote container costs no engine call.
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`the_remote_container_stops_and_goes_with_its_record`)
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/remote/tests.rs (`a_worker_without_a_remote_container_costs_no_engine_call`)

### Requirement: The lane-daemon verb: Only a Docker worker has one

Only a Docker worker on the engine of the host MUST have a remote container.

#### Scenario: Another worker gets the flag
- **WHEN** another worker gets the flag
- **THEN** only a Docker worker on the Docker engine of the host has a remote container. Every other worker refuses the
  flag as `unsupported_backend_operation`.
  [@test] community/tools/vm/crates/avl-vm/src/worker/worker/remote/tests.rs (`a_worker_without_the_docker_engine_of_the_host_refuses_a_remote_container`)

### Requirement: The lane-daemon verb: A login comes before the file

The guest agent MUST log into the container before it writes `remote-container.json`.

#### Scenario: The login works, or is late
- **WHEN** the login works, or is late
- **THEN** the guest agent then logs into the remote container through the launcher. After the login it writes the file
  `air-ui-test/remote-container.json` into the config directory of the context. The file names the SSH address and the
  host name of the remote container. No other program writes that file. One login attempt ends after 15 s. A login that
  does not come within 30 s is refused `remote_container_unreachable`. The guest agent then removes that file, so the
  context names no remote container.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`a_login_that_never_succeeds_is_refused_and_the_context_names_no_container`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`the_time_of_a_failed_attempt_counts_against_the_budget`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`the_process_launcher_answers_the_exit_and_the_stderr_of_the_command_and_kills_a_slow_one`)
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/tests.rs (`the_file_is_one_json_line_with_the_address_and_the_host_name`)
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/tests.rs (`the_file_is_below_the_config_directory_of_the_ide`)
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/tests.rs (`the_file_of_an_access_names_the_account_at_the_address`)

### Requirement: The lane-daemon verb: A project stays in its place

A run MUST NOT move the project of an IDE.

#### Scenario: A run with an access follows a run without one
- **WHEN** a run with an access follows a run without one
- **THEN** a lane IDE has its project in one place from a fresh context to the next. The place is the context, or the
  remote container that the context names. A run with an access gets a fresh context when the context does not hold the
  files of that access. A run without an access gets a fresh context when the context holds a file of a remote
  container. So no run moves a project, and no run removes the files of an access from a context.
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`a_run_that_has_its_project_elsewhere_than_the_context_of_the_ide_makes_the_context_again`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`a_context_names_the_remote_container_whose_access_it_holds`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`the_context_of_an_ide_names_the_remote_container_of_the_run_after_a_login_and_says_so_once`)

### Requirement: The lane-daemon verb: The project goes as a stream

The guest agent MUST unpack the project archive into the remote container.

#### Scenario: The context is fresh, or used again
- **WHEN** the context is fresh, or used again
- **THEN** for a run with an access, the fresh context of an IDE has no project directory. The guest agent unpacks the
  project archive into the remote container. The directory is `air-lane-project/<launch key>` below the home of the
  account. The archive goes as one `tar` stream through the launcher into a staging directory beside that directory, and
  a rename makes it that directory. An earlier directory of the launch key goes first. A later run on the context logs
  in and unpacks nothing.
- **AND** the `tar` stream has the `ustar` format. It holds each file and each directory of the archive with its mode,
  and no modification time. A name of more than 100 bytes splits at a directory into the prefix and the name. An entry
  that the format cannot hold is refused: a symbolic link, and a name that fits neither field.
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`the_project_of_a_fresh_context_is_in_the_remote_container_of_the_run_or_in_the_context`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`the_project_of_an_archive_is_unpacked_below_its_root_and_replaces_an_earlier_one`)
  [@test] community/tools/vm/crates/avl-wire/src/remote_container/tests.rs (`the_project_of_a_context_is_below_the_home_of_the_account_and_the_ide_names_it_through_the_ssh_eel`)
  [@test] community/tools/vm/crates/avl-wire/src/ide/tests.rs (`a_context_without_a_project_and_a_launch_on_a_remote_project_round_trip`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tar/tests.rs (`a_file_is_a_header_block_and_its_bytes_and_two_empty_blocks_end_the_stream`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tar/tests.rs (`the_tar_of_the_machine_unpacks_the_stream_to_the_entries_of_the_archive`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tar/tests.rs (`a_long_name_splits_at_a_directory_into_the_prefix_and_the_name`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tar/tests.rs (`an_entry_that_the_stream_cannot_hold_is_refused`)

### Requirement: The lane-daemon verb: The IDE opens a routed path

The IDE MUST open the project by the path of the SSH Eel.

#### Scenario: The IDE of the run starts
- **WHEN** the IDE of the run starts
- **THEN** the IDE of a run with an access opens the project by the path `/$ssh.ij-u$<account>@<address><directory>`.
  The SSH Eel of the platform routes that path to the remote container. The property `air.ui.test.driven.project` holds
  the same path. The launch checks no project directory on the machine of the IDE. The IDE gets
  `-Dijent.ssh.backend=openssh`, so the SSH Eel runs the launcher of the context.
  [@test] community/tools/vm/crates/avl-guest/src/lane/ide/tests.rs (`the_ide_of_a_run_with_a_remote_container_opens_the_routed_path_with_the_ssh_of_its_context`)
  [@test] community/tools/vm/crates/avl-guest/src/ide/launch/tests.rs (`a_launch_on_a_remote_project_needs_no_project_directory_on_this_machine`)

### Requirement: The lane-daemon verb: Each machine has the fake agent

A copy of the fake agent MUST be on the machine that runs the agent.

#### Scenario: The fake agent changes, or a Scratch session starts
- **WHEN** the fake agent changes, or a Scratch session starts
- **THEN** the fake agent of the project of such an IDE is the file `.air-lane/acp-fake-agent` below the home of the
  account in the remote container. Before each decision about the IDE, the guest agent compares the SHA-256 of that file
  with the pushed input. A staged file and a rename replace a file that differs.
- **AND** the home of the context of such an IDE holds a second copy of the fake agent at the same relative path. A
  session of the Scratch workspace has its workspace on the machine of the IDE, so its agent runs there. `acp.json`
  names the fake agent as `~/.air-lane/acp-fake-agent`. Air expands `~` to the home of the account on the machine that
  runs the agent. A refresh replaces each copy that differs from the pushed input.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`a_copy_in_the_remote_container_follows_the_bytes_of_its_input`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/tests.rs (`a_run_with_a_remote_container_names_the_fake_agent_below_the_home_and_keeps_a_copy_on_each_machine`)

### Requirement: The lane-daemon verb: A CLI runtime is copied once

Each declared CLI runtime MUST go into the remote container.

#### Scenario: The runtime is new, or already there
- **WHEN** the runtime is new, or already there
- **THEN** the files that the IDE of such a run reads stay in its context, and they name the paths of the remote
  container. `control.json` names the fake agent there. The trusted paths name the project as the IDE opens it. For a
  lane with a Cloud agent, the `git` of the remote container makes the repository of the project and its `origin`. The
  context gets no launcher of a CLI runtime and no Codex configuration.
- **AND** each declared CLI runtime of such an IDE goes into the remote container when the guest agent makes the
  context. The copy is the package of the runtime, and its interpreter when it has one. A package of a `node_modules`
  store goes with the whole store, which is the outermost `node_modules` directory on the path of the package. The
  directory of the copy is `.air-lane/cli/<name>/<identity>` below the home of the account, with the first 16 letters of
  the identity. A copy whose entry point exists stays, so a run that changed nothing sends no file. The copy of another
  identity of the runtime goes first. The launcher is `.local/bin/<name>` below that home, which a login shell of the
  account has on its `PATH`.
- **AND** the copy of a CLI runtime goes as one `tar` stream of files of the machine of the IDE. The stream holds what a
  symbolic link names. A relative link to a place below the directory that holds it stays a link. A store links a
  package to its dependencies in this way. Each directory gets the mode 755. A file gets the mode 755 when its owner can
  execute it, and the mode 644 otherwise. A name or a link that is too long for its field of the header goes in an
  extended header.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`a_cli_runtime_goes_into_the_remote_container_once_with_its_launcher_on_the_login_path`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/inputs/tests.rs (`a_runtime_flag_names_the_manifest_of_one_cli_runtime`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tar/tests.rs (`the_tar_of_the_machine_unpacks_a_stream_of_files_to_their_tree`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tar/tests.rs (`a_link_stays_a_link_when_its_relative_target_is_below_the_top_of_its_tree`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tar/tests.rs (`a_record_of_an_extended_header_starts_with_its_own_length`)

### Requirement: The lane-daemon verb: Codex trusts each project

The Codex configuration MUST trust the project of each context in the container.

#### Scenario: A run has several contexts
- **WHEN** a run has several contexts
- **THEN** for a lane with the Codex mock model, the Codex configuration is `.codex/config.toml` below the home of the
  account in the remote container. It starts with the configuration of the lane. Then it trusts the project of each
  context that the guest agent put into that remote container. The contexts of a run share that home, so the write of
  one context keeps the trust of the others.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`the_codex_configuration_of_the_remote_container_trusts_the_project_of_each_context`)

### Requirement: The lane-daemon verb: The mock model has a tunnel

The bridge MUST open a reverse tunnel to the Codex mock model.

#### Scenario: The lane has the model, or none
- **WHEN** the lane has the model, or none
- **THEN** the Codex mock model listens on the loopback of the machine of the IDE. The bridge opens a reverse Eel tunnel
  from an ephemeral loopback port of the remote container to the model. It then writes that port into the `base_url` of
  the Codex configuration there. An IDE without lane services and a lane without the model get no tunnel.
  [@test] plugins/air/tests/integration/bridge/tests/AirRemoteCodexModelTest.kt (`the Codex configuration gets the tunnel port in the loopback URL of its model only`)
  [@test] plugins/air/tests/integration/bridge/tests/AirRemoteCodexModelTest.kt (`the port of the Codex mock model comes from the lane-services file of the IDE`)

### Requirement: The lane-daemon verb: The bridge waits for the route

The bridge MUST wait for the route to the container before it connects.

#### Scenario: The IDE installs its routes late
- **WHEN** the IDE installs its routes late
- **THEN** the bridge connects the IDE to the remote container only through a path that the IDE routes to that
  container. The start of the IDE installs the routes of its file systems in a job of its own. Until that job ends, a
  path of the remote container is a path of the machine of the IDE. So the bridge waits for the route for at most 30
  seconds, and a wait that ends with no route is an error in `idea.log`.
  [@test] plugins/air/tests/integration/bridge/tests/AirRemoteDrivenProjectTest.kt (`the connection waits until a path of the remote container is no path of the machine of the IDE`)

### Requirement: The lane-daemon verb: A failed command says its cause

A command in the container that fails MUST be refused with its cause.

#### Scenario: The login or the command fails
- **WHEN** the login or the command fails
- **THEN** each command of the guest agent in the remote container runs through the launcher of the context, and it has
  2 minutes. A command that fails is refused `remote_container_command`. The refusal says whether the launcher did not
  log in, or the command failed in the remote container.
  [@test] community/tools/vm/crates/avl-guest/src/lane/context/remote/tests.rs (`a_command_of_the_machine_runs_through_the_launcher_and_a_failure_names_its_cause`)

### Requirement: The lane-daemon verb: A plan has the label of its place

The plan of a run with an access MUST hold the case label `remote project`.

#### Scenario: The run has an access, or none
- **WHEN** the run has an access, or none
- **THEN** a run with an access runs the scenarios of a run without one, and a build server knows a test by its name. So
  the plan record of a run with an access holds the case label `remote project`. The plan record of another run holds no
  case label. A mute or the history of a test of one kind of run then never covers the other kind.
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`only_the_plan_of_a_run_with_a_remote_container_holds_the_case_label`)
  [@test] community/tools/vm/crates/avl-wire/src/daemon/tests.rs (`the_plan_record_carries_its_case_label_only_when_it_has_one`)

### Requirement: The lane-daemon verb: A list names the skipped scenarios

Each line of the remote project skip list MUST name a scenario and a reason.

#### Scenario: A line is right, or wrong
- **WHEN** a line is right, or wrong
- **THEN** the remote project skip list is the file `remote-project-skips.tsv` at the root of the lane documents. A
  person writes it. A line is `<test class>#<scenario>`, a tab, and a reason. The test class is the simple name of the
  test class of a suite. The scenario is a key or a name, as in a selector. A blank line and a line that starts with `#`
  are no lines of the list. A line with no tab, with no scenario or with no reason is refused by its number. So is a
  line that names the scenario of an earlier line. A root without the file has an empty list.
  [@test] community/tools/vm/crates/avl-wire/src/program/remote_project_skips/tests.rs (`the_list_holds_each_line_in_file_order_without_the_comment_and_the_blank_lines`)
  [@test] community/tools/vm/crates/avl-wire/src/program/remote_project_skips/tests.rs (`a_line_names_a_scenario_of_its_test_class_by_its_key_or_by_its_name`)
  [@test] community/tools/vm/crates/avl-wire/src/program/remote_project_skips/tests.rs (`a_line_with_no_scenario_with_no_reason_or_with_a_scenario_of_an_earlier_line_is_refused_by_its_number`)
  [@test] community/tools/vm/crates/avl-wire/src/program/documents/tests.rs (`a_directory_and_a_zip_of_one_root_give_the_same_remote_project_skip_list_and_a_root_without_the_file_an_empty_one`)

### Requirement: The lane-daemon verb: A remote run skips the listed scenarios

A run with an access MUST NOT run a scenario of the skip list.

#### Scenario: The list names scenarios, or cannot be read
- **WHEN** the list names scenarios, or cannot be read
- **THEN** a run with an access does not run a scenario of the remote project skip list. Such a scenario fails in each
  run with an access, and a run reruns a failed scenario only when few scenarios failed. The list applies after the
  selectors, the filters and the runner split. After the plan record, the run stream holds a `testSkipped` record of
  each listed scenario of the share of the runner. The record has the reason of the line. The plan record names only the
  scenarios that run. A suite whose scenarios are all in the list does not run, and neither does its prologue. A note
  counts the scenarios that do not run. A list that cannot be read refuses the run before the IDE launches. A run
  without an access does not read the list.
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`only_a_run_with_a_remote_container_skips_the_scenarios_of_the_remote_project_skip_list`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`each_runner_of_a_split_skips_the_listed_scenarios_of_its_own_share`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/iteration/tests.rs (`a_remote_project_skip_list_that_cannot_be_read_refuses_only_a_run_with_a_remote_container`)

### Requirement: The lane-daemon verb: A plan leaves the same scenarios out

A plan of a remote run MUST leave out the scenarios of the skip list.

#### Scenario: The caller asks for the plan
- **WHEN** the caller asks for the plan
- **THEN** a plan of `lane-run --plan-only` with `AIR_LANE_REMOTE_PROJECT=1` leaves out the scenarios of the remote
  project skip list as the run does. A note counts them, before the note of the split.
  [@test] community/tools/vm/crates/avl-guest/tests/cli.rs (`lane_run_plan_only_writes_the_plan_and_launches_no_ide`)

### Requirement: The lane-daemon verb: A line names a real scenario

Each committed line MUST name a scenario of a committed document and an issue.

#### Scenario: The list or a document changes
- **WHEN** the list or a document changes
- **THEN** each line of the committed remote project skip list names a scenario of a committed suite document. Its
  reason starts with the issue of its cause and a colon.
  [@test] plugins/air/tests/integration/vm-contract/lane_documents.rs (`every_line_of_the_remote_project_skip_list_names_a_scenario_of_the_jar_and_the_issue_of_its_cause`)

### Requirement: The lane-daemon verb: A live run has no remote project

A live run with an access MUST be refused.

#### Scenario: The caller asks for both
- **WHEN** the caller asks for both
- **THEN** a live run with an access is refused `lane_context_input`, before a command reaches the remote container. A
  live run seeds the home and the project of its IDE on the machine of the IDE.
  [@test] community/tools/vm/crates/avl-guest/src/lane/live/tests.rs (`a_live_context_names_no_fake_registry_and_no_codex_mock`)
