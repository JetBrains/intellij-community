# The image of the remote container of a Docker worker (`run --remote-project`). The lane controller builds it;
# nobody builds it by hand.
# The remote container is the machine of the project and of the agent. It runs an SSH server only, and the lane IDE
# of the worker reaches it through Eel over SSH. So the image has no display, no Node and no library of the IDE.
# The controller passes two build arguments. `AIR_BASE_IMAGE` is `DOCKER_BASE_IMAGE` from
# `community/tools/vm/provision/versions.env`, the base of the worker image.
# The image tag is a digest over this file and the base image. A change to one of them gives a new tag, and the
# controller then builds the image again. `AIR_IMAGE_REVISION` is that digest.
# The package `openssh-server` makes the host keys at its install, so each container of one image has the same host
# keys. The controller reads the public host key from the container and gives it to the worker.
# `git` is here because the worktree and merge-conflict scenarios start it on the machine of the project.
ARG AIR_BASE_IMAGE
FROM ${AIR_BASE_IMAGE}
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates git openssh-server \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /run/sshd
# The server accepts a key only. A client without the key of the worker fails at once and gets no password prompt.
RUN printf 'PasswordAuthentication no\nKbdInteractiveAuthentication no\nPermitRootLogin no\n' > /etc/ssh/sshd_config.d/air.conf
# The base image has the account `ubuntu` at uid 1000. The account `agent` takes that uid, as `admin` does in the
# worker image.
RUN userdel --remove ubuntu && useradd --uid 1000 --create-home --shell /bin/bash agent \
 && install -d -m 700 -o agent -g agent /home/agent/.ssh
# Last, so a new digest leaves the package layer in the build cache.
ARG AIR_IMAGE_REVISION
LABEL org.opencontainers.image.revision=${AIR_IMAGE_REVISION}
EXPOSE 22
ENTRYPOINT ["/usr/sbin/sshd", "-D", "-e"]
