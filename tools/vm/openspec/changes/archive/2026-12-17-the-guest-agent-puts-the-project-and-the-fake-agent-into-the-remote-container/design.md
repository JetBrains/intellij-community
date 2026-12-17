# The guest agent puts the project and the fake agent of a lane IDE into the remote container, and the IDE opens the project there from its first start

## Context

A run with a remote container has two machines: the machine of the IDE, and the remote container with the project
and the agent. The
[remote container decision](../2026-12-14-a-remote-project-run-starts-a-second-container-reached-over-ssh/design.md)
states why, and the
[access decision](../2026-12-16-the-guest-agent-writes-the-remote-access-into-the-context-of-the-ide/design.md)
states how the IDE reaches the remote container.

The first version kept every test fixture on the machine of the IDE. The guest agent unpacked the project into the
context, and it copied the fake agent into the home of the context. The lane IDE started on that project. Before the
first scenario, the bridge copied the project into the remote container through Eel. It then closed the project of
the IDE and opened the copy. It copied the fake agent too, and it wrote the new path into `acp.json`. A marker file
in the config directory said that the IDE had its project in the remote container. A run without the flag moved the
IDE back.

So three steps handled one project: an unpack, a copy and a switch. Each fixture was on both machines. A scenario
that read a file of the project from the disk of the IDE still passed, and the mode looks for that fault. The switch
needed special cases in the state reset: the trust of the project, the recent projects and the frame of the IDE.

The contract is in [the lane-daemon verb](../../../../spec/lane-controller.spec.md#the-lane-daemon-verb).

## Decisions

**The flag of the run decides the machine of each test fixture, and the program that makes the context puts the
fixture there once.**

1. **The guest agent places the fixtures.** It makes the context of the IDE, and it holds the lane inputs. It has
   the launcher of the context, which reaches the remote container. The bridge runs in the IDE, so it can only move
   a project that the IDE opened already. The code is in
   [remote.rs](../../../../crates/avl-guest/src/lane/context/remote.rs).
2. **A fixture is on one machine.** The context of a run with a remote container has no project directory and no
   fake agent. A read of a project file from the disk of the IDE then finds no file. So the fault fails its scenario.
3. **The project goes as one `tar` stream through the launcher.** The launcher is the access that the IDE uses, so
   the unpack also proves that access. The base image has `tar`, and it has no `rsync` and no `unzip`. The guest
   agent makes the stream from the project archive itself. So the machine of the IDE needs no `tar`, and it holds no
   unpacked project at any time. The stream is in [tar.rs](../../../../crates/avl-guest/src/lane/context/remote/tar.rs).
4. **A rename ends the unpack.** The stream goes into a staging directory. A killed unpack leaves that directory
   and no project. So a later run does not take a half project for a whole one.
5. **Each context has its own project directory in the remote container.** The name of the directory holds the
   launch key. The lane IDE and the IDE of a variant have two contexts, and so they have two projects.
6. **An IDE keeps the place of its project, and a run that has the project elsewhere makes the context again.** A
   move of the project of a running IDE needs a close and an open in the IDE. It also needs the special cases of the
   state reset. A fresh context is a path that every lane has already. The files of the access in the context are
   the evidence of the place, so no marker file states it.
7. **The IDE starts on the routed path.** The command line of the IDE names the project as a path of the SSH Eel. So
   the open of the project is the path of the product, as for a user who opens a recent project of an SSH machine.
   The platform opens such a path only on a connection that exists, because a connection can ask the user. So the
   bridge connects at the start of the application, before a project opens.
8. **A property of the launch selects the SSH client.** The SSH Eel must run the launcher from its first connection.
   A registry value that the bridge sets comes too late for the open of the project, and it stays in the config
   directory. A property lives as long as the process.
9. **One command compares the fake agent at each run.** The guest agent compares the digest of the file in the
   remote container with the pushed input. A staged file and a rename replace a file that differs. So a running
   agent process keeps its file, as on the machine of the IDE.
10. **The files that the IDE reads stay in the context.** Air reads `acp.json` on the machine of the IDE. The guest
    agent writes the paths of the remote container into it. The bridge changes only the port of the control URL in
    it, because only the IDE knows the port of its tunnel.
11. **The `git` of the remote container makes the Git remote of a Cloud agent.** The repository must be on the
    machine of the project, and the image has `git`.
12. **The guest agent places test fixtures only.** `air-ide`, `air-session`, `air-worktree` and a real ACP agent are
    programs of the product. Air must bring them to the machine of the project. A copy by the tooling hides a
    deployment that the product lacks.
13. **A live run refuses a remote container.** A live run seeds the home and the project of its IDE with a real
    account. Nothing decided the machine of those files yet.

## Alternatives rejected

- **The bridge copies the project through Eel.** That is the first version. The guest agent needs no change. The
  project is on both machines, and the IDE changes its project at the first scenario.
- **The owner of the remote container copies the project with the engine.** The controller and `lane-run` both have
  the engine. Two programs then hold the same copy code, and the copy skips the access that the IDE uses.
- **A volume with the project.** A shared disk gives the IDE each file at the same path. The remote container
  decision rejects a share for that reason.
- **An unpack on the machine of the IDE, and a copy by `ssh`.** It needs no stream writer. The project is then on
  the machine of the IDE for a time, and a failed removal leaves it there.
- **One context for both places.** A change of the flag then costs no fresh launch. It needs the marker file and the
  move of the first version.

## Consequences

- A change of the flag between two runs costs one fresh launch of each IDE.
- The context of a run with a remote container has no launcher of a CLI runtime and no Codex configuration. The
  [CLI runtime decision](../2026-12-18-the-guest-agent-puts-the-cli-runtimes-and-the-codex-configuration-into-the-remote-container/design.md)
  puts them into the remote container.
- The bridge has no code that moves a project, and no marker file. Its step of the state reset checks the place of
  the project and the connection.
- The remote container keeps the project directory of a launch key until its container is removed.
- The tests run the commands of the guest agent in a shell of the test machine. Only a run with the flag proves the
  `ssh` and the `tar` of the image. Only such a run proves that the IDE opens the routed path at its start.
