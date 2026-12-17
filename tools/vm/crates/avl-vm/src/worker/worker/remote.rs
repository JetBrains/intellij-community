//! The remote container of a Docker worker for `run --remote-project`: its image, its start, and the SSH access of the
//! worker to it. `crate::worker::docker::remote` holds the commands of the engine.
//!
//! The access is made again at each run, because the engine gives the remote container a new address at each start:
//!
//! - the worker account gets a key pair in `~/.ssh` once, and the private key never leaves the worker;
//! - the SSH server of the remote container accepts that public key and no other;
//! - `~/.ssh/known_hosts` of the worker names the host key of the remote container at its address, and
//!   `~/.ssh/config` names the account and the key for that address.
//!
//! The `ssh` program reads these files from the home of the account, not from `HOME`. So the lane IDE, whose `HOME` is
//! the home of its context, finds them.
//!
//! The worker then gets the file [`remote_container::FILE`], which names the remote container to each reader in the
//! worker. An iteration without `--remote-project` removes that file, so no scenario takes the remote container of an
//! earlier run.

use std::time::Duration;

use avl_base::format::words;
use avl_base::{Exit, Refusal, SystemClock};
use avl_host_sys::guest::{GUEST_COMMAND_TIMEOUT, Guest, user_argv};
use avl_host_sys::{Backoff, Ctx, Poll, SpawnOptions};
use avl_wire::remote_container::{self, RemoteContainer};

use super::{Lease, Manager};
use crate::worker::docker::Docker;
use crate::worker::docker::remote::REMOTE_USER;
use crate::worker::hypervisor::unsupported;

#[cfg(test)]
mod tests;

/// How long the worker waits for the first login into the remote container. The SSH server answers within a second
/// of its start.
const LOGIN_BUDGET: Duration = Duration::from_secs(30);

/// The pause between two login attempts.
const LOGIN_POLL: Duration = Duration::from_millis(500);

/// The timeout of one login attempt of the worker, above the `ConnectTimeout` of its `ssh`.
const LOGIN_TIMEOUT: Duration = Duration::from_secs(15);

/// Writes its standard input into the file `$1`, which every account of the worker reads.
const PUBLIC_FILE_SCRIPT: &str = "umask 022 && exec cat > \"$1\"";

/// Makes the key pair of the worker account when it has none, and prints the public key. `$1` is the `.ssh`
/// directory of the account, so no quoting of the path can break the script.
const KEY_SCRIPT: &str = "set -eu; mkdir -p \"$1\"; chmod 700 \"$1\"; \
     [ -f \"$1/id_ed25519\" ] || ssh-keygen -q -t ed25519 -N '' -C air-worker -f \"$1/id_ed25519\"; \
     cat \"$1/id_ed25519.pub\"";

impl Manager {
    /// Brings the remote container of the leased worker up, names it in [`remote_container::FILE`] of the worker, and
    /// answers how the worker reaches it.
    ///
    /// The caller holds the lease of the worker and its run marker, so no second run changes the remote container or
    /// the SSH files of the worker meanwhile. Only a Docker worker on the engine of the host has a remote container:
    /// every other backend, and the Apple `container` engine, refuse with `unsupported_backend_operation`.
    pub(crate) async fn ensure_remote_container(&self, ctx: &Ctx, lease: &Lease) -> Result<RemoteContainer, Refusal> {
        let worker = lease.worker.as_str();
        let Some(docker) = self.machine.docker().filter(|docker| docker.apple().is_none()) else {
            return Err(unsupported(format!(
                "--remote-project needs a Docker worker on the Docker engine of the host, and the backend {} of this \
                 run has no remote container; run it with --backend docker and a Docker engine",
                self.settings.backend
            )));
        };
        self.ensure_docker_remote_image(ctx, docker).await?;
        docker.ensure_remote_container(ctx, worker).await?;
        let channel = self.channel(worker);
        let guest = self.guest(ctx, channel.as_ref());
        let ssh_dir = format!("{}/.ssh", self.settings.vm_home);
        let public_key = guest
            .as_user(
                &words(["/bin/sh", "-c", KEY_SCRIPT, "sh", &ssh_dir]),
                &SpawnOptions::within(GUEST_COMMAND_TIMEOUT),
            )
            .await?
            .stdout;
        docker.authorize_remote_key(ctx, worker, &public_key).await?;
        let host_key = docker.remote_host_key(ctx, worker).await?;
        let address = docker.remote_address(ctx, worker).await?.to_string();
        guest
            .write_file(
                &format!("{ssh_dir}/known_hosts"),
                known_hosts(&address, &host_key).as_bytes(),
                "600",
            )
            .await?;
        guest
            .write_file(&format!("{ssh_dir}/config"), ssh_config(&address).as_bytes(), "600")
            .await?;
        let remote = RemoteContainer {
            address: format!("{REMOTE_USER}@{address}"),
            host_name: Docker::remote_name(worker),
        };
        self.await_remote_login(ctx, &guest, &remote).await?;
        // Last, so the file names only a remote container that the worker reached.
        guest
            .as_root(
                &words(["/bin/sh", "-c", PUBLIC_FILE_SCRIPT, "sh", remote_container::FILE]),
                &SpawnOptions {
                    stdin: Some(remote.file_text().into_bytes()),
                    ..SpawnOptions::within(GUEST_COMMAND_TIMEOUT)
                },
            )
            .await?;
        Ok(remote)
    }

