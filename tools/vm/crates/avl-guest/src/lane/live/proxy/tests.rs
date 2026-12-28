//! The relay of a live run over a Unix socket of the test in place of the controller.

use std::io::{Read, Write};
use std::os::unix::net::UnixListener;

use pretty_assertions::assert_eq;

use super::*;

#[test]
fn a_guest_without_the_socket_has_no_proxy() {
    let directory = tempfile::tempdir().unwrap();
    assert!(GuestProxy::open(&directory.path().join("absent.sock"), 0).unwrap().is_none());
}

#[test]
fn the_relay_carries_the_bytes_both_ways_until_it_ends() {
    let directory = tempfile::Builder::new().prefix("avl-relay-").tempdir_in("/tmp").unwrap();
    let socket = directory.path().join("p.sock");
    let controller = UnixListener::bind(&socket).unwrap();
    let served = thread::spawn(move || {
        let (mut stream, _) = controller.accept().unwrap();
        let mut request = String::new();
        stream.read_to_string(&mut request).unwrap();
        stream.write_all(b"answer").unwrap();
        request
    });
    let proxy = GuestProxy::open(&socket, 0).unwrap().unwrap();
    let port = proxy.port();

    let mut client = TcpStream::connect((Ipv4Addr::LOCALHOST, port)).unwrap();
    client.write_all(b"request").unwrap();
    client.shutdown(Shutdown::Write).unwrap();
    let mut answer = String::new();
    client.read_to_string(&mut answer).unwrap();

    assert_eq!(answer, "answer");
    assert_eq!(served.join().unwrap(), "request");
    let environment = proxy.environment();
    assert_eq!(environment["HTTPS_PROXY"], format!("http://127.0.0.1:{port}"));
    assert_eq!(environment["NO_PROXY"], "localhost,127.0.0.1");
    assert!(!environment.contains_key("HTTP_PROXY"));
    let settings = proxy.ide_settings();
    assert!(
        settings.contains(&format!("name=\"PROXY_PORT\" value=\"{port}\"")) && !settings.contains("{{"),
        "{settings}"
    );

    drop(proxy);
    let ended = (0..100).any(|_| {
        thread::sleep(Duration::from_millis(20));
        TcpListener::bind((Ipv4Addr::LOCALHOST, port)).is_ok()
    });
    assert!(ended, "the listener outlived the proxy");
}
