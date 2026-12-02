# Podman CLI fixtures

The files are real output of the `podman` CLI. Each stem has `.stdout`, `.stderr` and `.exit` files.
The test containers have the prefix `ijpl-263058-`. The `ps` fixtures use `--filter name=ijpl-263058-` to hide other containers.
The format of each line is: stem, argv, CLI version, scenario.

- `version-json` | `podman version --format json` | Podman 6.0.2 | Server and client version as JSON.
- `version-server` | `podman version --format '{{.Server.Version}}'` | Podman 6.0.2 | Server version in the form that the plugin uses.
- `info-json` | `podman info --format json` | Podman 6.0.2 | Engine info as JSON.
- `ps-all` | `podman ps -a --no-trunc --filter name=ijpl-263058- --format json` | Podman 6.0.2 | All containers with the test prefix; five containers, four running and one exited.
- `ps-all-plugin-format` | `podman ps -a --no-trunc --filter name=ijpl-263058- --format '{{json .}}'` | Podman 6.0.2 | Same containers in the JSON-lines form of the plugin for other commands.
- `inspect-run-user` | `podman inspect ijpl-263058-run-user` | Podman 6.0.2 | Inspect the container ijpl-263058-run-user.
- `inspect-run-port` | `podman inspect ijpl-263058-run-port` | Podman 6.0.2 | Inspect the container ijpl-263058-run-port.
- `inspect-run-mount` | `podman inspect ijpl-263058-run-mount` | Podman 6.0.2 | Inspect the container ijpl-263058-run-mount.
- `inspect-same-name` | `podman inspect ijpl-263058-same-name` | Podman 6.0.2 | Inspect the container ijpl-263058-same-name.
- `inspect-exited` | `podman inspect ijpl-263058-exited` | Podman 6.0.2 | Inspect the container ijpl-263058-exited.
- `exec-ok` | `podman exec ijpl-263058-run-user sh -c 'echo ok'` | Podman 6.0.2 | Exec of a shell command in a running container succeeds.
- `exec-exited` | `podman exec ijpl-263058-exited sh -c 'echo ok'` | Podman 6.0.2 | Exec in an exited container fails.
- `exec-missing-binary` | `podman exec ijpl-263058-run-user /no/such/binary` | Podman 6.0.2 | Exec of a binary that does not exist fails.
- `exec-missing-user` | `podman exec -u no-such-user ijpl-263058-run-user sh -c 'echo ok'` | Podman 6.0.2 | Exec with -u of a user that does not exist fails.
- `exec-user-ok` | `podman exec -u nobody -w /tmp ijpl-263058-run-mount sh -c 'id -un; pwd'` | Podman 6.0.2 | Exec with -u nobody and a working directory prints identity.
- `inspect-missing` | `podman inspect no-such-container` | Podman 6.0.2 | Inspect of a container that does not exist fails.
- `connection-list` | `podman system connection list --format json` | Podman 6.0.2 | List of connections as JSON array.
- `machine-list` | `podman machine list --format=json` | Podman 6.0.2 | List of machines in the form that the plugin uses.
- `ps-all-connection-user` | `podman --connection podman-machine-default ps -a --no-trunc --filter name=ijpl-263058- --format json` | Podman 6.0.2 | Rootless connection; the list is empty because the containers run in the root connection.
- `ps-all-connection-root` | `podman --connection podman-machine-default-root ps -a --no-trunc --filter name=ijpl-263058- --format json` | Podman 6.0.2 | Root connection, which is the default; it lists the same five containers as ps-all.
- `connection-missing-ps` | `podman --connection no-such-connection ps` | Podman 6.0.2 | A command against a connection that does not exist fails.
- `container-inspect-missing` | `podman container inspect no-such-container` | Podman 6.0.2 | Inspect of a container that does not exist fails. The connector uses this argv form.
- `url-down-ps` | `podman --url unix:///tmp/ijpl-263058-no-such.sock ps -a --no-trunc --format json` | Podman 6.0.2 | No engine listens on the socket. It stands for an engine that does not run.
- `url-down-inspect` | `podman --url unix:///tmp/ijpl-263058-no-such.sock container inspect no-such-container` | Podman 6.0.2 | Inspect when no engine listens on the socket.

The start and stop fixtures use the container `ijpl-263058-startstop-p`, which `podman create --pull=never --name ijpl-263058-startstop-p alpine:latest sleep infinity` created.
The argv has the full ID of that container in place of `<ID>`.

- `start-stopped` | `podman container start <ID>` | Podman 6.0.2 | Start of a created container succeeds and prints the ID.
- `start-running` | `podman container start <ID>` | Podman 6.0.2 | Start of a running container also succeeds.
- `stop-running` | `podman container stop <ID>` | Podman 6.0.2 | Stop of a running container succeeds after the grace period.
- `stop-stopped` | `podman container stop <ID>` | Podman 6.0.2 | Stop of a stopped container also succeeds.
- `start-missing` | `podman container start no-such-container` | Podman 6.0.2 | Start of a container that does not exist fails.
- `stop-missing` | `podman container stop no-such-container` | Podman 6.0.2 | Stop of a container that does not exist fails.
