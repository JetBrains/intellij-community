# A worker on Apple container is reached without `exec -i`

## Context

Apple `container` keeps the stdin pipe of each `container exec -i` open in `container-runtime-linux` until the container
stops. The upstream fix, [apple/container#2441](https://github.com/apple/container/pull/2441), is in no release. The
releases 1.5.0 and 1.8.0 both have the defect.

The controller used `exec -i` for each connection to the lane daemon and for each guest command with stdin. The daemon
answered one request per connection, so each request leaked one pipe. On 2026-12-28 two workers held 3260 pipes on one
Mac. macOS then gave each new pipe 512 bytes in place of 65536. A program that waits for a child before it reads its
output hangs in this state, so tools outside the lane failed too.

Measured on 1.5.0: 10 calls of `exec` leave 0 pipes, and 10 calls of `exec -i` leave 10. Through a published Unix
socket, 30 connections and an echo of 20 MB leave 0. A socket connection takes 1 ms, and an `exec -i` takes 55 ms.

## Decisions

1. **The daemon connection is a published Unix socket.** `create` declares `--publish-socket <host>:<guest>`. The lane
   daemon gets `--socket <guest>` and bridges each connection of that socket to its loopback port. The token stays on
   every request. The guest socket is `/tmp/air-lane-daemon.sock`, on the root file system of the container. The engine
   connects from outside the mounts of the container, so a socket on the `WorkerData` volume gets no connection.
2. **The host socket is not in the runtime root.** macOS takes at most 103 bytes for a socket path. The socket is
   `~/Library/Caches/JetBrains/air-vm/<worker>.sock`, in a directory with the mode 0700. `AIR_VM_CONTAINER_SOCKET_DIR`
   names another directory for a long home path.
3. **The stdin of a guest command is a file.** The controller writes it with the mode 0600 into `<worker dir>/inbox`,
   which the container mounts read-only. A shell opens the file as the stdin of the command. The file goes when the
   command ends. A secret of a run is thus on the host disk for the time of one command.
4. **An end before the first byte is a refused connection.** The engine accepts a connection before it connects to the
   guest. So a daemon that does not listen yet looks like an empty reply. The channel reports it as the relay of the
   other engines does, and the boot poll keeps its meaning.
5. **A create removes a stale socket file.** The engine refuses a create over an existing socket.

[ContainerChannel](../../../../crates/avl-vm/src/worker/channel/container.rs) holds both ways in. Every other engine and
backend keeps [the exec channel](../2026-11-08-the-controller-reaches-the-guest-through-the-exec-channel/design.md).

## Alternatives rejected

- **An own build of the engine with the upstream fix.** The binary loses the signature of Apple, and each version needs
  a build.
- **A restart of a worker at a number of pipes.** The leak stays, and the restart loses the warm IDE.
- **A published TCP port.** It adds a port per worker, and each account of the host can connect to it.
- **The address of the container.** macOS Local Network privacy refuses the connection.

## Consequences

- The create arguments change, so each worker gets a new container at its next start. The data volume stays.
- `CONTAINER_BIN` can name a release with the upstream fix. The channel stays the same, because it is also faster.
