# Docker CLI fixtures

The files are real output of the `docker` CLI. Each stem has `.stdout`, `.stderr` and `.exit` files.
The test containers have the prefix `ijpl-263058-`. The `ps` fixtures use `--filter name=ijpl-263058-` to hide other containers.
The format of each line is: stem, argv, CLI version, scenario.

- `version-json` | `docker version --format json` | Docker 29.9.2 | Server and client version as JSON.
- `version-server` | `docker version --format '{{.Server.Version}}'` | Docker 29.9.2 | Server version in the form that the plugin uses.
- `info-json` | `docker info --format json` | Docker 29.9.2 | Engine info as JSON.
- `ps-all` | `docker ps -a --no-trunc --filter name=ijpl-263058- --format json` | Docker 29.9.2 | All containers with the test prefix; five containers, four running and one exited.
- `ps-all-plugin-format` | `docker ps -a --no-trunc --filter name=ijpl-263058- --format '{{json .}}'` | Docker 29.9.2 | Same containers in the JSON-lines form of the plugin for other commands.
- `inspect-run-user` | `docker inspect ijpl-263058-run-user` | Docker 29.9.2 | Inspect the container ijpl-263058-run-user.
- `inspect-run-port` | `docker inspect ijpl-263058-run-port` | Docker 29.9.2 | Inspect the container ijpl-263058-run-port.
- `inspect-run-mount` | `docker inspect ijpl-263058-run-mount` | Docker 29.9.2 | Inspect the container ijpl-263058-run-mount.
- `inspect-same-name` | `docker inspect ijpl-263058-same-name` | Docker 29.9.2 | Inspect the container ijpl-263058-same-name.
- `inspect-exited` | `docker inspect ijpl-263058-exited` | Docker 29.9.2 | Inspect the container ijpl-263058-exited.
- `exec-ok` | `docker exec ijpl-263058-run-user sh -c 'echo ok'` | Docker 29.9.2 | Exec of a shell command in a running container succeeds.
- `exec-exited` | `docker exec ijpl-263058-exited sh -c 'echo ok'` | Docker 29.9.2 | Exec in an exited container fails.
- `exec-missing-binary` | `docker exec ijpl-263058-run-user /no/such/binary` | Docker 29.9.2 | Exec of a binary that does not exist fails.
- `exec-missing-user` | `docker exec -u no-such-user ijpl-263058-run-user sh -c 'echo ok'` | Docker 29.9.2 | Exec with -u of a user that does not exist fails.
- `exec-user-ok` | `docker exec -u nobody -w /tmp ijpl-263058-run-mount sh -c 'id -un; pwd'` | Docker 29.9.2 | Exec with -u nobody and a working directory prints identity.
- `inspect-missing` | `docker inspect no-such-container` | Docker 29.9.2 | Inspect of a container that does not exist fails.
- `context-ls` | `docker context ls --format json` | Docker 29.9.2 | List of contexts as JSON lines.
- `context-ls-plugin-format` | `docker context ls --format '{{json .}}'` | Docker 29.9.2 | List of contexts in the form that the plugin uses.
- `context-inspect-default` | `docker context inspect default` | Docker 29.9.2 | Inspect of the default context.
- `context-inspect-desktop-linux` | `docker context inspect desktop-linux` | Docker 29.9.2 | Inspect of the desktop-linux context.
- `context-inspect-colima` | `docker context inspect colima` | Docker 29.9.2 | Inspect of the colima context.
- `context-missing-ps` | `docker --context no-such-context ps` | Docker 29.9.2 | A command against a context that does not exist fails.
- `context-colima-ps` | `docker --context colima ps` | Docker 29.9.2 | A command against the colima context, whose engine does not run, fails.
- `context-inspect-missing` | `docker context inspect no-such-context` | Docker 29.9.2 | Inspect of a context that does not exist fails.
- `container-inspect-missing` | `docker container inspect no-such-container` | Docker 29.9.2 | Inspect of a container that does not exist fails. The connector uses this argv form.
- `context-colima-container-inspect` | `docker --context colima container inspect no-such-container` | Docker 29.9.2 | Inspect against the colima context, whose engine does not run, fails and prints `[]`.
- `ps-all-empty` | `docker ps -a --no-trunc --filter name=ijpl-263058-no-such- --format json` | Docker 29.9.2 | No container matches the filter; the output is empty.

The start and stop fixtures use the container `ijpl-263058-startstop-d`, which `docker create --pull=never --name ijpl-263058-startstop-d alpine:latest sleep infinity` created.
The argv has the full ID of that container in place of `<ID>`.

- `start-stopped` | `docker container start <ID>` | Docker 29.9.2 | Start of a created container succeeds and prints the ID.
- `start-running` | `docker container start <ID>` | Docker 29.9.2 | Start of a running container also succeeds.
- `stop-running` | `docker container stop <ID>` | Docker 29.9.2 | Stop of a running container succeeds after the grace period.
- `stop-stopped` | `docker container stop <ID>` | Docker 29.9.2 | Stop of a stopped container also succeeds.
- `start-missing` | `docker container start no-such-container` | Docker 29.9.2 | Start of a container that does not exist fails.
- `stop-missing` | `docker container stop no-such-container` | Docker 29.9.2 | Stop of a container that does not exist fails.
