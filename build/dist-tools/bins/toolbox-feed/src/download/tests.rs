use std::sync::atomic::{AtomicUsize, Ordering};

use testkit::http::{Answer, Server};
use testkit::{TempDir, read_text, require_absent, write_file};

use super::*;

/// Downloads from a server that answers with `statuses`, the last of them again and again. Returns the count of the
/// requests and the result.
fn download_from(directory: &TempDir, credentials: &str, statuses: &'static [u16]) -> (usize, anyhow::Result<()>) {
    let next = AtomicUsize::new(0);
    let server = Server::start(move |_| {
        let index = next.fetch_add(1, Ordering::SeqCst).min(statuses.len() - 1);
        Answer::new(statuses[index], "content")
    });
    write_file(directory.join("credentials"), credentials);
    let result = download_with_delay(
        &format!("{}/generator.zip", server.url()),
        Path::new(&directory.join("credentials")),
        Path::new(&directory.join("generator.zip")),
        Duration::ZERO,
    );
    let requests = server.requests();
    for request in &requests {
        assert_eq!(request.header("authorization"), Some("Basic dXNlcjpwYXNzd29yZA=="));
    }
    (requests.len(), result)
}

#[test]
fn retries_a_transient_failure() {
    let directory = TempDir::new();
    let (requests, result) = download_from(&directory, "user\npassword\n", &[503, 429, 200]);
    result.unwrap();
    assert_eq!(requests, 3);
    assert_eq!(read_text(directory.join("generator.zip")), "content");
}

#[test]
fn stops_at_a_permanent_failure() {
    let directory = TempDir::new();
    let (requests, result) = download_from(&directory, "user\npassword\n", &[401]);
    let error = format!("{:#}", result.unwrap_err());
    assert_eq!(requests, 1);
    assert!(error.starts_with("cannot download http") && error.contains("401"), "{error}");
    assert!(!error.contains("password"), "{error}");
    require_absent(directory.join("generator.zip"));
}

#[test]
fn gives_up_after_three_attempts() {
    let directory = TempDir::new();
    let (requests, result) = download_from(&directory, "user\npassword\n", &[500]);
    assert_eq!(requests, 3);
    testkit::require_error(result, "500");
}

#[test]
fn refuses_incomplete_credentials() {
    let directory = TempDir::new();
    for credentials in ["", "user\n", "user\n\n", "user\npassword\nmore\n"] {
        let (requests, result) = download_from(&directory, credentials, &[200]);
        assert_eq!(requests, 0);
        let error = format!("{:#}", result.unwrap_err());
        assert!(!error.contains("more"), "{error}");
    }
}
