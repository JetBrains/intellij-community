//! The way out of a live run on a host-only worker.
//!
//! A worker on the host-only network of Apple `container` reaches no address outside the host, and the real agents of
//! the live lane need some. So a live run serves an HTTP proxy on the Unix socket that the worker mounts at
//! [`avl_wire::daemon::LIVE_PROXY_SOCKET`], and the lane daemon relays a loopback port of the guest to it. The proxy
//! lives as long as the run.
//!
//! It takes only `CONNECT <host>:443` for a host that the live context of the lane document names. The controller
//! resolves the name, so a VPN of the host applies. TLS goes end to end, and the proxy reads none of it.

use std::collections::BTreeSet;
use std::future::Future;
use std::io;
use std::path::Path;
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use avl_wire::program::lane::is_host_name;
use tokio::io::{AsyncReadExt as _, AsyncWriteExt as _, copy_bidirectional};
use tokio::net::{TcpStream, UnixListener, UnixStream};
use tokio::task::{JoinHandle, JoinSet};

#[cfg(test)]
mod tests;

/// The one port that the proxy connects to.
const HTTPS_PORT: u16 = 443;

/// The longest request head that the proxy reads.
const MAX_HEAD_BYTES: usize = 8 * 1024;

/// How long a client may take to send its request head.
const HEAD_TIMEOUT: Duration = Duration::from_secs(30);

/// How long a connect to an allowed host may take, over all addresses of its name.
const CONNECT_TIMEOUT: Duration = Duration::from_secs(20);

/// The most hosts that one list of [`Seen`] keeps, because the names come from the guest.
const MAX_SEEN: usize = 64;

/// The hosts that the guest asked for, by how the proxy answered.
#[derive(Debug, Default)]
pub(crate) struct Seen {
    pub reached: BTreeSet<String>,
    pub refused: BTreeSet<String>,
    pub failed: BTreeSet<String>,
}

impl Seen {
    /// One line for the run notes. A refused host is named with the field that allows it.
    pub(crate) fn note(&self) -> String {
        let listed = |hosts: &BTreeSet<String>| hosts.iter().map(String::as_str).collect::<Vec<_>>().join(", ");
        let mut note = if self.reached.is_empty() {
            "live proxy: the guest reached no host".to_owned()
        } else {
            format!("live proxy: the guest reached {}", listed(&self.reached))
        };
        if !self.failed.is_empty() {
            note.push_str(&format!("; no connection to {}", listed(&self.failed)));
        }
        if !self.refused.is_empty() {
            note.push_str(&format!(
                "; refused {}, which `live.proxyHosts` of the lane document does not name",
                listed(&self.refused)
            ));
        }
        note
    }
}

/// The proxy of one live run. A drop ends it with every connection that is open.
pub(crate) struct LiveProxy {
    task: JoinHandle<()>,
    seen: Arc<Mutex<Seen>>,
}

impl LiveProxy {
    /// Serves the socket `socket` for the hosts `allowed`, over the network of the host.
    pub(crate) fn start(socket: &Path, allowed: BTreeSet<String>) -> io::Result<Self> {
        Self::start_with(socket, allowed, |host: String| async move {
            tokio::time::timeout(CONNECT_TIMEOUT, TcpStream::connect((host.as_str(), HTTPS_PORT)))
                .await
                .map_err(|_elapsed| io::Error::from(io::ErrorKind::TimedOut))?
        })
    }

    /// [`LiveProxy::start`] with `open` in place of the connect to a host. Must run inside a tokio runtime.
    fn start_with<F, Fut>(socket: &Path, allowed: BTreeSet<String>, open: F) -> io::Result<Self>
    where
        F: Fn(String) -> Fut + Send + Sync + 'static,
        Fut: Future<Output = io::Result<TcpStream>> + Send + 'static,
    {
        // The file of an earlier listener stays, because the engine starts no container whose mount source is absent.
        match std::fs::remove_file(socket) {
            Err(error) if error.kind() != io::ErrorKind::NotFound => return Err(error),
            _ => {}
        }
        let listener = UnixListener::bind(socket)?;
        let seen = Arc::new(Mutex::new(Seen::default()));
        let shared = Arc::new(Shared {
            allowed,
            open,
            seen: Arc::clone(&seen),
        });
        let task = tokio::spawn(async move {
            let mut connections = JoinSet::new();
            loop {
                tokio::select! {
                    accepted = listener.accept() => match accepted {
                        Ok((client, _)) => {
                            let shared = Arc::clone(&shared);
                            // A connection that breaks is for the agent to report and to retry.
                            connections.spawn(async move { drop(shared.serve(client).await) });
                        }
                        // Out of descriptors, for one: a pause, so a lasting failure does not spin.
                        Err(_) => tokio::time::sleep(Duration::from_millis(100)).await,
                    },
                    Some(_) = connections.join_next(), if !connections.is_empty() => {}
                }
            }
        });
        Ok(Self { task, seen })
    }

