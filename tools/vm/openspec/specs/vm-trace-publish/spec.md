---
name: vm-trace-publish
description: Requirements for the way of a trace bundle from its recorder to its reader — the pack, the pull from a VM guest, and the publication on TeamCity.
style: openspec-1
targets:
  - community/tools/vm/crates/air-trace/**
  - community/tools/vm/crates/avl-guest/src/tracepack.rs
  - community/tools/vm/crates/avl-guest/src/cli.rs
  - community/tools/vm/crates/avl-vm/src/daemon/iterate.rs
  - community/tools/vm/crates/avl-vm/src/daemon/traces.rs
  - community/tools/vm/crates/avl-vm/src/daemon/verdict.rs
  - community/tools/vm/crates/avl-base/src/plain.rs
  - community/tools/vm/crates/avl-report/src/report.rs
  - community/tools/vm/crates/avl-wire/src/report.rs
  - community/tools/vm/crates/avl-vm/src/worker/docker.rs
  - community/tools/trace.cmd
---

# vm-trace-publish

Status: Draft
Date: 2026-12-29

## Purpose

A trace bundle leaves the place where its recorder wrote it as a zip. The controller pulls the finished bundles from a
guest while the iteration runs. On TeamCity, `air-trace teamcity-publish` gives each test the link to its trace.
[Trace bundle](../vm-trace-bundle/spec.md) specifies the bundle.

## Requirements

### Requirement: Packing and the VM pull: A pack is deterministic

`air-trace pack` MUST write a deterministic zip of every bundle under a directory.

#### Scenario: The same directory is packed twice
- **WHEN** the same directory is packed twice
- **THEN** `air-trace pack SOURCE DEST` writes a deterministic zip of every bundle under a directory. Entries are in
  byte order with one fixed time and mode.
- **AND** Compressed media are stored, and everything else is deflated. A stored entry sits at one offset, so a server
  answers a byte range straight out of the zip.
  [@test] community/tools/vm/crates/avl-trace-tools/src/pack/tests.rs

### Requirement: Packing and the VM pull: A pack keeps the Allure results

A pack MUST keep the Allure result of each bundle that it packs.

#### Scenario: The pack takes all bundles, or a selection
- **WHEN** the pack takes all bundles, or a selection
- **THEN** a pack keeps the `allure-results` directory of each run that has one. A pack that selects bundles keeps the
  result of each bundle it packs and the files that the result names. A result that it cannot read is skipped, and the
  report names it.
  [@test] community/tools/vm/crates/avl-trace-tools/src/pack/tests.rs (`a_pack_keeps_the_allure_results_of_its_bundles`)

### Requirement: Packing and the VM pull: A late result leaves with its bundle

A pack MUST list each `allure-results` directory after it walks the tree.

#### Scenario: The recorder writes a result during the walk
- **WHEN** the recorder writes a result during the walk
- **THEN** a pack lists each `allure-results` directory after it walks the tree. So a finished bundle leaves with its
  result, also when the recorder writes the result while the pack walks the tree.
  [@test] community/tools/vm/crates/avl-trace-tools/src/pack/tests.rs (`a_result_written_during_the_walk_leaves_with_its_bundle`)

### Requirement: Packing and the VM pull: A ledger names the packed bundles

The guest MUST pack only the bundles that its ledger does not name.

#### Scenario: The guest packs twice, with and without `--all`
- **WHEN** the guest packs twice, with and without `--all`
- **THEN** the guest agent's `trace-pack-ready <sourceDir> <destinationZip> <ledger> [--all]` verb runs the code of
  `air-trace pack` on the guest. It packs only the bundles that the ledger does not name. Without `--all` it packs only
  the finished bundles, the ones with a manifest. It packs the Allure result of each bundle that has one with the
  bundle. It adds each packed bundle to the ledger, and it writes no zip when nothing is new.
  [@test] community/tools/vm/crates/avl-guest/src/tracepack/tests.rs (`trace_pack_ready_packs_each_finished_bundle_once`)
  [@test] community/tools/vm/crates/avl-guest/src/tracepack/tests.rs (`trace_pack_ready_packs_the_allure_result_with_its_bundle`)

### Requirement: Packing and the VM pull: The controller pulls while it runs

The controller MUST pull the finished traces while the iteration runs.

#### Scenario: A test ends, or the iteration ends
- **WHEN** a test ends, or the iteration ends
- **THEN** the controller pulls the finished traces while the iteration runs. After each test that ends, it asks the
  guest for the bundles that finished since the last pull. The last pull of an iteration uses `--all`, so a bundle whose
  recorder never finished it also arrives. One pull runs at a time, and the daemon's stream never waits for a pull.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs

### Requirement: Packing and the VM pull: A report names each archive

The report MUST name each pulled zip with its bundles.

#### Scenario: A pull arrives, or fails
- **WHEN** a pull arrives, or fails
- **THEN** each pull is `<RuntimeRoot>/runs/<runId>/traces/<iterationId>/<NNN>.zip`. The report's `traceArchives` names
  each zip with its bundles, and each bundle carries the viewer's id. The controller publishes one `traceReady` record
  for each bundle when it arrives.
- **AND** the plain verdict of `run` and `shard` ends with the traces block. Its first line counts the scenarios, the
  ones that did not pass, and the ones with a video. Then each scenario that did not pass has one line. The block names
  at most 10 scenarios.
- **AND** every pack or pull failure becomes the report's `tracesError` and never changes the verdict. The zips that
  arrived before the failure stay in `traceArchives`.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests.rs
  [@test] community/tools/vm/crates/avl-wire/src/report/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/daemon/command/tests.rs
  [@test] community/tools/vm/crates/avl-base/src/plain/tests.rs

### Requirement: Packing and the VM pull: A trace failure comes first

The first `traceFailed` record MUST come first in `tracesError`.

#### Scenario: The daemon lost a trace
- **WHEN** the daemon lost a trace
- **THEN** the reason of the daemon's first `traceFailed` record comes first in `tracesError`, before a pack or pull
  failure. It never changes the verdict either.
  [@test] community/tools/vm/crates/avl-vm/src/daemon/iterate/tests/evidence.rs (`a_trace_failure_of_the_daemon_is_the_traces_error_of_an_iteration_without_traces`)

### Requirement: Packing and the VM pull: A Linux worker records video

The recorder MUST carry its own video encoder on Linux.

#### Scenario: The guest has no encoder
- **WHEN** the guest has no encoder
- **THEN** the Linux guest installs no video encoder. The recorder carries its own, so a Linux worker records video.
  [@test] community/tools/vm/crates/avl-vm/src/worker/docker/tests.rs

### Requirement: Packing and the VM pull: A bundle has a zip of its own

One bundle of a zip MUST pack into a zip of its own.

#### Scenario: The media are deflated, or an entry has `..`
- **WHEN** the media are deflated, or an entry has `..`
- **THEN** one bundle of a zip packs into a zip of its own, with the bundle at the top. Its entries are inflated and
  written as a pack writes them, so a video that Bazel deflated is stored again. An entry name with `..` refuses the
  pack.
  [@test] community/tools/vm/crates/avl-trace-tools/src/pack/tests.rs (`one_bundle_of_a_zip_is_packed_with_its_media_stored`)

### Requirement: Packing and the VM pull: A test links its trace

`air-trace teamcity-publish` MUST name the trace of each test.

#### Scenario: The testlogs have bundles, labeled cases, or none
- **WHEN** the testlogs have bundles, labeled cases, or none
- **THEN** `air-trace teamcity-publish` is the step after `bazel test` on TeamCity. It reads each `test.xml` under the
  testlogs, and the bundles of `test.outputs/air-traces/` and `test.outputs/outputs.zip` beside it. Each bundle becomes
  the zip `<lane>/<runId>/<TestClass>/<scenario>.zip` of the archive `air-traces.zip`. The lane is the Bazel target with
  its shard directory. The step prints the `testMetadata` of the test: the `link` named `trace viewer`, and the
  `artifact` named `trace`, `air-traces.zip!/<lane>/<runId>/<TestClass>/<scenario>.zip`. The test name is
  `<classname>.<name>` of the XML beside the bundle, and the messages carry no flow. A bundle names its scenario without
  the case label of its run. The XML can have no case of the name of the scenario. Then its case `<scenario> [<label>]`
  names the test. Two bundles whose names sanitize to one file get `<scenario>.zip` and `<scenario>.2.zip`, and stderr
  says so. Testlogs without bundles print nothing and write nothing.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_bundles_of_the_testlogs_are_published_with_the_metadata_of_their_tests`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`testlogs_without_bundles_print_nothing`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`a_published_trace_names_the_case_of_its_own_xml`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`a_published_trace_names_the_labeled_case_of_its_xml`)

### Requirement: Packing and the VM pull: One archive holds the traces

The step MUST publish one archive artifact with no target.

#### Scenario: The step runs twice on one tree
- **WHEN** the step runs twice on one tree
- **THEN** the step publishes one archive artifact, `air-traces.zip`, with no target, so TeamCity keeps it as it is.
  TeamCity redirects a loose artifact to a signed address, where a sibling file is refused. It serves an entry of an
  archive itself, with byte ranges. The archive holds `runs.json`, then each bundle zip in the order of the metadata. It
  holds no viewer page. The listing is deflated, and the zips are stored. Each entry has one time and one mode, so two
  publishes of one testlogs tree write one archive. No bundle zip is a loose artifact.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`on_team_city_the_listing_names_the_build_and_each_test_links_its_trace`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_bundles_of_the_testlogs_are_published_with_the_metadata_of_their_tests`)
  [@test] community/tools/vm/crates/avl-trace-tools/src/pack/tests.rs (`an_archive_keeps_its_order_and_stores_its_zips`)

### Requirement: Packing and the VM pull: The archive names the reached suites

The archive MUST name the suites that each commit of the build reaches.

#### Scenario: The build has changed files, none, or an unreadable list
- **WHEN** the build has changed files, none, or an unreadable list
- **THEN** on TeamCity the archive also holds `affected.json`, after `runs.json`. The step reads the changed files of
  the build from the file of `teamcity.build.changedFiles.file`. Each line is `<path>:<change type>:<revision>`, and a
  file of a personal patch has the revision `<personal>`. The step groups the files by revision, in the order of the
  file. It joins the paths of each commit on the checkout of the build. The checkout is `--repo`, else
  `teamcity.build.checkoutDir`, else `BUILD_WORKSPACE_DIRECTORY`. The join is the one of `vm.cmd suites`, and the
  document keeps its words. The document is `{schema: 1, revision, commits}`, with the revision of the build. Each
  commit holds its `revision` and its `paths`, each with its `change` type. Its `reached` suites carry `suite`,
  `testClassName`, the catalog `lane` and `via`. Its `unmapped` paths carry the `reason` of the join. A build without
  changed files has no `affected.json`. A build that names no such file and a file that does not read are warnings. A
  line of another format, a build without `build.vcs.number` and a refusal of the join are warnings too. The rest still
  publishes.
  [@test] community/tools/vm/crates/air-trace/src/publish/affected/tests.rs (`each_commit_names_the_suites_that_its_files_reach`)
  [@test] community/tools/vm/crates/air-trace/src/publish/affected/tests.rs (`the_changed_files_read_as_team_city_writes_them`)
  [@test] community/tools/vm/crates/air-trace/src/publish/affected/tests.rs (`a_build_without_its_changed_files_says_why_it_has_no_document`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_archive_holds_what_the_changed_files_reach_after_the_listing`)

### Requirement: Packing and the VM pull: The packed bundles leave the testlogs

The step MUST remove each bundle that the published archive holds whole.

#### Scenario: The step runs on TeamCity or elsewhere
- **WHEN** the step runs on TeamCity or elsewhere
- **THEN** once `air-traces.zip` is written and published, the step removes from the testlogs each bundle directory that
  the archive holds. TeamCity packs the testlogs into `bazel.logs.zip` at the end of the build, which would hold the
  bundles a second time. A directory goes only when it is a directory and no link. Its real path must be inside
  `test.outputs/air-traces` of its test, inside its testlogs. A directory stays when its zip lacks a part of it, such as
  a link to a directory or a broken link. Only a temporary `.partial` file of a recorder may go without a copy. A run or
  class directory that the removal empties goes too. The other outputs stay: `outputs.zip`, the evidence of the lane,
  and the Allure results. A test of an earlier build is not published, so its bundles stay. One stderr line says the
  count and the bytes of the removed files. A file with another hard link frees no disk space, but it leaves the
  testlogs. A directory that does not go is a warning. On TeamCity the step always removes. Elsewhere it removes only
  with `--remove-packed`, so the local Bazel outputs stay.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_packed_bundles_leave_the_testlogs_once_the_archive_is_published`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`a_packed_directory_outside_the_traces_or_behind_a_link_stays`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`a_bundle_that_its_zip_does_not_hold_whole_stays_in_the_testlogs`)
  [@test] community/tools/vm/crates/air-trace/tests/cli.rs (`teamcity_publish_removes_the_packed_bundles_on_team_city_or_when_asked`)

### Requirement: Packing and the VM pull: A failure shows in the Tests tab

The step MUST publish the last picture and the video of a failed scenario.

#### Scenario: A scenario fails, or passes
- **WHEN** a scenario fails, or passes
- **THEN** for a failed scenario only, the step also publishes two loose files, so the Tests tab of TeamCity shows them.
  They are `air-traces-failed/<lane>/<runId>/<TestClass>/<scenario>/failure.<ext>`, the last picture in its format, and
  `…/video.mp4`, when the bundle has a video. The `image` named `failure` and the `video` named `video` of the test name
  them. A file that does not copy out of the bundle zip is a warning.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_bundles_of_the_testlogs_are_published_with_the_metadata_of_their_tests`)

### Requirement: Packing and the VM pull: The step never fails a build

The step MUST NOT turn a build red.

#### Scenario: The testlogs are missing or do not read
- **WHEN** the testlogs are missing or do not read
- **THEN** the step never turns a build red. Each problem is a line on stderr and a `message` with the status `WARNING`
  on stdout. A problem is no testlogs, a missing testlogs directory, or an output that does not read. A bundle that does
  not pack and build properties that do not read are problems too. The rest still publishes, and the exit is 0. Only a
  usage error of the command line exits 2.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`testlogs_without_bundles_print_nothing`)
  [@test] community/tools/vm/crates/air-trace/tests/cli.rs (`teamcity_publish_answers_0_without_testlogs_and_2_for_a_usage_error`)
  [@test] community/tools/vm/crates/avl-report/src/teamcity/tests.rs (`a_warning_is_a_message_with_the_warning_status`)

### Requirement: Packing and the VM pull: The testlogs are found

The step MUST find the testlogs of every configuration without `--testlogs`.

#### Scenario: `bazel run` starts the binary
- **WHEN** `bazel run` starts the binary
- **THEN** without `--testlogs`, the step reads every `bazel-out/<configuration>/testlogs` of the `bazel-out` that holds
  the real file of its binary. `bazel run` starts the binary through links into the `-opt` configuration, and the tests
  write their logs into another configuration.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_testlogs_are_found_beside_the_binary_that_bazel_run_starts`)

### Requirement: Packing and the VM pull: An earlier test is skipped

The step MUST publish only a test of this build.

#### Scenario: The testlogs hold an earlier test, or no start is known
- **WHEN** the testlogs hold an earlier test, or no start is known
- **THEN** a TeamCity agent keeps its checkout and its Bazel output base across builds. So the testlogs can hold the
  tests of an earlier build, which this build did not run. The step publishes only a test whose `test.xml` is from the
  start of the build or later. The start is `--since`, else the variable `AIR_TRACE_SINCE`, a time of RFC 3339. The
  first step of the build sets it with the clock of the agent. Bazel writes the `test.xml` with the same clock, so no
  skew and no margin apply. The step asks no server. Each skipped test is one line on stderr, and one warning counts
  them. A stronger warning says when no test is left to publish. A value of the variable that does not read is a
  warning, and so is a step on TeamCity without a start. Then every test publishes. Off TeamCity without a start, every
  test publishes with no warning.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_tests_of_an_earlier_build_are_skipped`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_start_of_the_build_is_the_flag_or_the_variable_of_the_first_step`)
  [@test] community/tools/vm/crates/air-trace/tests/cli.rs (`teamcity_publish_takes_the_start_of_the_build_from_air_trace_since`)

### Requirement: Packing and the VM pull: The output holds one run

The step MUST empty its output before it writes.

#### Scenario: The output is its own, or another directory with files
- **WHEN** the output is its own, or another directory with files
- **THEN** before it writes, the step empties its output, so the output holds the files of this run only. It empties the
  default output, and an output that holds its marker file `.air-traces-publish`. It refuses another `--out` that holds
  files, and then publishes nothing.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_output_holds_the_files_of_this_run_only`)

### Requirement: Packing and the VM pull: A path starts at the caller

A relative path MUST be taken from the directory where `bazel run` ran.

#### Scenario: The caller gives a relative path
- **WHEN** the caller gives a relative path
- **THEN** a relative path of `--testlogs` or `--out` is taken from `BUILD_WORKING_DIRECTORY`, the directory where
  `bazel run` ran. It is not taken from the runfiles tree that the program starts in.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`a_relative_path_is_taken_from_the_directory_where_bazel_run_ran`)

### Requirement: Packing and the VM pull: The listing is the one of the server

The listing `runs.json` MUST have the types of `GET /__air/runs`.

#### Scenario: The step writes the archive
- **WHEN** the step writes the archive
- **THEN** the listing `runs.json` of the archive is the listing of `GET /__air/runs`, written with the server's own
  types. Each scenario carries `zip`, the path of its zip relative to `runs.json`. Its `source` is that zip, and its id
  is the id of that zip. `controllerRuns` is empty. Each testlogs directory is one `bazel-testlogs` root. The root
  counts its published bundles, and its problems name each output that did not read and each bundle that did not pack. A
  `zip` is a relative path with no `.` or `..` segment, so it stays in the directory of `runs.json`. Each zip holds its
  bundle at its top.
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`on_team_city_the_listing_names_the_build_and_each_test_links_its_trace`)

### Requirement: Packing and the VM pull: The step builds no viewer

The step MUST build no viewer and start no Bazel.

#### Scenario: The step runs, or gets `--viewer`
- **WHEN** the step runs, or gets `--viewer`
- **THEN** the step builds no viewer, and it needs no node and no pnpm. It never starts a Bazel, on TeamCity or
  elsewhere. `--viewer` is a usage error.
  [@test] community/tools/vm/crates/air-trace/tests/cli.rs (`teamcity_publish_builds_no_viewer_and_starts_no_bazel`)
  [@test] community/tools/vm/crates/air-trace/tests/cli.rs (`teamcity_publish_answers_0_without_testlogs_and_2_for_a_usage_error`)

### Requirement: Packing and the VM pull: The agent files name the build

The step MUST read the build from the property files of the agent.

#### Scenario: The files name the build, or do not
- **WHEN** the files name the build, or do not
- **THEN** on TeamCity, the step reads the build from the agent's property files: `TEAMCITY_BUILD_PROPERTIES_FILE`, and
  the file of the configuration parameters that `teamcity.configuration.properties.file` names. The build gives each run
  and root of `runs.json` its `origin`: the name of the build configuration, the build id and the build page. The server
  is the root of `BUILD_URL` when that is `<root>/build/<build id>`, else `teamcity.serverUrl`. Files that do not name
  the build are a line on stderr, and the listing then names no build.
  [@test] community/tools/vm/crates/air-trace/src/publish/teamcity/tests.rs

### Requirement: Packing and the VM pull: A test links the hosted site

Each test of a build MUST get a link to the trace page of the hosted site.

#### Scenario: The build is known, and the site is the default or another one
- **WHEN** the build is known, and the site is the default or another one
- **THEN** with the build, each test gets a `link` named `trace viewer` to the CI trace page of the hosted site:
  `<site>/ci/<buildId>/trace?zip=<zip>`. The build id is the id of the build that runs the step, and the zip is the path
  of the zip relative to `runs.json`. The zip path is written as `URLSearchParams` writes a value, with each `/` kept.
  The portal of the site reads `air-traces.zip!/runs.json` and `air-traces.zip!/<zip>` of that build from TeamCity.
  After the archive is published, one `message` of the build log names the CI page of the build, `<site>/ci/<buildId>`.
  The site is `--site`, else `AIR_TRACE_SITE`, else `https://ij-void-docs.labs.jb.gg/air`. A staging portal is another
  site. Without the build, no test gets a link, and the build log names no page.
  [@test] community/tools/vm/crates/avl-trace-tools/src/viewer/tests.rs (`the_ci_urls_name_the_build_and_the_zip`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`on_team_city_the_listing_names_the_build_and_each_test_links_its_trace`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_links_open_the_site_that_the_step_names`)
  [@test] community/tools/vm/crates/air-trace/src/publish/tests.rs (`the_bundles_of_the_testlogs_are_published_with_the_metadata_of_their_tests`)
