//! The way out of a live run in a guest without a network.
//!
//! A worker on the host-only network of Apple `container` mounts the proxy socket of the controller at
//! [`LIVE_PROXY_SOCKET`](avl_wire::daemon::LIVE_PROXY_SOCKET). A client takes a proxy as an HTTP address, not as a socket,
//! so [`GuestProxy`] relays a loopback port to the socket, byte for byte. The controller decides which hosts it reaches.
//! A guest without the socket has a network of its own, and the live run uses it.
//!
//! The Air CLI and the live agents get the proxy as variables. The lane IDE gets it as its HTTP proxy setting. It
//! downloads the ACP adapters itself, and it hands its proxy to the processes that it starts for them.

use std::collections::BTreeMap;
use std::io;
use std::net::{Ipv4Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::os::unix::net::UnixStream;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::Duration;

use nix::unistd::getuid;

use super::LIVE_INPUT_CODE;
use crate::reply::{AgentRefusal, AgentRefusalExt};

#[cfg(test)]
mod tests;

/// The loopback port of the relay. It is fixed, because the settings of the lane IDE name it and the IDE can outlive an
/// iteration.
pub(crate) const PROXY_PORT: u16 = 19517;

/// The hosts that a client reaches without the proxy: the Central proxy and the servers of the lane.
const DIRECT_HOSTS: &str = "localhost,127.0.0.1";

/// The relay of one live run. A drop ends its listener. An open connection ends with its client.
#[derive(Debug)]
pub(crate) struct GuestProxy {
    port: u16,
    stopped: Arc<AtomicBool>,
}

impl GuestProxy {
    /// Relays the loopback port `port` to `socket`, or answers `None` when the guest has no such socket.
    pub(crate) fn open(socket: &Path, port: u16) -> Result<Option<Self>, AgentRefusal> {
        let Ok(metadata) = socket.metadata() else {
            return Ok(None);
        };
        // The engine makes the guest end for root only.
        if metadata.uid() != getuid().as_raw() && metadata.permissions().mode() & 0o002 == 0 {
            let changed = Command::new("sudo").args(["-n", "chmod", "0666"]).arg(socket).status();
            if !changed.as_ref().is_ok_and(std::process::ExitStatus::success) {
                return Err(refused(format!(
                    "cannot open {} for the guest account: {changed:?}",
                    socket.display()
                )));
            }
        }
        let listener = TcpListener::bind(SocketAddr::from((Ipv4Addr::LOCALHOST, port)))
            .and_then(|listener| Ok((listener.local_addr()?.port(), listener)));
        let (port, listener) = listener.map_err(|error| refused(format!("cannot listen on the proxy port {port}: {error}")))?;
        let stopped = Arc::new(AtomicBool::new(false));
        let (socket, ended) = (socket.to_owned(), Arc::clone(&stopped));
        thread::spawn(move || accept(&listener, &socket, &ended));
        Ok(Some(Self { port, stopped }))
    }

    pub(crate) const fn port(&self) -> u16 {
        self.port
    }

    /// The variables of a process that reaches the network through the relay, in both cases, because clients disagree on
    /// the one that they read. There is no `HTTP_PROXY`, because the controller takes only `CONNECT`.
    pub(crate) fn environment(&self) -> BTreeMap<String, String> {
        let url = format!("http://127.0.0.1:{}", self.port);
        [
            ("HTTPS_PROXY", url.as_str()),
            ("https_proxy", &url),
            ("NO_PROXY", DIRECT_HOSTS),
            ("no_proxy", DIRECT_HOSTS),
        ]
        .map(|(name, value)| (name.to_owned(), value.to_owned()))
        .into()
    }

    /// The option file `proxy.settings.xml` of an IDE that reaches the network through the relay.
    pub(crate) fn ide_settings(&self) -> String {
        include_str!("proxy/proxy.settings.xml")
            .replace("{{port}}", &self.port.to_string())
            .replace("{{directHosts}}", DIRECT_HOSTS)
    }
}

impl Drop for GuestProxy {
    fn drop(&mut self) {
        self.stopped.store(true, Ordering::Release);
        // Wakes the accept, which then sees the flag.
        let _ = TcpStream::connect((Ipv4Addr::LOCALHOST, self.port));
    }
}

fn accept(listener: &TcpListener, socket: &Path, stopped: &AtomicBool) {
    for client in listener.incoming() {
        if stopped.load(Ordering::Acquire) {
            return;
        }
        match client {
            Ok(client) => {
                let socket: PathBuf = socket.to_owned();
                // A connection that breaks is for the client to report.
                thread::spawn(move || drop(relay(&client, &socket)));
            }
            // Out of descriptors, for one: a pause, so a lasting failure does not spin.
            Err(_) => thread::sleep(Duration::from_millis(100)),
        }
    }
}

/// Copies both ways until both ends are done. An end of one direction passes on as a half close.
fn relay(client: &TcpStream, socket: &Path) -> io::Result<()> {
    let controller = UnixStream::connect(socket)?;
    thread::scope(|scope| {
        scope.spawn(|| {
            let _ = io::copy(&mut &*client, &mut &controller);
            let _ = controller.shutdown(Shutdown::Write);
        });
        let _ = io::copy(&mut &controller, &mut &*client);
        let _ = client.shutdown(Shutdown::Write);
    });
    Ok(())
}

fn refused(message: impl Into<String>) -> AgentRefusal {
    AgentRefusal::refused(LIVE_INPUT_CODE, message)
}