    /// Ends the proxy and answers what the guest asked for. Nothing serves the socket after it.
    pub(crate) async fn finish(mut self) -> Seen {
        self.task.abort();
        // The answer is the abort itself.
        let _ = (&mut self.task).await;
        std::mem::take(&mut self.seen.lock().unwrap_or_else(PoisonError::into_inner))
    }
}

impl Drop for LiveProxy {
    fn drop(&mut self) {
        self.task.abort();
    }
}

struct Shared<F> {
    allowed: BTreeSet<String>,
    open: F,
    seen: Arc<Mutex<Seen>>,
}

/// What a request head asks for.
#[derive(Debug, PartialEq, Eq)]
enum Request {
    Connect {
        host: String,
        port: u16,
    },
    /// Another method, or a target that is no host name with a port.
    Other,
}

impl<F, Fut> Shared<F>
where
    F: Fn(String) -> Fut,
    Fut: Future<Output = io::Result<TcpStream>>,
{
    async fn serve(&self, mut client: UnixStream) -> io::Result<()> {
        let head = tokio::time::timeout(HEAD_TIMEOUT, read_head(&mut client))
            .await
            .map_err(|_elapsed| io::Error::from(io::ErrorKind::TimedOut))??;
        let Some((head, rest)) = head else {
            return answer(&mut client, "431 Request Header Fields Too Large", "the request head is too long").await;
        };
        let Request::Connect { host, port } = parse(&head) else {
            return answer(
                &mut client,
                "405 Method Not Allowed",
                "the live proxy takes only CONNECT <host>:443",
            )
            .await;
        };
        if port != HTTPS_PORT || !self.allowed.contains(&host) {
            self.record(|seen| &mut seen.refused, format!("{host}:{port}"));
            let reason = format!("live.proxyHosts of the lane document does not name {host}, or the port {port} is not {HTTPS_PORT}");
            return answer(&mut client, "403 Forbidden", &reason).await;
        }
        let Ok(mut server) = (self.open)(host.clone()).await else {
            self.record(|seen| &mut seen.failed, host.clone());
            return answer(&mut client, "502 Bad Gateway", &format!("the host cannot connect to {host}")).await;
        };
        self.record(|seen| &mut seen.reached, host);
        client.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n").await?;
        server.write_all(&rest).await?;
        copy_bidirectional(&mut client, &mut server).await?;
        Ok(())
    }

    fn record(&self, list: impl FnOnce(&mut Seen) -> &mut BTreeSet<String>, host: String) {
        let mut seen = self.seen.lock().unwrap_or_else(PoisonError::into_inner);
        let list = list(&mut seen);
        if list.len() < MAX_SEEN {
            list.insert(host);
        }
    }
}

/// The request head and the bytes after it, or `None` when the head is longer than [`MAX_HEAD_BYTES`].
async fn read_head(client: &mut UnixStream) -> io::Result<Option<(Vec<u8>, Vec<u8>)>> {
    let mut bytes = Vec::with_capacity(512);
    loop {
        if let Some(end) = bytes.windows(4).position(|window| window == b"\r\n\r\n") {
            let rest = bytes.split_off(end + 4);
            return Ok(Some((bytes, rest)));
        }
        if bytes.len() >= MAX_HEAD_BYTES {
            return Ok(None);
        }
        if client.read_buf(&mut bytes).await? == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
    }
}

fn parse(head: &[u8]) -> Request {
    let parsed = || {
        let line = std::str::from_utf8(head).ok()?.lines().next()?;
        let mut words = line.split(' ');
        let target = words.next().filter(|method| *method == "CONNECT").and_then(|_| words.next())?;
        let (host, port) = target.rsplit_once(':')?;
        let host = host.to_ascii_lowercase();
        is_host_name(&host).then_some(Request::Connect {
            host,
            port: port.parse().ok()?,
        })
    };
    parsed().unwrap_or(Request::Other)
}

async fn answer(client: &mut UnixStream, status: &str, reason: &str) -> io::Result<()> {
    let head = format!(
        "HTTP/1.1 {status}\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        reason.len()
    );
    client.write_all(head.as_bytes()).await?;
    client.write_all(reason.as_bytes()).await
}
