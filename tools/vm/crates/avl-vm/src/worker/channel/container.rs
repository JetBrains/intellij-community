//! The channel into a worker on the Apple `container` engine, which never runs `container exec -i`.
//!
//! The engine keeps the stdin pipe of each `exec -i` open until the container stops
//! (<https://github.com/apple/container/pull/2441>), so a relay over `exec -i` leaks one pipe for each connection to the
//! lane daemon. macOS gives a new pipe 512 bytes in place of 65536 when the pipes of the host use too much memory, and
//! then programs of the whole host hang. So this channel has two other ways in:
//!
//! - **A connect to the daemon** goes to a Unix socket that `create --publish-socket` declares. The lane daemon listens
//!   on its guest end ([`GUEST_DAEMON_SOCKET`]).
//! - **The stdin of a command** is a file in a directory of the host that the container mounts read-only
//!   ([`Config::container_inbox_dir`]). The command runs under a shell that opens the file as its stdin.
//!
//! A host-only worker has one way out too: the mounted socket [`LIVE_PROXY_SOCKET`], which only a live run serves.

use std::io::Write as _;
use std::path::Path;
use std::sync::Arc;

use async_trait::async_trait;
use avl_base::config::{GUEST_DAEMON_SOCKET, GUEST_INBOX};
use avl_base::fs::{create_private_dir, private_temporary};
use avl_base::{Config, Exit, OrRefuse, Refusal, VmNetwork};
use avl_host_sys::{Captured, Channel, Ctx, GuestStream, Runner, SpawnOptions};
use avl_wire::daemon::LIVE_PROXY_SOCKET;

use crate::worker::docker::remove_if_present;
use crate::worker::hypervisor::Machine;
#[cfg(unix)]
use published::connect_socket;

#[cfg(unix)]
mod published;
#[cfg(test)]
#[cfg(unix)]
mod tests;

/// The most bytes of a socket path on macOS: `sun_path` has 104, and the last one is the terminator.
const MAX_SOCKET_PATH_BYTES: usize = 103;

/// Runs the words after `$0` with the file `$0` as stdin. The shell opens the file before `sudo` of the command changes
/// the account.
const WITH_STDIN: &str = "exec \"$@\" < \"$0\"";

/// The arguments of `create` that declare the ways in, the published socket and the mount of the inbox, and the way out
/// of a host-only worker, the mount of the proxy socket.
pub(crate) fn create_arguments(settings: &Config, worker: &str) -> Result<Vec<String>, Refusal> {
    let inbox = settings.container_inbox_dir(worker);
    let mut arguments = vec![
        "--publish-socket".to_owned(),
        format!("{}:{GUEST_DAEMON_SOCKET}", socket_text(&settings.container_socket_path(worker))?),
        "--mount".to_owned(),
        format!(
            "type=bind,source={},target={GUEST_INBOX},readonly",
            declared_path(&inbox, &[',', '"', '='])?
        ),
    ];
    if settings.vm_network == VmNetwork::HostOnly {
        let proxy = settings.container_proxy_socket_path(worker);
        arguments.extend(["-v".to_owned(), format!("{}:{LIVE_PROXY_SOCKET}", socket_text(&proxy)?)]);
    }
    Ok(arguments)
}

/// The text of the socket path `path`, refused when a socket or the grammar of its argument cannot take it.
fn socket_text(path: &Path) -> Result<&str, Refusal> {
    let text = declared_path(path, &[':'])?;
    if text.len() > MAX_SOCKET_PATH_BYTES {
        return Err(unsafe_path(
            path,
            &format!("a socket path has at most {MAX_SOCKET_PATH_BYTES} bytes; name a short directory with AIR_VM_CONTAINER_SOCKET_DIR"),
        ));
    }
    Ok(text)
}

/// The text of `path`, refused when the grammar of its argument splits at one of `separators`.
fn declared_path<'a>(path: &'a Path, separators: &[char]) -> Result<&'a str, Refusal> {
    path.to_str()
        .filter(|text| !text.contains(separators))
        .ok_or_else(|| unsafe_path(path, &format!("it must be UTF-8 text without any of {separators:?}")))
}

fn unsafe_path(path: &Path, rule: &str) -> Refusal {
    Refusal::new(
        "unsafe_share_path",
        Exit::DATA_ERR,
        format!("Apple container cannot use {}: {rule}", path.display()),
    )
}

