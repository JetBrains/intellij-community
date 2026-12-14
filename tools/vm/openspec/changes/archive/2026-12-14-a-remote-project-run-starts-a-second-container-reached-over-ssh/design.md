# A run with a remote project starts a second container that the lane IDE reaches only through Eel over SSH

## Context

Each UI lane runs the IDE, the project and the fake agent on one machine. Two faults of the product stay hidden
there. The IDE reads a file of the agent from its own disk and not through Eel. The agent calls a port of the IDE on
the loopback address, with no tunnel. On one machine the file and the port are there, so each scenario passes.

Air works with a project in WSL, in a Docker container and on an SSH host. No UI lane had the project on a second
machine. A lane with such a machine runs the scenarios that exist, and a direct read or a direct call fails in them.

The lane IDE of the default worker runs in a container that reaches no container engine. On TeamCity a lane runs
`lane-run` on the build agent, without a controller.

The contract is in [the worker lease and the warm daemon](../../../../spec/lane-controller.spec.md#the-worker-lease-and-the-warm-daemon).

## Decisions

**`--remote-project` starts the remote container of the worker, and the worker reaches it only by SSH.**

1. **The controller starts the remote container.** The lane daemon runs in the worker, and the worker reaches no
   engine. The controller already owns each container of the pool, so it owns this one too. The commands are in
   [remote.rs](../../../../crates/avl-vm/src/worker/docker/remote.rs).
2. **The remote container shares nothing with its worker.** Its create names no share, no volume and no port. A
   shared disk gives the IDE each file of the agent at the same path, so it hides the fault that the mode looks for.
   A shared network does the same for a port.
3. **The remote container has an image of its own.** The image is the base of the worker image with an SSH server
   and `git`. It has no display, no Node and no library of the IDE. So it is like the remote machine of a user, and
   not like the worker. Its recipe is [remote.Dockerfile](../../../../docker/remote.Dockerfile).
4. **The controller only builds that image.** A registry saves each host one short build. The publish needs a
   second pipeline of pull, verify and mirror, and the mode has one host now.
5. **The link is SSH with a key of the worker.** SSH needs only a network between the two containers, so the same
   contract holds for a container of another owner and for a real host. The worker account makes its key pair, and
   the private key never leaves the worker. The steps are in
   [remote.rs](../../../../crates/avl-vm/src/worker/worker/remote.rs).
6. **The access files are in the home of the worker account.** The lane IDE has the home of its context as `HOME`.
   The `ssh` program reads its configuration from the home of the account, so the IDE needs no change of its
   environment.
7. **The IDE uses the SSH Eel of the platform.** A path of the form `/$ssh.ij-u$<user>@<host>/<path>` opens the
   machine, and the `ssh` program of the worker is its transport. A manual run on 2026-12-10 read a file of such a
   container in the lane IDE. So the worker image gets `openssh-client`, and the test plugin gets no Eel machine of
   its own.
8. **The remote container lives with the container of its worker.** The lane IDE stays warm between two commands,
   and its project is in the remote container. A remote container of one command would cost a restart of the IDE at
   each command. The state reset of the lane keeps two scenarios apart, as it does on one machine.
9. **The record of the remote container is the evidence that the worker has one.** A stop and a removal of the
   worker read the record, so a worker without a remote container costs no engine call.
10. **The address is in a file of the worker.** The engine gives the container a new address at each start, so each
    iteration with the flag writes `/etc/air-remote-container.json` again. A file needs no field of the run request
    and no value of the runner. So the lane daemon and the suite documents stay as they are. The path is outside
    every home, because the lane IDE has the home of its context. The document is in
    [remote_container.rs](../../../../crates/avl-wire/src/remote_container.rs).
11. **An iteration without the flag removes the file.** The remote container outlives its run, and the file would
    name it to the next run. A scenario of that run would then use a container that the run did not ask for.
12. **The first scenario reads the host name.** The suite `remote-container-smoke` reads `/etc/hostname` through an
    Eel path. The worker has that file too, with another text, so a read that does not go through Eel fails.

## Alternatives rejected

- **The socket of the engine in the worker.** The lane daemon could then start the container itself. The socket
  gives each process of the worker the control of the engine of the host, and the live lane runs real agents there.
- **The worker image for both containers.** It needs no second recipe. The second machine then has the display, Node
  and each library of the IDE, which a remote machine of a user does not have.
- **A test Eel machine in the bridge plugin.** It works in each product without the SSH Eel. It is a second copy of
  the route and of the deployment that the platform has, and it tests no path of a user.
- **The Docker Eel of the Docker plugin.** It is the path of a user with a container. It needs an engine that the
  IDE reaches, and the worker reaches none.
- **A remote container for each command.** Each command then starts with a clean project. The IDE loses its project
  at each command, so each command pays a cold start.
- **The address as a value of the runner.** The runner then skips a scenario by its declaration. Each suite document
  lists the values of the runner, so one new value changes every suite document of every lane.

## Consequences

- A run without the flag is as before: it starts no second container and makes no engine call for one.
- The worker image has a new tag, because its package list changed. Each host builds it once until a publish.
- The mode works on the Docker engine of the host only. Apple `container` gives each container a VM of its own, and
  nothing measured the network between two of them. A lane on TeamCity has no controller, so it needs another owner
  of the container.
- The project and the fake agent are not in the remote container yet. The smoke suite proves the link alone.
- The fake `docker` of the tests holds one container. So the tests drive the remote container alone, and only a run
  on a worker proves the pair.
