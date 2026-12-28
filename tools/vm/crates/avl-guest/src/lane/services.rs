//! The lane services: the fake ACP registry, the JetBrains Cloud emulator, the feedback capture and the Codex mock
//! model. The lane IDE talks to them instead of production, and an in-IDE body steers them through the control route
//! `/_lane/<service>/` of each one.
//!
//! A [Service] owns one listener, on loopback for a lane service. One thread accepts, and each connection gets a thread
//! of its own, so an answer that waits holds only its own request. A WebSocket upgrade keeps that thread for its
//! connection. Each service keeps its state behind one mutex. There is no async runtime, because the guest agent pins
//! its crate closure. The control channel of the lane daemon is a [Service] too, on the address that the controller
//! names.

use std::io::BufReader;
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use self::http::{Request, RequestError, Response};

use crate::reply::{AgentRefusal, AgentRefusalExt};

pub(crate) mod cloud;
pub(crate) mod codex;
pub(crate) mod control;
pub(crate) mod feedback;
pub(crate) mod http;
pub(crate) mod registry;
#[cfg(test)]
pub(crate) mod testing;
#[cfg(test)]
mod tests;

/// The refusal code of a listener that cannot bind its port.
pub(crate) const BIND_CODE: &str = "lane_service_bind";

/// Bounds the wait for each read and each write of one connection, so a client that stops halfway frees its thread.
const SOCKET_TIMEOUT: Duration = Duration::from_secs(60);

/// What a service answers, and what it ends when it stops.
pub(crate) trait Handler: Send + Sync + 'static {
    /// The largest request body that the service reads. A larger one gets a 413.
    const MAX_BODY_BYTES: usize = http::MAX_BODY_BYTES;

    /// Whether a connection carries more than one request. A connection without a request for [`SOCKET_TIMEOUT`] ends.
    const KEEP_ALIVE: bool = false;

    /// Answers one request of the IDE. A request of the control route goes to [`Handler::control`].
    fn handle(&self, request: &Request) -> Response;

    /// Answers the request of the control route `route`, the path after `/_lane/<name>/`. Only a service that
    /// [`Service::start`] started has a control route.
    fn control(&self, request: &Request, _route: &str) -> Response {
        control::unknown_route(request)
    }

    /// Ends every wait of an answer in flight. The service calls it when it stops.
    fn stop(&self) {}
}

/// One service on a port. It stops on drop: the listener closes, and every answer that waits ends.
pub(crate) struct Service<H: Handler> {
    address: SocketAddr,
    handler: Arc<H>,
    stopping: Arc<AtomicBool>,
    acceptor: Option<JoinHandle<()>>,
}

impl<H: Handler> Service<H> {
    /// Binds `127.0.0.1:<port>` and serves the handler that `handler` builds for the bound address. The port 0 binds
    /// any free port. `name` names the threads, a refusal and the control route `/_lane/<name>/`, whose requests carry
    /// the lane-service token `token`.
    pub(crate) fn start(name: &'static str, port: u16, token: &str, handler: impl FnOnce(SocketAddr) -> H) -> Result<Self, AgentRefusal> {
        Self::listen(name, SocketAddr::from((Ipv4Addr::LOCALHOST, port)), Some(Arc::from(token)), handler)
    }

    /// Binds `address` and serves the handler that `handler` builds for the bound address, without a control route. The
    /// port 0 binds any free port. `name` names the threads and a refusal.
    pub(crate) fn bind(name: &'static str, address: SocketAddr, handler: impl FnOnce(SocketAddr) -> H) -> Result<Self, AgentRefusal> {
        Self::listen(name, address, None, handler)
    }

    /// Binds `address` and serves the handler that `handler` builds for the bound address. A service with a `token`
    /// has the control route `/_lane/<name>/`.
    fn listen(
        name: &'static str,
        address: SocketAddr,
        token: Option<Arc<str>>,
        handler: impl FnOnce(SocketAddr) -> H,
    ) -> Result<Self, AgentRefusal> {
        let listener = TcpListener::bind(address)
            .map_err(|error| AgentRefusal::failure(BIND_CODE, format!("the lane {name} cannot bind {address}: {error}")))?;
        let address = listener
            .local_addr()
            .map_err(|error| AgentRefusal::failure(BIND_CODE, format!("the lane {name} has no bound address: {error}")))?;
        let handler = Arc::new(handler(address));
        let stopping = Arc::new(AtomicBool::new(false));
        let acceptor = {
            let (handler, stopping) = (handler.clone(), stopping.clone());
            thread::Builder::new()
                .name(format!("lane-{name}-accept"))
                .spawn(move || accept(name, token.as_ref(), &listener, &handler, &stopping))
                .map_err(|error| AgentRefusal::failure(BIND_CODE, format!("the lane {name} cannot start its thread: {error}")))?
        };
        Ok(Self {
            address,
            handler,
            stopping,
            acceptor: Some(acceptor),
        })
    }