/// Makes the host side of [`create_arguments`] before a create: the two private directories, and no socket file. The
/// engine refuses a create over a socket file, and a runtime that was killed leaves one.
pub(crate) fn prepare_host(settings: &Config, worker: &str) -> Result<(), Refusal> {
    create_private_dir(&settings.container_socket_dir)?;
    create_private_dir(&settings.container_inbox_dir(worker))?;
    remove_if_present(&settings.container_socket_path(worker))?;
    ensure_proxy_socket(settings, worker)
}

/// Makes the socket file that a host-only worker mounts as its proxy when it is absent, before each create and each
/// start: the engine refuses a mount whose source does not exist. Nothing listens on it until a live run does, so a
/// connect of the guest ends at once. A file that exists stays, because a live run may serve it.
pub(crate) fn ensure_proxy_socket(settings: &Config, worker: &str) -> Result<(), Refusal> {
    let path = settings.container_proxy_socket_path(worker);
    if settings.vm_network != VmNetwork::HostOnly || path.symlink_metadata().is_ok() {
        return Ok(());
    }
    create_private_dir(&settings.container_socket_dir)?;
    #[cfg(unix)]
    std::os::unix::net::UnixListener::bind(&path).or_refuse("container_proxy_socket", Exit::CANT_CREATE, || {
        format!("cannot make the socket {}", path.display())
    })?;
    Ok(())
}

/// Reaches inside one worker on the Apple `container` engine.
pub(crate) struct ContainerChannel {
    machine: Arc<Machine>,
    runner: Runner,
    settings: Arc<Config>,
    worker: String,
}

impl ContainerChannel {
    pub(crate) fn new(machine: Arc<Machine>, runner: Runner, settings: Arc<Config>, worker: &str) -> Self {
        Self {
            machine,
            runner,
            settings,
            worker: worker.to_owned(),
        }
    }
}

#[async_trait]
impl Channel for ContainerChannel {
    /// Runs `argv` with `container exec`. The stdin of `options` goes through a file of the inbox, which only this
    /// account can read, and which is removed when the command ended.
    async fn exec(&self, ctx: &Ctx, argv: &[String], options: &SpawnOptions) -> Result<Captured, Refusal> {
        let mut options = options.clone();
        let Some(stdin) = options.stdin.take() else {
            let line = self.machine.guest_argv(ctx, &self.worker, argv, false).await?;
            return Ok(self.runner.capture(ctx, &line, &options).await?);
        };
        let inbox = self.settings.container_inbox_dir(&self.worker);
        let failed = || format!("cannot write the stdin of a guest command into {}", inbox.display());
        let mut file = private_temporary(&inbox, "stdin").or_refuse("state_write_failed", Exit::FAILURE, failed)?;
        file.write_all(&stdin).or_refuse("state_write_failed", Exit::FAILURE, failed)?;
        let name = file.path().file_name().unwrap_or_default().to_string_lossy();
        let mut command = vec![
            "/bin/sh".to_owned(),
            "-c".to_owned(),
            WITH_STDIN.to_owned(),
            format!("{GUEST_INBOX}/{name}"),
        ];
        command.extend_from_slice(argv);
        let line = self.machine.guest_argv(ctx, &self.worker, &command, false).await?;
        Ok(self.runner.capture(ctx, &line, &options).await?)
    }

    /// Connects to the published socket of the daemon. Any other guest port is not published, and is refused by name.
    async fn connect(&self, _ctx: &Ctx, port: u16) -> Result<GuestStream, Refusal> {
        let published = self.settings.daemon.port;
        if port != published {
            return Err(Refusal::new(
                "container_port_not_published",
                Exit::SOFTWARE,
                format!(
                    "127.0.0.1:{port} of {} is not published; the container publishes the daemon port {published} only",
                    self.worker
                ),
            ));
        }
        Ok(connect_socket(&self.settings.container_socket_path(&self.worker), &self.worker).await)
    }

    fn worker(&self) -> &str {
        &self.worker
    }
}

/// A Windows host has no Apple `container` engine.
#[cfg(not(unix))]
#[expect(clippy::unused_async, reason = "the Unix form of this function awaits its connect")]
async fn connect_socket(path: &Path, worker: &str) -> GuestStream {
    GuestStream::refused(format!(
        "cannot connect to {} of {worker}: this host has no such engine",
        path.display()
    ))
}
