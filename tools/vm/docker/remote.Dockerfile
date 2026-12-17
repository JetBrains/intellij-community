# The image of the remote container of a run with a remote project (`run --remote-project`). The lane controller
# pulls it or builds it; nobody builds it by hand.
# The remote container is the machine of the project and of the agent. It runs an SSH server only, and the lane IDE
# reaches it through Eel over SSH. So the image has no display and no library of the IDE.
# The image carries the Node of the worker image in `/usr/local`, because test agents are Node programs: the fake
# `claude` CLI of the bridge and the CLI runtime `pi`. The stage `node` is the stage of `Dockerfile` line for line,
# and a unit test holds the two together.
# The controller passes two build arguments. `AIR_BASE_IMAGE` is `DOCKER_BASE_IMAGE` from
# `community/tools/vm/provision/versions.env`, the base of the worker image.
# The image tag is a digest over this file, `air-remote` and the base image. A change to one of them gives a new tag,
# and the controller then pulls or builds the image again. `AIR_IMAGE_REVISION` is that digest.
# The image holds no SSH key, because a registry holds the image. The package `openssh-server` makes host keys at its
# install, and the build removes them. The entrypoint `air-remote` makes the keys of a container at its first start.
# `git` is here because the worktree and merge-conflict scenarios start it on the machine of the project.
ARG AIR_BASE_IMAGE

# The Node archive is fetched and extracted on the build platform, natively. A publish builds the other platform
# under emulation, and `tar` fails there with "Function not implemented". The files of an archive do not depend on
# the platform that extracts them.
FROM --platform=${BUILDPLATFORM} ${AIR_BASE_IMAGE} AS node
ARG TARGETARCH
# A change of the version needs the two checksums of that version below.
ARG NODE_VERSION=24.19.0
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl \
 && rm -rf /var/lib/apt/lists/*
# BuildKit sets `TARGETARCH`. An architecture without a pinned checksum stops the build.
RUN set -eu; \
    case "${TARGETARCH}" in \
      amd64) node_arch=x64; node_sha256=f625d97cd707df4ff96254916fbc5ff014f09c09effe5a1e0ca8f6d41a8789d4 ;; \
      arm64) node_arch=arm64; node_sha256=d28c8a5bf0a808f0ed434a1dce8c54ae98f0371c0bd86ac58abc613f73e6643f ;; \
      *) echo "no pinned Node archive for TARGETARCH=${TARGETARCH}" >&2; exit 1 ;; \
    esac; \
    archive="node-v${NODE_VERSION}-linux-${node_arch}.tar.gz"; \
    curl --fail --silent --show-error --location --output "/tmp/${archive}" "https://nodejs.org/dist/v${NODE_VERSION}/${archive}"; \
    printf '%s  %s\n' "${node_sha256}" "/tmp/${archive}" | sha256sum --check -; \
    mkdir -p /opt/node; \
    tar --extract --gzip --file "/tmp/${archive}" --directory /opt/node --strip-components=1 --no-same-owner; \
    rm "/tmp/${archive}"

FROM ${AIR_BASE_IMAGE}
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates git openssh-server \
 && rm -rf /var/lib/apt/lists/* \
 && rm -f /etc/ssh/ssh_host_*_key /etc/ssh/ssh_host_*_key.pub \
 && mkdir -p /run/sshd
COPY --from=node /opt/node/ /usr/local/
RUN /usr/local/bin/node --version
# The server accepts a key only. A client without the client key of the container fails at once and gets no password
# prompt.
RUN printf 'PasswordAuthentication no\nKbdInteractiveAuthentication no\nPermitRootLogin no\n' > /etc/ssh/sshd_config.d/air.conf
# The base image has the account `ubuntu` at uid 1000. The account `agent` takes that uid, as `admin` does in the
# worker image.
RUN userdel --remove ubuntu && useradd --uid 1000 --create-home --shell /bin/bash agent \
 && install -d -m 700 -o agent -g agent /home/agent/.ssh
COPY --chmod=0755 air-remote /usr/local/sbin/air-remote
# Last, so a new digest leaves the package layer in the build cache.
ARG AIR_IMAGE_REVISION
LABEL org.opencontainers.image.revision=${AIR_IMAGE_REVISION}
EXPOSE 22
ENTRYPOINT ["/usr/local/sbin/air-remote"]