    /// The bound address.
    pub(crate) const fn address(&self) -> SocketAddr {
        self.address
    }

    /// The base URL of the service, `http://127.0.0.1:<port>`.
    pub(crate) fn url(&self) -> String {
        format!("http://{}", self.address)
    }

    /// The handler, for what the service states about itself, such as the properties of the IDE launch.
    pub(crate) fn handler(&self) -> &H {
        &self.handler
    }
}

impl<H: Handler> Drop for Service<H> {
    fn drop(&mut self) {
        self.stopping.store(true, Ordering::SeqCst);
        self.handler.stop();
        // Wakes the accept loop so it sees the flag. A listener on every interface also listens on loopback.
        let mut wake = self.address;
        if wake.ip().is_unspecified() {
            wake.set_ip(Ipv4Addr::LOCALHOST.into());
        }
        let _ = TcpStream::connect_timeout(&wake, Duration::from_secs(1));
        if let Some(acceptor) = self.acceptor.take() {
            let _ = acceptor.join();
        }
    }
}

fn accept<H: Handler>(name: &'static str, token: Option<&Arc<str>>, listener: &TcpListener, handler: &Arc<H>, stopping: &AtomicBool) {
    for stream in listener.incoming() {
        if stopping.load(Ordering::SeqCst) {
            return;
        }
        let Ok(stream) = stream else { continue };
        let handler = handler.clone();
        let token = token.cloned();
        // A connection without a thread gets no answer, and its client sees the end of the connection.
        let _ = thread::Builder::new()
            .name(format!("lane-{name}-connection"))
            .spawn(move || serve(stream, &*handler, token.as_deref().map(|token| (name, token))));
    }
}

/// Answers `request`: a request of the control route `route`, a name and a token, with [`Handler::control`] or its
/// refusal, and any other request with [`Handler::handle`].
fn answer<H: Handler>(handler: &H, route: Option<(&str, &str)>, request: &Request) -> Response {
    match route.and_then(|(name, token)| control::route(request, name, token)) {
        Some(Ok(route)) => handler.control(request, route),
        Some(Err(refusal)) => refusal,
        None => handler.handle(request),
    }
}

/// Answers the requests of one connection: one request, or each one until the client ends the connection when the handler
/// has [`Handler::KEEP_ALIVE`].
fn serve<H: Handler>(stream: TcpStream, handler: &H, route: Option<(&str, &str)>) {
    let _ = stream.set_read_timeout(Some(SOCKET_TIMEOUT));
    let _ = stream.set_write_timeout(Some(SOCKET_TIMEOUT));
    if H::KEEP_ALIVE {
        // The head and the body of an answer are two writes. Without this, the second one of a kept connection waits for
        // the acknowledgement of the first.
        let _ = stream.set_nodelay(true);
    }
    let mut reader = BufReader::new(&stream);
    let mut writer = &stream;
    let upgrade = loop {
        let (response, head_only, keep) = match http::read_request(&mut reader, H::MAX_BODY_BYTES) {
            Ok(request) => {
                let response = answer(handler, route, &request);
                let whole = !matches!(response.body, http::Body::Truncated { .. });
                (
                    response,
                    request.method == "HEAD",
                    H::KEEP_ALIVE && whole && request.keeps_connection(),
                )
            }
            Err(RequestError::Closed) => return,
            Err(RequestError::Malformed(message)) => (control::refuse(400, "bad_request", &message), false, false),
            Err(RequestError::TooLarge) => (
                control::refuse(
                    413,
                    "body_too_large",
                    &format!("a request body is at most {} bytes", H::MAX_BODY_BYTES),
                ),
                false,
                false,
            ),
        };
        match http::write_response(&mut writer, response, head_only, keep) {
            Ok(None) if keep => {}
            Ok(upgrade) => break upgrade,
            Err(_broken) => break None,
        }
    };
    if let Some(upgraded) = upgrade {
        upgraded(stream);
        return;
    }
    let _ = stream.shutdown(std::net::Shutdown::Both);
}
