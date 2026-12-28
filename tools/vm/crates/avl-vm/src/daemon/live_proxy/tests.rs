//! The proxy of a live run over a Unix socket and a local server in place of the hosts.

use pretty_assertions::assert_eq;
use tokio::net::TcpListener;

use super::*;

/// A proxy that allows `api.example.com` and `down.example.com`. Every allowed host but the second is a local server
/// that answers each connection with `echo:` and the first bytes that it reads.
struct Fixture {
    directory: tempfile::TempDir,
    proxy: LiveProxy,
}

impl Fixture {
    async fn new() -> Self {
        let directory = tempfile::Builder::new().prefix("avl-proxy-").tempdir_in("/tmp").unwrap();
        let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = server.local_addr().unwrap();
        tokio::spawn(async move {
            while let Ok((mut stream, _)) = server.accept().await {
                tokio::spawn(async move {
                    let mut bytes = [0; 64];
                    while let Ok(read @ 1..) = stream.read(&mut bytes).await {
                        stream.write_all(b"echo:").await.unwrap();
                        stream.write_all(&bytes[..read]).await.unwrap();
                    }
                });
            }
        });
        let allowed = ["api.example.com", "down.example.com"].map(str::to_owned).into();
        let proxy = LiveProxy::start_with(&directory.path().join("p.sock"), allowed, move |host| async move {
            if host == "down.example.com" {
                return Err(io::ErrorKind::ConnectionRefused.into());
            }
            TcpStream::connect(address).await
        })
        .unwrap();
        Self { directory, proxy }
    }

    async fn connect(&self) -> UnixStream {
        UnixStream::connect(self.directory.path().join("p.sock")).await.unwrap()
    }

    /// The whole answer to `request` of a connection that the proxy closes.
    async fn answer(&self, request: &str) -> String {
        let mut client = self.connect().await;
        client.write_all(request.as_bytes()).await.unwrap();
        let mut answer = String::new();
        client.read_to_string(&mut answer).await.unwrap();
        answer
    }
}

async fn read_exactly(client: &mut UnixStream, expected: &str) {
    let mut bytes = vec![0; expected.len()];
    client.read_exact(&mut bytes).await.unwrap();
    assert_eq!(String::from_utf8(bytes).unwrap(), expected);
}

#[tokio::test]
async fn an_allowed_host_gets_a_tunnel_with_the_bytes_after_the_head() {
    let fixture = Fixture::new().await;
    let mut client = fixture.connect().await;
    client
        .write_all(b"CONNECT API.example.com:443 HTTP/1.1\r\nHost: api.example.com\r\n\r\nfirst")
        .await
        .unwrap();
    read_exactly(&mut client, "HTTP/1.1 200 Connection Established\r\n\r\necho:first").await;
    client.write_all(b"second").await.unwrap();
    read_exactly(&mut client, "echo:second").await;
    assert_eq!(fixture.proxy.finish().await.note(), "live proxy: the guest reached api.example.com");
}

#[tokio::test]
async fn another_host_another_port_and_a_plain_request_are_refused() {
    let fixture = Fixture::new().await;
    for target in ["evil.example.com:443", "api.example.com:80", "api.example.com.evil.com:443"] {
        let answer = fixture.answer(&format!("CONNECT {target} HTTP/1.1\r\n\r\n")).await;
        assert!(answer.starts_with("HTTP/1.1 403 "), "{target}: {answer}");
    }
    for request in [
        "GET http://api.example.com/ HTTP/1.1\r\n\r\n",
        "CONNECT 10.0.0.1:443 HTTP/1.1\r\n\r\n",
        "CONNECT [::1]:443 HTTP/1.1\r\n\r\n",
        "CONNECT api.example.com HTTP/1.1\r\n\r\n",
    ] {
        let answer = fixture.answer(request).await;
        assert!(answer.starts_with("HTTP/1.1 405 "), "{request}: {answer}");
    }
    assert_eq!(
        fixture.proxy.finish().await.note(),
        "live proxy: the guest reached no host; refused api.example.com.evil.com:443, api.example.com:80, evil.example.com:443, \
         which `live.proxyHosts` of the lane document does not name"
    );
}

#[tokio::test]
async fn a_host_that_does_not_connect_is_a_bad_gateway() {
    let fixture = Fixture::new().await;
    let answer = fixture.answer("CONNECT down.example.com:443 HTTP/1.1\r\n\r\n").await;
    assert!(answer.starts_with("HTTP/1.1 502 "), "{answer}");
    assert_eq!(
        fixture.proxy.finish().await.note(),
        "live proxy: the guest reached no host; no connection to down.example.com"
    );
}

#[tokio::test]
async fn a_head_without_an_end_is_refused() {
    let fixture = Fixture::new().await;
    let answer = fixture.answer(&"x".repeat(MAX_HEAD_BYTES)).await;
    assert!(answer.starts_with("HTTP/1.1 431 "), "{answer}");
}

/// The end of a run closes the open tunnels and leaves the socket file, which the engine needs to start the container.
/// The next run serves the same path.
#[tokio::test]
async fn the_end_of_the_proxy_closes_its_tunnels_and_keeps_the_socket_file() {
    let Fixture { directory, proxy } = Fixture::new().await;
    let socket = directory.path().join("p.sock");
    let mut client = UnixStream::connect(&socket).await.unwrap();
    client.write_all(b"CONNECT api.example.com:443 HTTP/1.1\r\n\r\n").await.unwrap();
    read_exactly(&mut client, "HTTP/1.1 200 Connection Established\r\n\r\n").await;

    proxy.finish().await;

    assert_eq!(client.read(&mut [0; 1]).await.unwrap_or(0), 0);
    UnixStream::connect(&socket).await.unwrap_err();
    assert!(socket.exists());
    let _next = LiveProxy::start(&socket, BTreeSet::new()).unwrap();
    UnixStream::connect(&socket).await.unwrap();
}
