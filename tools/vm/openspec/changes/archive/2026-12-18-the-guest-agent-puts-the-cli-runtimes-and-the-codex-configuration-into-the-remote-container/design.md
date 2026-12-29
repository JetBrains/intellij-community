# The guest agent puts the CLI runtimes and the Codex configuration of a lane IDE into the remote container, and the bridge tunnels the Codex mock model

## Context

A lane declares CLI runtimes: the Codex CLI and Pi. A scenario runs them as a user runs an agent CLI that is
installed on the machine of the project. The Codex CLI talks to the Codex mock model of the lane, which listens on
the loopback of the machine of the IDE.

The
[fixture decision](../2026-12-17-the-guest-agent-puts-the-project-and-the-fake-agent-into-the-remote-container/design.md)
put the project and the fake agent of a run with a remote container into the remote container. It left the CLI
runtimes out. Air looks for an agent CLI on the `PATH` of the machine of the project. So each scenario with the Codex
CLI failed in such a run: the remote container had no `codex`.

The requirements are in the section about a run with a remote container of
[The UI-lane Controller](../../../specs/vm-lane-suite-selection/spec.md).

## Decisions

1. **The guest agent copies a CLI runtime into the remote container.** It places every other fixture, and it holds
   the manifest of each runtime. The copy uses the launcher of the context, as the project does. So a build agent
   and a worker do the same.
2. **The copy is the whole package, and the interpreter.** The entry point of Codex needs the programs beside it. A
   copy of the entry point alone would work until a scenario needs one of them. The interpreter of the manifest goes
   too. So the remote container runs the runtime with the Node that the manifest pins, not with the Node of its
   image.
3. **A package of a `node_modules` store goes with the store.** The dependencies of a package are links beside it
   in the store. Node resolves an import from the real path of the file that imports. Pi started with its
   package alone, and then it did not find a dependency. The manifest names the package and not the store. So the
   store is the outermost `node_modules` directory on the path of the package, which holds every directory that
   Node searches.
4. **The identity of the runtime names the directory of the copy.** The identity covers the manifest, the
   interpreter and the lock. So a copy that exists holds these bytes. The check is one command that looks for the
   entry point of the copy, with no digest of 300 MB. A copy that another layout of the guest agent made has no
   entry point at that path, so it is replaced. A new identity removes the copies of the earlier ones. A staging
   directory and a rename end the unpack, as for the project.
5. **The stream holds what a symbolic link names, and it keeps the links of a store.** The files of a build are
   links into its output tree, which the remote container does not have. A link of a store is relative, and it names
   a place below the store. Such a link stays a link, because a copy of what it names would lose the dependencies of
   the dependency. The stream gives each directory the mode 755, because the account must be able to remove a copy
   of a read-only tree. A store has deep paths, so a name that is too long for the header goes in an extended header.
6. **The launcher is in `.local/bin` of the account.** The `.profile` of the account puts that directory on the
   `PATH` of a login shell when it exists. Air reads the environment of a login shell. So the image needs no
   change, and the `PATH` holds one launcher for each runtime and nothing else.
7. **The Codex configuration of the remote container trusts the project of each context.** The contexts of a run
   have one home there, and one IDE runs at a time. A configuration that names only the last context would leave the
   IDE of an earlier context with a project that Codex does not trust. So each context adds one part file with its
   project, and the configuration ends with every part.
8. **The bridge tunnels the Codex mock model.** Only the IDE has a channel into the remote container that needs no
   second process: its Eel. The bridge already opens such a tunnel for the control channel of the fake agent. The
   remote port is ephemeral, because an earlier remote IJent process can still hold a fixed one. So the bridge
   writes the port into the `base_url` of the Codex configuration, as it writes the control port into `acp.json`.

## Alternatives rejected

- **The image of the remote container carries the Codex CLI and Pi.** The first run sends no file. The tests pin the
  version of each runtime in the repository, so each version change would need a new image in the registry.
- **A volume with the runfiles of the lane.** No copy at all. The remote container has no share and no volume, so it
  sees only what a remote machine sees. A build agent and a worker would also mount different paths.
- **A digest of each file at each run.** It is the check of the fake agent. The Codex CLI has 300 MB, so each run
  would read them twice.
- **The guest agent opens the tunnel with a process of `ssh`.** The model is a service of the guest agent, so the
  same program would own both ends. It needs a process that lives as long as the IDE, and a stop on each path that
  ends the IDE. A process that stays would hold the port in a remote container that the next run uses again.
- **The model listens on an address that the remote container routes to.** No tunnel. A lane service listens on the
  loopback only, and a build agent would open a port without a token to its network.
- **A fixed remote port for the tunnel.** The bridge then writes no file. An earlier IJent process holds the port
  for some time after its IDE quits, so the next IDE could not bind it.

## Consequences

- The first context of a remote container sends about 670 MB for Codex and Pi, in about 7 seconds on a worker. A
  build agent starts a new remote container for each build, so each build pays that once.
- A run that changed nothing sends no file: one command for each runtime reads its entry point, and one compares its
  launcher.
- The Codex configuration of a remote container keeps the trust of a project whose context is gone, until the
  container is removed.
- Only a run with the flag proves that Air finds the launcher and that the Codex CLI reaches the model. The suite of
  the Codex generation settings passes in such a run on a worker. So do the direct terminal sessions of Codex and
  of Pi.
- The fixture jar of the GenUI app server stays in the context of the IDE.
