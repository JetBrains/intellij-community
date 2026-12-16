# The guest agent writes the access to the remote container into the context of the IDE, with keys that the container made

## Context

A run with a remote project has two machines: the machine of the IDE, and the remote container with the project and
the agent. The
[remote container decision](../2026-12-14-a-remote-project-run-starts-a-second-container-reached-over-ssh/design.md)
states why. The first version made the access in the home of the worker account. It named the remote container in a
file of `/etc` of the worker. The controller wrote each of those files through the exec channel.

On TeamCity a lane runs `lane-run` on the build agent, without a controller and without a worker. The machines of
that pool are shared, and they live longer than one build. A file in the home of the build account stays after the
build, and two builds of one machine write the same file. The build account cannot write `/etc`.

The image of the first version held the host keys of its SSH server, because the package makes them at its install.
That image was local to one host. An image in a registry gives the same host keys to every container of every host.

The contract is in [the lane-daemon verb](../../../../spec/lane-controller.spec.md#the-lane-daemon-verb).

## Decisions

**Each program does the part that needs its machine. The program that starts the container reads the access, and the
guest agent makes the access usable for the IDE.**

1. **The access has a Docker part and a client part.** The Docker part needs the engine: it starts the remote
   container and reads its address and its keys. The client part needs the machine of the IDE: it writes the files
   that the IDE reads. So a second owner of the container needs the Docker part alone. The Docker part of the
   controller is in [remote.rs](../../../../crates/avl-vm/src/worker/docker/remote.rs), and the client part is in
   [remote.rs](../../../../crates/avl-guest/src/lane/context/remote.rs).
2. **The access travels in the run request.** The lane daemon gets the access with each run, as it gets the lane
   inputs. A file that the controller writes into the worker needs a second writer on TeamCity. A field needs none.
   The lane daemon keeps an unknown field, so the protocol version stays.
3. **The SSH files are in the context of the IDE.** A context belongs to one IDE, and a recycle removes it. So two
   IDEs of one machine have two accesses, and no file outlives its context. The home of the account and `/etc` belong
   to the machine, and a shared machine keeps them.
4. **A launcher named `ssh` gives the configuration to `ssh`.** The `ssh` program reads its configuration from the
   home of the account and not from `HOME`. The SSH Eel of the platform finds `ssh` on `PATH`, and it names no
   configuration file. The `bin` directory of the context is first on the `PATH` of the IDE. So a launcher there adds
   the configuration file, and the IDE needs no change.
5. **The written configuration repeats what the configuration of the machine stated.** A named configuration file
   replaces the configuration of the account and of the machine. The configuration of the machine sends the locale
   variables, so the written one sends them too.
6. **The remote container makes both keys at its first start.** Host keys in an image are the same in every
   container, and a registry gives the image to every host. A client key that the container makes needs no key tool
   on the machine that starts it, and no write into the container. The key lives as long as the container. So a warm
   IDE keeps its connection between two runs.
7. **The private key of the client leaves the remote container.** The remote container is a test machine with a
   test project. The key opens that container alone, and it goes with the container. The run request reaches the
   lane daemon through the exec channel, and no journal records the request. The debug text of the access leaves
   the key out.
8. **The guest agent logs in before it names the remote container.** The login goes through the launcher, as the
   login of the IDE does. So a wrong file fails the run with the error of `ssh`, and no scenario starts on an IDE
   that cannot connect. The file that names the container comes last, and a failed login removes it. So a reader
   finds only a container that the machine reached in this run.
9. **One program writes the file that names the remote container, and one constant names the file.** The file is in
   the config directory of the context, beside the marker of the driven project that the bridge keeps. The guest
   agent is its only writer. The constant is in
   [remote_container.rs](../../../../crates/avl-wire/src/remote_container.rs), and a contract test of the bridge
   holds the name of the bridge to it.
10. **A run without an access removes the files.** The remote container outlives its run, and the lane IDE stays
    warm. The files would name the container to the next run. A warm IDE can still have its project in the remote
    container, and the bridge moves the project back in that run. The connection of the IDE can need the access
    until then. So that run removes the name alone, and the next run removes the SSH files and the launcher.
11. **The image takes the registry path of the worker image.** A TeamCity agent gets an image by a pull of a public
    tag, and a build there costs minutes of each build. The pull, the label check and the publish of the worker
    image take a reference and a log. So the second image needs no second pipeline.

## Alternatives rejected

- **The SSH files in the home of the account.** The IDE then needs no launcher. The files outlive the run on a
  shared TeamCity agent, and two builds of one machine write the same file.
- **`HOME` of the IDE as the place of the files.** The `ssh` program takes the home of the account from the account
  database, and it ignores `HOME`.
- **A setting of the IDE for the `ssh` command.** The SSH Eel of the platform has no such setting. A new one is a
  change of the platform for a test.
- **A key pair that the machine of the IDE makes.** The private key then never leaves that machine. The public key
  must reach the container before the first login. That is one more engine call at each run, and a key tool on each
  machine of an IDE.
- **Host keys in the image.** The image then needs no entrypoint of its own. Every container of the image has the
  same host keys, and the image is public.
- **The controller writes the file that names the container.** That is the first version. A lane on TeamCity has no
  controller, so a second program would write the same file.

## Consequences

- A run without the flag sends no access. Its cost is one check of the files of the context at each launch or reuse
  of an IDE.
- A worker of the first version keeps `/etc/air-remote-container.json` and the SSH files of its home. Nothing reads
  them, and a removal of the container removes them.
- A remote container of the first version has an image of another tag. So the controller makes that container again.
- `lane-run` does the Docker part on a host without a controller
  ([`lane-run` starts the remote container of its run](../2026-12-16-lane-run-starts-the-remote-container-of-its-run-on-the-engine-of-its-host/design.md)).
  The two programs share the image and the commands of that part.
- With `AIR_VM_DOCKER_PUSH` each iteration with the flag builds and publishes the image of the remote container
  again.
- The tests prove that `ssh` reads the configuration through the launcher. Only a run on a Docker worker proves that
  the IDE takes the launcher.
- No test runs the entrypoint of the image. A test holds its lines to the paths that the controller reads. Only a
  run with the flag proves that a container makes its keys.
