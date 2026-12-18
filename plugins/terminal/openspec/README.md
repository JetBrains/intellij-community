# Terminal specs

The specs in this root state the contracts of the Terminal plugin. The decisions behind them are the designs of the
archived changes.
This folder is an OpenSpec root. Each spec is `specs/<capability>/spec.md`, and a change of a contract goes through
`changes/<change>/`.
The format and the change workflow are in [`SPEC_GUIDE.md`](../../../.ai/spec/SPEC_GUIDE.md), section "OpenSpec
roots". The `openspec` skill gives the steps of a change, and [`config.yaml`](config.yaml) gives the rules of this
root. This file adds what is specific to the Terminal.
The Ultimate-only part of the Terminal has its own root, `plugins/terminal/openspec/` of the Ultimate repository.

## The work of a task

- A research goes to `docs/research/<name>/` of the plugin, and git ignores it. A research can serve more than one
  change, so it is not a file of a change. The Ultimate-only areas use `plugins/terminal/docs/research/`.
- A review is the output of the review agent. A review file goes to `docs/reviews/`, and git ignores it too.
- The plan is the `tasks.md` of the change. No artifact of a change links a research or a review.
- Before each step of a change, run `instructions <artifact> --change <id>`, `instructions apply --change <id>` or
  `instructions archive --change <id>`. They print the rules and the guidance of the root for that step.
- An intermediate commit of a task can hold the active change. The push holds its archive, so `master` has no
  active change.
- A change of one commit archives in that commit. A change of several commits archives in its own last commit,
  apart from the code.
- The archive keeps only `.openspec.yaml` and `design.md`. Before the archive, answer the questions of
  [After a task](#after-a-task) for the research, the review and the other files.

## The docs gate

Run `bun plugins/terminal/docs/scripts/checks.ts` from the repository root after each edit of a spec, a design, a
`config.yaml`, an `AGENTS.md` or this file, and after a move or a rename of a target or a test. Before a push, run `./community/tools/bt.cmd //plugins/terminal/docs:docs-site_test`. Both
need an Ultimate checkout.

The Safe Push check of the Terminal tests also runs the gate, for a change in `community/plugins/terminal`,
`plugins/terminal`, `remote-dev/terminal` or `remote-dev/cwm-guest/plugins/terminal`. A change of only an
`AGENTS.md`, a README or a Markdown file in `docs/` does not start that check. A change of the docs-site kernel or of
`tools/openspec` does not start it either. After such a change, run the gate yourself.

## After a task

Before the push, ask these questions, also for a task with no change:

| Question | Home |
| --- | --- |
| Did I learn a non-obvious fact about one declaration? | Its KDoc |
| Does the task make a behavior observable that no requirement states? | A delta of the change |
| Did I reject an obvious approach for a reason that the next developer can miss? | An alternative under its decision in the design |
| Is the rest the story of this task? | The commit message |

## Path conventions

A `targets` entry, a `[@test]` path and a `// @spec` backlink are from the repository root, for example
`community/plugins/terminal/src/org/jetbrains/plugins/terminal/TerminalProcessConnector.kt`.
The archive copies the text of a delta into its main spec, two folders up, so a path relative to the spec would break.
A markdown link stays relative to the spec file. A delta writes it from the folder of its main spec.

| Location | Link from `specs/<capability>/spec.md` |
|---|---|
| Another spec of this root | `../<capability>/spec.md` |
| A file of the plugin | `../../../<file>` |
| An archived decision | `../../changes/archive/<YYYY-MM-DD>-<id>/design.md` |
| A decision of an archived design | `../../changes/archive/<YYYY-MM-DD>-<id>/design.md#<the-slug-of-its-heading>`. The slug of D3 starts with `d3-`. |

## The specs

| Spec | Contract |
|---|---|
| [`clipboard-protocols`](specs/clipboard-protocols/spec.md) | A program in a Reworked terminal tab writes the clipboard of the user with OSC 52, OSC 1337 `Copy` or OSC 5522. |
| [`hyperlinks`](specs/hyperlinks/spec.md) | A plugin opens the file of a clicked file hyperlink of a Reworked terminal in place of the terminal. |
| [`persistent-sessions`](specs/persistent-sessions/spec.md) | The backend keeps the shell process of a Reworked terminal tab in Remote Development, and a client attaches to it. |
| [`settings`](specs/settings/spec.md) | The start options of a terminal tab in a workspace: their default values, their storage, their trust and the Settings window. |
| [`startup`](specs/startup/spec.md) | Where and with which shell the process of a new terminal tab starts, for each entry point, in a project and in a JetBrains Focus workspace. |
| [`startup-metrics`](specs/startup-metrics/spec.md) | The times from the user action that opens a Reworked terminal tab to its startup events, in FUS and in two OpenTelemetry spans. |
| [`typeahead`](specs/typeahead/spec.md) | V3 activation, buffer isolation, and primary trailing spaces. Its scenario catalog compares the source targets with current behavior and gaps. |

The other areas of the Terminal have no spec yet.