    /// Removes [`remote_container::FILE`] from the leased worker, for an iteration without `--remote-project`. Only a
    /// worker with a remote container has the file, so every other worker costs no guest command.
    pub(crate) async fn forget_remote_container(&self, ctx: &Ctx, lease: &Lease) -> Result<(), Refusal> {
        let worker = lease.worker.as_str();
        if !self.machine.docker().is_some_and(|docker| docker.has_remote(worker)) {
            return Ok(());
        }
        let channel = self.channel(worker);
        self.guest(ctx, channel.as_ref())
            .as_root(
                &words(["/bin/rm", "-f", remote_container::FILE]),
                &SpawnOptions::within(GUEST_COMMAND_TIMEOUT),
            )
            .await
            .map(drop)
    }

    /// The image of the remote containers, built under the pool-wide image lock, as [`Manager::ensure_docker_image`]
    /// builds the worker image: the build context is pool-wide.
    async fn ensure_docker_remote_image(&self, ctx: &Ctx, docker: &Docker) -> Result<String, Refusal> {
        let logs = format!(
            "the build log of the image of the remote containers is {}",
            self.settings.docker_remote_build_log_path().display()
        );
        let _held = self.hold_docker_image_lock(ctx, &logs).await?;
        docker.ensure_remote_image(ctx).await
    }

    /// Waits until the worker account logs into the remote container with its key, as the lane IDE will. The refusal
    /// `remote_container_unreachable` names the command, so an operator runs it in the worker and reads its error.
    async fn await_remote_login(&self, ctx: &Ctx, guest: &Guest<'_>, remote: &RemoteContainer) -> Result<(), Refusal> {
        let login = user_argv(&self.settings, &login_argv(&remote.address));
        let mut wait = Poll::start(&SystemClock, LOGIN_BUDGET, Backoff::fixed(LOGIN_POLL));
        loop {
            if guest.succeeds(&login, LOGIN_TIMEOUT).await {
                return Ok(());
            }
            if !wait.pause(ctx).await {
                return Err(Refusal::new(
                    "remote_container_unreachable",
                    Exit::FAILURE,
                    format!(
                        "the worker {} did not log into its remote container {} within {} s; `{}` in the worker shows the \
                         error of ssh",
                        guest.worker(),
                        remote.host_name,
                        LOGIN_BUDGET.as_secs(),
                        login_argv(&remote.address).join(" ")
                    ),
                ));
            }
        }
    }
}

/// The `known_hosts` file of the worker account: the host key of the remote container at its address.
fn known_hosts(address: &str, host_key: &str) -> String {
    format!("{address} {host_key}\n")
}

/// The `config` file of the worker account: the account of the remote container and the key of the worker, for the
/// address of the remote container alone. `IdentitiesOnly` keeps `ssh` from an agent of the worker.
fn ssh_config(address: &str) -> String {
    format!("Host {address}\n    User {REMOTE_USER}\n    IdentityFile ~/.ssh/id_ed25519\n    IdentitiesOnly yes\n")
}

/// The login of the worker account into the remote container at `address`, `<user>@<host>`. `BatchMode` makes a
/// missing key or an unknown host key a failure and never a prompt.
fn login_argv(address: &str) -> Vec<String> {
    words([
        "/usr/bin/ssh",
        "-o",
        "BatchMode=yes",
        "-o",
        "ConnectTimeout=5",
        address,
        "/bin/true",
    ])
}
