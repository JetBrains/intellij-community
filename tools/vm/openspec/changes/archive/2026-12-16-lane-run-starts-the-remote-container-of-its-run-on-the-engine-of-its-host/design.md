# `lane-run` starts the remote container of its run on the Docker engine of its host, with the image and the commands of the controller

## Context

A run with a remote project has two machines: the machine of the IDE, and the remote container with the project and
the agent. The
[access decision](../2026-12-16-the-guest-agent-writes-the-remote-access-into-the-context-of-the-ide/design.md)
split the access into a Docker part and a client part, and it gave the client part to the guest agent. The Docker
part stayed in the controller, which starts the remote container beside a Docker worker.

On TeamCity a lane runs `lane-run` on the build agent, without a controller and without a worker. The lane IDE runs
on the build agent itself, with its display and its window manager. The build agents of the UI pool run Linux, and
the build account runs the Docker CLI without `sudo`. A build agent runs one build at a time, and it lives longer
than one build.

The contract is in [the lane-daemon verb](../../../../spec/lane-controller.spec.md#the-lane-daemon-verb), with the
requirements of `lane-run`.

## Decisions

**On a host without a controller, `lane-run` does the Docker part itself. The lane IDE stays on the host, and only
the remote container runs in Docker.**

1. **The lane IDE stays on the build agent.** The run in one machine already starts the IDE there, with the display,
   the recorder and the live log of the build. So a run with a remote project adds one container and changes no
   other part of the build. An IDE in a second container needs the worker image, a display in it, and a way to get
   the traces out.
2. **A variable asks for the remote container.** A TeamCity build passes `AIR_LANE_REMOTE_PROJECT=1` with
   `--test_env`, as it passes the video retention. The lane rule and its arguments stay as they are. So one Bazel
   target serves both runs, and a second build type differs by one argument. Only `1`, `0` and an empty value are
   accepted. A typo would else run the lane in one machine and report it as a remote run.
3. **The two programs share the image and the commands, and each keeps its runner.** The image definition, its tag,
   the arguments of the engine commands and the reading of their answers are in
   [docker.rs](../../../../crates/avl-wire/src/remote_container/docker.rs). That module runs nothing. The controller
   runs the commands with its timeouts, its notes and its records. `lane-run` runs them in
   [remote_project.rs](../../../../crates/avl-guest/src/lane/remote_project.rs), with the step runner of the guest
   agent. So both pull and build the same image, and both create the same container.
4. **`lane-run` takes the image as the controller does, from the default registry path.** An image on the engine is
   used. Else it pulls the image by its tag and checks the revision label. Else it builds the image. The registry
   path is public, so a build agent needs no login. `lane-run` reads no setting of the controller, so the registry
   path and the repository are the defaults.
5. **`lane-run` publishes no image.** A publish needs a login and builds both platforms. A developer host publishes
   a new tag with the controller, before a TeamCity build needs it.
6. **The name of the container is a digest of the path of the run directory.** A test target has one run directory
   on a host. So each run of the target has the same name, and it removes the container that an earlier run left.
   Two targets of one build have two names. A random name would leave each killed run on the engine for ever.
7. **`lane-run` removes the container at its end, and the build removes what a killed run left.** The owner of the
   container is a value that removes it at its drop, after the lane IDE quit. A hard stop of the run exits the
   process and drops nothing. So the TeamCity build has a step that always runs and that removes each container of
   the name prefix. A build agent runs one build at a time, so each such container is a leftover then.
8. **Only a Linux host has such a remote container.** The lane IDE reaches the container at its address on the
   network of the engine. A Linux host routes to that network. A host with the engine in a virtual machine does not,
   so `lane-run` refuses the variable there and names `run --remote-project`.
9. **Each engine command of `lane-run` has a timeout.** The start runs before the monitor of the run exists, and
   the removal runs after it ended. So neither the budget nor the hard stop ends a command that hangs there. A
   TeamCity build would end at its own timeout, with no run result. The limits are 10 minutes for the pull, 20
   minutes for the build, and at most 2 minutes for every other command. Their sum is below the budget of a lane.
10. **The first command asks the engine for its version.** A host can have the Docker CLI and no running engine.
    The check of the image then reads as an absent image, and the run would report a failed build.

## Alternatives rejected

- **The controller on the build agent.** It then does the Docker part, as on a developer host. It also brings the
  worker pool, the lease and a second IDE start. The build would no longer run the lane as a Bazel test.
- **The IDE in a container and the project on the build agent.** The remote container exists to keep the project
  away from the machine of the IDE. A project on the build agent is reachable only through a share or a port, and
  the run must have neither.
- **A build step that starts the container before the tests.** The step then needs the image tag, the create
  arguments and the reading of the keys in a shell script. That is a second copy of what the controller has. The
  step also needs a way to pass the private key to the test.
- **A flag of `lane-run` in the lane rule.** A second Bazel target then runs the same lane, and each list of lane
  targets needs it.
- **A copy of the Docker part in the guest agent.** The two copies drift, and the two programs then pull two
  images.

## Consequences

- The guest agent embeds the image definition and the base pin, so it builds again when one of them changes.
- A run with the variable needs the Docker CLI and a running engine on the host. A host without them is refused
  before the lane IDE starts.
- A build of the image on a build agent needs Docker Hub and the package mirrors of Ubuntu. Nothing proved that a
  build agent reaches them. So a new tag must be in the registry before the TeamCity build runs.
- The start of the container spends the budget of the run. It costs a pull of the image, or its build, and about
  one second for the keys.
- The scenarios of the lane run against a new remote container in each run, and a rerun of a failed scenario uses
  the same container.
- No test runs the engine. The tests hold the commands of `lane-run` to a transcript, and one test runs the removal
  through a script. Only a build on a TeamCity agent proves the run with a real engine. That build also proves that
  the run request of `lane-run` names the access, which no test reads.
- The hard stop of the monitor exits the process, so it does not remove the container. On a TeamCity agent the
  cleanup step removes it. On a developer host it stays until the next run of the same target.
