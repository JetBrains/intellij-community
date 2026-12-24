//! The tests that run the binary as the `codesign` crate does.
//!
//! The tests read the path of the binary from `CARGO_BIN_EXE_codesign-client` at run time. Where the variable is absent,
//! each test skips with a message.

#![expect(clippy::tests_outside_test_module, reason = "a Cargo integration test has no #[cfg(test)] module")]

use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use codesign::{ClientOptions, Credentials, SignFileRequest, sign_file};
use testkit::http::{Answer, Server};

fn binary() -> Option<PathBuf> {
    if let Some(path) = std::env::var_os("CARGO_BIN_EXE_codesign-client") {
        // Bazel names the binary relative to the start directory, and each run starts the binary in another directory.
        Some(std::path::absolute(path).unwrap())
    } else {
        eprintln!("CARGO_BIN_EXE_codesign-client is not set; run `cargo test` to include the binary");
        None
    }
}

fn sign(binary: &std::path::Path, server: &Server, dir: &testkit::TempDir) -> anyhow::Result<PathBuf> {
    let credentials = dir.path().join("credentials");
    testkit::write_file(
        &credentials,
        format!(
            "SERVICE_ACCOUNT_NAME=robot\nSERVICE_ACCOUNT_TOKEN=account-secret\nSERVICE_URL={}\n",
            server.url()
        ),
    );
    let file = dir.path().join("probe.exe");
    testkit::write_file(&file, "unsigned");
    sign_file(&SignFileRequest {
        client: binary,
        options: &ClientOptions {
            content_type: "application/x-exe".to_owned(),
            extensions: vec![("jsign_replace".to_owned(), "true".to_owned())],
        },
        credentials: Some(&Credentials::read(&credentials)?),
        work_dir: &dir.path().join("work"),
        file: &file,
    })
}

#[test]
fn the_codesign_crate_signs_a_file_with_the_binary() {
    let Some(binary) = binary() else { return };
    let url = Arc::new(Mutex::new(String::new()));
    let known_url = Arc::clone(&url);
    let server = Server::start(move |request| {
        let body = match request.path.as_str() {
            "/auth" => r#"{"token":"access"}"#.to_owned(),
            "/api/v1/put-task" => r#"{"id":"1","state":0}"#.to_owned(),
            "/api/v1/get-task/1" => r#"{"id":"1","state":2}"#.to_owned(),
            "/api/v1/get-artifact-url/1" => format!(r#"{{"url":"{}/signed"}}"#, known_url.lock().unwrap()),
            "/signed" => "signed".to_owned(),
            path => panic!("unexpected request {path}"),
        };
        Answer::new(200, body)
    });
    *url.lock().unwrap() = server.url();
    let dir = testkit::TempDir::new();
    let signed = sign(&binary, &server, &dir).unwrap();
    assert_eq!(testkit::read_text(signed), "signed");

    let requests = server.requests();
    let upload = requests.iter().find(|request| request.method == "POST").unwrap();
    assert_eq!(upload.header("content-length"), Some("8"));
    assert_eq!(upload.header("transfer-encoding"), None);
    assert_eq!(upload.query, "name=probe.exe&max_wait_seconds=1800&jsign_replace=true");
}

#[test]
fn the_codesign_crate_does_not_repeat_a_refused_login() {
    let Some(binary) = binary() else { return };
    let server = Server::start(|_| Answer::new(401, r#"{"status":"error","error":"wrong account"}"#));
    let dir = testkit::TempDir::new();
    let text = format!("{:#}", sign(&binary, &server, &dir).unwrap_err());
    assert!(text.contains("cannot log in: status 401 Unauthorized: wrong account"), "{text}");
    assert!(!text.contains("account-secret"), "{text}");
    assert_eq!(server.requests().len(), 1);
}
