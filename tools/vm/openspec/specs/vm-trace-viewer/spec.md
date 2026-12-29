---
name: vm-trace-viewer
description: Requirements for the local server of scenario traces and for the planner that says what to run to record new ones.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-trace/**
  - community/tools/vm/crates/air-trace/**
  - community/tools/vm/crates/avl-host-sys/src/viewer.rs
  - community/tools/trace.cmd
---

# vm-trace-viewer

Status: Draft
Date: 2026-12-29

## Purpose

`air-trace serve` shows the trace bundles of this machine, of a VM run and of a TeamCity build in the Air docs site.
`air-trace plan` says what to run to record a new bundle. [Trace bundle](../vm-trace-bundle/spec.md) specifies the
bundle that they read.

## Concepts

The Runs page and the run page are in
[`air-docs-recorded-runs`](../../../../../../plugins/air/openspec/specs/air-docs-recorded-runs/spec.md#runs-page).
The trace page is in [`air-docs-trace-page`](../../../../../../plugins/air/openspec/specs/air-docs-trace-page/spec.md).

## Requirements

### Requirement: The server: The server is local

`air-trace serve` MUST answer only requests addressed to a loopback name.

#### Scenario: A page of another site sends a request
- **WHEN** a page of another site sends a request
- **THEN** `air-trace serve` listens on `127.0.0.1:7357` unless told otherwise. It answers only requests addressed to a
  loopback name, and refuses a request the browser marks as cross-site.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs

### Requirement: The server: The default roots cover the runs

The server MUST look in the testlogs, the pulled zips and the exported zips by default.

#### Scenario: The caller adds a root or drops the defaults
- **WHEN** the caller adds a root or drops the defaults
- **THEN** by default it looks in the Air lanes' `bazel-testlogs` and in the controller's pulled zips. `--root` adds a
  place, and `--no-default-roots` drops the defaults.
- **AND** the defaults include the export directory of the checkout, `out/air/vm-export/runs`. A run of another host
  exports its zips there with `AIR_VM_EXPORT`, and `bd-host` copies them back.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs (`the_default_roots_find_the_exported_zips_of_the_checkout`)
  [@test] community/tools/vm/crates/avl-vm/src/daemon/export/tests.rs

### Requirement: The server: A zip in a zip is read

Discovery MUST extract an inner zip once and read it one level deep.

#### Scenario: The inner zip is valid, too large, or broken
- **WHEN** the inner zip is valid, too large, or broken
- **THEN** a zip entry that ends in `.zip` and lies outside every bundle is an inner zip. Discovery extracts it once
  into the cache and reads it as a zip, one level deep. Its bundles name the container `<outer>!/<entry>`, and the
  server serves them from the extraction. A planner without a cache extracts into a temporary directory. An inner zip
  over 1 GiB, or longer than its declared size, is refused. An inner zip that does not read is a problem of its root,
  and it leaves no extraction behind.
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs (`a_zip_inside_a_zip_is_extracted_once_and_read_as_a_zip`)
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs (`an_inner_zip_that_does_not_read_is_reported_and_leaves_nothing`)
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs (`a_zip_inside_a_bundle_is_not_opened`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/bundles.rs (`a_zip_inside_a_zip_is_served_from_its_extraction`)

### Requirement: The server: A TeamCity build is a root

`--teamcity` MUST make each resolved build a root with its origin.

#### Scenario: The build resolves, or does not
- **WHEN** the build resolves, or does not
- **THEN** `--teamcity <build id or URL>` resolves a build through the REST API, a composite build to the builds that
  ran under it. It downloads the `bazel.logs.zip` of each once into the cache, as `tc-<server hash>-<build id>/`. Each
  zip is a root with an `origin`: the name of the build configuration, the build id and the page. Each bundle and run of
  the listing carries it. A build that does not resolve or download is a root with its error, and the other builds still
  serve. `TEAMCITY_TOKEN` goes to the server of `--teamcity-url` only, through `curl`. For another server, or without
  the token, the TeamCity CLI signs the request. A server is `https`, or `http` on a loopback host. `--teamcity` refuses
  `--detach`.
  [@test] community/tools/vm/crates/air-trace/src/serve/teamcity/tests.rs
  [@test] community/tools/vm/crates/avl-trace-tools/src/discover/tests.rs (`the_origin_of_a_root_is_on_each_of_its_bundles`)

### Requirement: The server: A scenario zip is found

The server MUST find the iteration zips and the scenario zips of the controller.

#### Scenario: A zip arrives while the server runs
- **WHEN** a zip arrives while the server runs
- **THEN** the controller's pulled zips are the iteration zips under `workers/*/reports/*/traces/` and the scenario zips
  under `runs/*/traces/*/`. A scenario zip has the bundle id that the controller's `traceReady` names, and a zip that
  arrives while the server runs is announced.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/scans.rs (`the_vm_runs_root_finds_per_scenario_zips`)

### Requirement: The server: A bundle has a stable id

A bundle MUST have a stable opaque id.

#### Scenario: The server restarts
- **WHEN** the server restarts
- **THEN** `GET /__air/runs` answers every bundle found, grouped by run, and the state of each root. A bundle has a
  stable opaque id, so a viewer URL survives a restart.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs

### Requirement: The server: A journal gives a summary

`GET /__air/runs` MUST answer one summary for each journal.

#### Scenario: A run runs, ends, or stops
- **WHEN** a run runs, ends, or stops
- **THEN** `GET /__air/runs` also answers `controllerRuns`: one summary for each journal under `runs/*/events.ndjson`,
  newest first. A summary has the command line, the start, the passed and failed tests, the traces, and the exit. A run
  without `runFinished` is running, and it is stopped after an hour with no record.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/journals.rs (`controller_runs_are_listed_from_their_journals`)

### Requirement: The server: A run answers from an offset

The run route MUST answer the records of a journal from the offset on.

#### Scenario: The offset is inside, past the end, or the journal is a link
- **WHEN** the offset is inside, past the end, or the journal is a link
- **THEN** `GET /__air/run/<runId>?from=<offset>` answers the run's summary and the complete records of its journal from
  the byte offset on, with the offset to ask for next. An offset past the end reads from the start again. A run id is
  one path component, and a journal linked out of the runs directory is 403.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/journals.rs (`the_run_route_answers_the_journal_from_an_offset`)

### Requirement: The server: A file is served by range

The bundle route MUST serve one file with `Range`.

#### Scenario: The viewer seeks in a video, and the bundle grows
- **WHEN** the viewer seeks in a video, and the bundle grows
- **THEN** `GET /__air/bundle/<id>/<path>` serves one file with `Range`
- **AND** `GET /__air/events` sends `ready`, `runs-changed` and `bundle-append` as Server-Sent Events. A `bundle-append`
  event names its bundle and its file, and carries complete lines only.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs

### Requirement: The server: A grown journal is announced

The event stream MUST send `run-appended` when a journal grows.

#### Scenario: A journal grows, or a run appears
- **WHEN** a journal grows, or a run appears
- **THEN** `GET /__air/events` sends `run-appended` with `{runId}` when a run's journal grows, and when a new run
  appears. The watcher follows the runs directory, the directory of each running run, and each run directory without a
  journal. A record that changes a count also changes the listing, and `runs-changed` follows.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/journals.rs (`run_appended_is_sent_when_a_journal_grows`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/scans.rs (`a_run_directory_seen_before_its_journal_is_watched`)

### Requirement: The server: A lost event loses no run

A new run MUST be announced without its file event.

#### Scenario: The watcher is late, or drops events
- **WHEN** the watcher is late, or drops events
- **THEN** a file event can come late or not at all. The server reads the runs directory every second, so a new run is
  announced without its event. A watcher that dropped events sends a rescan notice, and the notice starts a scan.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/scans.rs (`a_new_run_is_announced_without_a_file_event`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/scans.rs (`a_rescan_notice_of_the_watcher_starts_a_scan`)

### Requirement: The server: The plan route answers the planner

The plan route MUST answer the result of the planner.

#### Scenario: The user sends a text, or drops a file
- **WHEN** the user sends a text, or drops a file
- **THEN** `POST /__air/plan` answers the planner's result for `{text}`, or for a dropped file whose bytes are the body
  and whose name is `?fileName=`. It adds the bundles of the server's listing for the scenarios the plan names, newest
  first.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs

### Requirement: The server: A wrong plan request has a code

A refused plan request MUST have a message and a code.

#### Scenario: The request does not read, or no plan can be made
- **WHEN** the request does not read, or no plan can be made
- **THEN** `POST /__air/plan` answers 400 for a request that it cannot read, and 422 for a plan that it cannot make.
  Both answers are `{error, code}`. `error` is the message, and the viewer shows it. `code` is
  `plan_request_unreadable`, `no_checkout` or `plan_failed`.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/plans.rs (`plan_joins_the_resolved_scenarios_with_the_bundles_on_disk`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/plans.rs (`plan_outside_a_checkout_is_refused_with_its_code`)

### Requirement: The server: One transcript holds the contract

The routes that the viewer reads MUST keep the recorded contract.

#### Scenario: The server and the site read the transcript
- **WHEN** the server and the site read the transcript
- **THEN** the routes that the viewer reads keep one contract, the file `serve-transcript.json` of the trace testdata.
  It holds the request, the status, the headers and the shape of the answer of each route. It also holds the first
  frames of the event stream. A test of the server and a test of the site both read it.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/routes.rs (`the_routes_answer_what_the_site_reads`)
  [@test] plugins/air/docs/src/trace/runJournal.test.ts (`the runs, one run and one bundle carry the fields the site reads`)

### Requirement: The server: The server has the site

`/air/` MUST serve the built docs site.

#### Scenario: The browser opens `/`
- **WHEN** the browser opens `/`
- **THEN** `/air/` serves the built docs site from `out/air-site`, with the single-page fallback. `/` redirects to
  `/air/runs`.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs

### Requirement: The server: An old site is built

The server MUST build the default site once when it is missing or old.

#### Scenario: The site is missing, current, or fails to build
- **WHEN** the site is missing, current, or fails to build
- **THEN** the default site needs a build when it is missing, or older than the newest file under
  `plugins/air/docs/src`. The server then runs `pnpm --dir plugins/air/docs build` once, in the background, with its
  output in its log. The placeholder page says that the site is building, and loads again. After a failure it says why,
  with the last lines of the build.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/site.rs (`the_site_is_built_once_while_the_placeholder_says_so`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/site.rs (`a_failed_site_build_says_why`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/site.rs (`a_current_site_is_not_built`)

### Requirement: The server: A header names the server

Every answer MUST carry the header `X-Air-Trace: serve`.

#### Scenario: Another tool probes the port
- **WHEN** another tool probes the port
- **THEN** every answer carries the header `X-Air-Trace: serve`. `avl_host_sys::viewer::probe_viewer` sends one `HEAD`
  of `/__air/runs` and knows the server by that header.
  [@test] community/tools/vm/crates/avl-host-sys/src/viewer/tests.rs (`the_probe_knows_the_viewer_by_its_header`)

### Requirement: The server: A detached server starts once

`--detach` MUST start a server only when none answers on the port.

#### Scenario: A server runs, or none does
- **WHEN** a server runs, or none does
- **THEN** `air-trace serve --detach` exits 0 at once when a server answers on the port. Otherwise it starts the same
  program again in a new session and exits 0 when the new server answers, within 30 s. The detached server writes to
  `<runtime root>/viewer/serve.log` and keeps its process id in `serve.pid` beside it while it listens. `--detach` needs
  a fixed port. The controller makes the same start of `trace.cmd serve`, with the same arguments, and does not wait for
  it.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service.rs (`detach_starts_one_server_that_stops_when_idle`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service.rs (`detach_needs_a_fixed_port`)
  [@test] community/tools/vm/crates/avl-host-sys/src/viewer/tests.rs (`the_controllers_start_is_the_wrapper_with_the_detached_arguments`)

### Requirement: The server: An idle server stops

A server MUST stop after its idle time with no request and no open stream.

#### Scenario: The server is idle, or a stream is open
- **WHEN** the server is idle, or a stream is open
- **THEN** `--idle-exit DURATION` stops the server after that long with no request in progress and no open event stream.
  It is 30 minutes with `--detach`, and 0, which never stops, without it.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service/idle.rs (`the_server_stops_when_idle_but_not_while_a_stream_is_open`)
  [@test] community/tools/vm/crates/air-trace/src/serve/tests/service.rs (`detach_starts_one_server_that_stops_when_idle`)

### Requirement: The server: One owner has the URLs

`avl-trace` MUST own the URLs of the viewer.

#### Scenario: The controller prints a URL
- **WHEN** the controller prints a URL
- **THEN** `avl-trace` owns the viewer's URLs: `runs_url`, `run_url` and `viewer_url`. The site's route table spells the
  same paths, and a test on each side pins the same literals.
  [@test] community/tools/vm/crates/avl-trace-tools/src/viewer/tests.rs (`the_viewer_urls_are_the_site_routes`)
  [@test] plugins/air/docs/src/viewerUrls.test.ts (`the controller prints the routes of the site`)

### Requirement: The server: A path stays in its root

Every served path MUST be inside the roots after its links are resolved.

#### Scenario: The path has `..`, or a link leaves the bundle
- **WHEN** the path has `..`, or a link leaves the bundle
- **THEN** every served path is checked against the roots after its links are resolved. Anything outside them is 403, a
  `..` or a link out of a bundle included.
  [@test] community/tools/vm/crates/air-trace/src/serve/tests.rs

### Requirement: The planner: One resolver plans

The command and the route MUST call one resolver.

#### Scenario: The input is a bundle, a file, a report or a name
- **WHEN** the input is a bundle, a file, a report or a name
- **THEN** `air-trace plan INPUT...` and `POST /__air/plan` call one resolver, so both give the same answer.
- **AND** an input is a bundle, a `flow-*.txt`, a flow profile, a JUnit `test.xml`, or a `vm.cmd` report. It may also be
  a source path, a file name, or a name.
- **AND** a name is a class, a flow id, a suite, a scenario, or a step, operation or check id from a program
- **AND** a source path is joined through the same code `vm.cmd suites` uses. Its unmapped reason is that code's reason,
  verbatim.
- **AND** a failed JUnit case maps to its scenario. A report maps its failures first, and its reproduce list only for
  classes no failure named.
- **AND** the answer is the scenarios per lane, the bundles the input is or names, and the commands. It also holds the
  bundles on this machine for those scenarios. The VM run comes first, and the host `bt.cmd` run is marked as taking the
  user's screen.
  [@test] community/tools/vm/crates/air-trace/src/plan/tests.rs

### Requirement: The planner: A VM line takes its own lease

Each VM line MUST be one `vm.cmd run` that takes its own lease.

#### Scenario: The plan names a VM lane
- **WHEN** the plan names a VM lane
- **THEN** each VM line is one `vm.cmd run` that takes its own lease, so the answer spells no lease script. A GUI-chat
  line names `--backend parallels`, because that lane runs on the guest the user chose.
  [@test] community/tools/vm/crates/air-trace/src/plan/tests.rs

### Requirement: The planner: A plan lists its bundles

`air-trace plan` MUST list the bundles of its scenarios newest first.

#### Scenario: The roots have bundles, or a root does not read
- **WHEN** the roots have bundles, or a root does not read
- **THEN** `air-trace plan` looks for the bundles of its scenarios in the server's default roots. `--root` adds a place,
  and `--no-default-roots` drops the defaults. It lists them newest first, as the planner route does. A root it cannot
  read in full becomes a note.
- **AND** the planner reads a bundle with the server's reader, so the bundle has the same name, status and id in both.
  An archive that a report names and this machine does not hold is `missing`.
  [@test] community/tools/vm/crates/air-trace/src/plan/tests.rs

### Requirement: The planner: A class runs whole

A plan for one scenario of a class MUST say that both runners select the class.

#### Scenario: The class has several scenarios
- **WHEN** the class has several scenarios
- **THEN** a plan for one scenario of a class that runs several says so. Both runners select a whole class.
  [@test] community/tools/vm/crates/air-trace/src/plan/tests.rs

### Requirement: The planner: A costly lane has a warning

The planner MUST plan an explicit-only lane only when its own class names it.

#### Scenario: The input names a class of the lane
- **WHEN** the input names a class of the lane
- **THEN** the planner plans a suite of an explicit-only lane when its own class names it. Its warning names the cost of
  the lane. Each scenario of `ui-live` spends a billed turn, and another lane runs only when a caller names it. The live
  lane gets the piped guest run and no host line, because a host refuses the live lane.
  [@test] community/tools/vm/crates/air-trace/src/plan/tests/classes.rs (`an_explicit_only_class_plans_the_piped_guest_run_and_no_host_run_of_the_live_lane`)

### Requirement: The planner: The planner starts no run

The planner MUST answer commands and never start a run.

#### Scenario: The planner reaches something, or nothing
- **WHEN** the planner reaches something, or nothing
- **THEN** the planner answers commands and never starts a run. The exit is 0 when it reached something, 3 when it
  reached nothing, 2 for usage, and 1 for an unreadable checkout.
  [@test] community/tools/vm/crates/air-trace/src/plan/tests.rs

### Requirement: The planner: One table has the lanes

The planner and the controller MUST read the UI lanes from one table.

#### Scenario: A lane changes
- **WHEN** a lane changes
- **THEN** the planner and the controller read the UI lanes and their test labels from one table. That table reads them
  from bt's lane table. Neither tool keeps a list of lanes of its own. Neither table names a JUnit tag, because the lane
  daemon selects the documents of a lane by its name.
  [@test] community/tools/vm/crates/avl-affected/src/lanes/tests.rs
  [@test] community/tools/bt/crates/bt-core/src/lanes/tests.rs
  [@test] community/tools/vm/crates/avl-vm/src/lane/lanes/tests.rs
