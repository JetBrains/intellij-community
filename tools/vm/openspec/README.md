# UI-lane decisions

This folder is the OpenSpec root of the UI-lane tooling in `community/tools/vm`. Each spec is `specs/<capability>/spec.md`, and a change of a contract goes through `changes/<change>/`.
A decision is the `design.md` of a change.
After the archive, `changes/archive/<YYYY-MM-DD>-<id>/design.md` keeps the decision. The Air docs site shows it.
The format and the change workflow are in [`SPEC_GUIDE.md`](../../../.ai/spec/SPEC_GUIDE.md#openspec-roots), section "OpenSpec roots". The rules of this root are in [`config.yaml`](config.yaml) and in [`community/tools/vm/AGENTS.md`](../AGENTS.md).

A `targets` entry and a `[@test]` path are from the repository root. A Markdown link stays relative to the spec file.
The IDE side of a UI lane has its specs in the [Air root](../../../../plugins/air/openspec/README.md).
A link into `plugins/air` is dead in a community-only checkout. That is by design, because only the ultimate checkout has the Air area.

## The specs

The change that adds a capability adds its row to this table.

| Spec | Contract |
|---|---|
| [`vm-lane-services`](specs/vm-lane-services/spec.md) | The lane services that a lane IDE talks to instead of production, and the control route of each service. |
| [`vm-trace-bundle`](specs/vm-trace-bundle/spec.md) | The trace bundle that a UI scenario leaves — its files, its manifest, its spans and log records, its Allure result, and the spans of the IDE. |
| [`vm-trace-recorder`](specs/vm-trace-recorder/spec.md) | The recorder of a scenario trace — the lane protocol, the attachments, the capture of the screen, the video and the encoders. |
| [`vm-trace-publish`](specs/vm-trace-publish/spec.md) | The way of a trace bundle from its recorder to its reader — the pack, the pull from a VM guest, and the publication on TeamCity. |
| [`vm-trace-viewer`](specs/vm-trace-viewer/spec.md) | The local server of scenario traces and the planner that says what to run to record new ones. |
| [`vm-lane-suite-selection`](specs/vm-lane-suite-selection/spec.md) | The selection of the UI-lane suites — which suites a changed path, a flow or a suite id reaches, and how a run splits them into lanes. |
| [`vm-lane-daemon-build`](specs/vm-lane-daemon-build/spec.md) | The worker and the build of the lane daemon — the container engine, the inputs and their identities, the runtime descriptor, and the start of the daemon on the guest. |
| [`vm-lane-ide-context`](specs/vm-lane-ide-context/spec.md) | The context of a lane IDE — the identity of the lane, its ports and secrets, and the files that the lane daemon writes before a launch. |
| [`vm-lane-live`](specs/vm-lane-live/spec.md) | The live lane, which drives real agents on the JetBrains Central account of the developer — its inputs, its proxy, the account of the guest, and the removal of the credentials. |
| [`vm-lane-evidence`](specs/vm-lane-evidence/spec.md) | What a UI-lane run tells its reader — the event stream, the journal, the dashboard, the verdict, the JUnit XML, the TeamCity messages and the metrics — and the watchdog that ends a stuck run. |
| [`vm-lane-guest-agent`](specs/vm-lane-guest-agent/spec.md) | The guest agent and the control channel of the lane daemon — the replies, the relay, the self-check of a guest, the refusals, the run supervisor, and the launch and the end of a lane IDE. |
| [`vm-lane-worker-lease`](specs/vm-lane-worker-lease/spec.md) | The lease of a worker and the warm daemon on it — the acquisition, the release, the idle stop, the restarts of the daemon and of the lane IDE, and the repair of the pool. |
| [`vm-lane-runner`](specs/vm-lane-runner/spec.md) | The lane daemon and `lane-run` — the protocol of the daemon, one iteration, the reruns, the split of a lane over runners, and the host, the display and the remote container of a direct run. |
| [`vm-lane-programs`](specs/vm-lane-programs/spec.md) | The scenario programs that a lane iteration runs — the selection of the documents, the prologue, the resets, the values and the parts, the restarts and the reloads, and the bare and the variant IDEs. |
| [`vm-lane-ide-decision`](specs/vm-lane-ide-decision/spec.md) | The decision of the lane daemon about the lane IDE before an iteration — reuse, reload, relaunch or a fresh context — and the readiness and the end of the IDE. |
| [`vm-lane-remote-project`](specs/vm-lane-remote-project/spec.md) | A UI-lane run whose project is in a remote container — the container and its image, its SSH access, the project and the agents in it, and the scenarios that such a run skips. |

## The gate

Run the OpenSpec CLI from `community/tools/vm`:

```sh
(cd community/tools/vm && ../../../tools/openspec.cmd validate --all --strict)
(cd community/tools/vm && ../../../tools/openspec.cmd validate --archived --strict)
```
