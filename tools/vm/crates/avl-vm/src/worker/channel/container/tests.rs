//! The two ways into an Apple `container` worker that need no `exec -i`.

use std::io::ErrorKind;
use std::time::Duration;

use pretty_assertions::assert_eq;
use tokio::io::{AsyncReadExt as _, AsyncWriteExt as _};
use tokio::net::UnixListener;

use super::*;
use crate::worker::testing::{Fixture, ctx, manager_over};
use crate::worker::worker::builds_nothing;

fn words(words: &[&str]) -> Vec<String> {
    words.iter().map(|word| (*word).to_owned()).collect()
}

/// The production channel of the first worker of `fixture`, and not the channel of the suite.
fn channel(fixture: &Fixture) -> Arc<dyn Channel> {
    manager_over(&fixture.settings, fixture.runner(), None, builds_nothing()).channel(fixture.worker(0))
}

/// The stdin of a command travels as a file of the inbox, never with `-i`, and no file stays there. The content is in no
/// argv. A command without stdin runs as it is.
#[tokio::test]
async fn a_command_with_stdin_reads_a_file_of_the_inbox() {
    let fixture = Fixture::docker_container();
    let worker = fixture.worker(0);
    prepare_host(&fixture.settings, worker).unwrap();
    let channel = channel(&fixture);
    let options = SpawnOptions {
        stdin: Some(b"secret content".to_vec()),
        ..SpawnOptions::within(Duration::from_mins(1))
    };
    channel.exec(&ctx(), &words(&["/usr/bin/tee", "/x"]), &options).await.unwrap();
    let calls = fixture.fake.argvs();
    let call = calls.last().unwrap();
    assert_eq!(call[..5], words(&["exec", worker, "/bin/sh", "-c", WITH_STDIN]));
    assert!(call[5].starts_with("/mnt/air-inbox/.stdin-"), "{call:?}");
    assert_eq!(call[6..], words(&["/usr/bin/tee", "/x"]));
    let inbox = fixture.settings.container_inbox_dir(worker);
    assert_eq!(std::fs::read_dir(inbox).unwrap().count(), 0);

    channel
        .exec(&ctx(), &words(&["/usr/bin/true"]), &SpawnOptions::within(Duration::from_mins(1)))
        .await
        .unwrap();
    assert_eq!(fixture.fake.argvs().last().unwrap()[..], words(&["exec", worker, "/usr/bin/true"]));
}

/// The shell line gives the file to the command as stdin and keeps each word and the exit code of the command.
#[test]
fn the_shell_line_keeps_the_words_and_the_exit_code() {
    let root = tempfile::tempdir().unwrap();
    let file = root.path().join("a file");
    std::fs::write(&file, "content").unwrap();
    let output = std::process::Command::new("/bin/sh")
        .args(["-c", WITH_STDIN])
        .arg(&file)
        .args(["/bin/sh", "-c", "cat; printf '|%s' \"$@\"; exit 7", "sh", "a b", "$c"])
        .output()
        .unwrap();
    assert_eq!(String::from_utf8_lossy(&output.stdout), "content|a b|$c");
    assert_eq!(output.status.code(), Some(7));
}

/// A connect goes to the published socket and starts no process. Another port is refused by name.
#[tokio::test]
async fn a_connect_to_the_daemon_port_goes_to_the_published_socket() {
    let fixture = Fixture::docker_container();
    let worker = fixture.worker(0);
    prepare_host(&fixture.settings, worker).unwrap();
    let listener = UnixListener::bind(fixture.settings.container_socket_path(worker)).unwrap();
    let served = tokio::spawn(async move {
        let (mut connection, _) = listener.accept().await.unwrap();
        let mut request = [0; 7];
        connection.read_exact(&mut request).await.unwrap();
        connection.write_all(&request).await.unwrap();
    });
    let channel = channel(&fixture);
    let port = fixture.settings.daemon.port;
    let mut stream = channel.connect(&ctx(), port).await.unwrap();
    stream.write_all(b"request").await.unwrap();
    let mut reply = Vec::new();
    stream.read_to_end(&mut reply).await.unwrap();
    assert_eq!(reply, b"request");
    served.await.unwrap();
    assert!(!fixture.fake.saw_call_containing("exec"), "{:?}", fixture.fake.calls());

    let refusal = channel.connect(&ctx(), port + 1).await.unwrap_err();
    assert_eq!(refusal.code, "container_port_not_published");
}

/// A socket that is not there, and an engine that accepts and then ends the connection because no daemon listens, are
/// both a refused connection at the first read. The poll of a daemon start waits on that.
#[tokio::test]
async fn a_daemon_that_does_not_listen_is_a_refused_connection() {
    let root = tempfile::tempdir_in("/tmp").unwrap();
    let path = root.path().join("daemon.sock");
    let mut stream = connect_socket(&path, "air-docker-1").await;
    let error = stream.read(&mut [0; 16]).await.unwrap_err();
    assert_eq!(error.kind(), ErrorKind::ConnectionRefused, "{error}");

    let listener = UnixListener::bind(&path).unwrap();
    let served = tokio::spawn(async move { drop(listener.accept().await.unwrap()) });
    let mut stream = connect_socket(&path, "air-docker-1").await;
    served.await.unwrap();
    let error = stream.read(&mut [0; 16]).await.unwrap_err();
    assert_eq!(error.kind(), ErrorKind::ConnectionRefused, "{error}");
    assert!(error.to_string().contains("nothing listens behind"), "{error}");
    let error = stream.write_all(b"request").await.unwrap_err();
    assert_eq!(error.kind(), ErrorKind::ConnectionRefused, "{error}");
}

/// A create removes the socket file that a killed runtime left, because the engine refuses to create over it. A path
/// that the engine cannot use is refused before the engine sees it.
#[test]
fn a_create_removes_a_stale_socket_and_refuses_a_path_it_cannot_declare() {
    let fixture = Fixture::docker_container();
    let worker = fixture.worker(0);
    let socket = fixture.settings.container_socket_path(worker);
    std::fs::write(&socket, "").unwrap();
    prepare_host(&fixture.settings, worker).unwrap();
    assert!(!socket.exists());

    for directory in ["/tmp/a:b".to_owned(), format!("/tmp/{}", "x".repeat(MAX_SOCKET_PATH_BYTES))] {
        let fixture = Fixture::docker_builder()
            .container_engine()
            .env("AIR_VM_CONTAINER_SOCKET_DIR", &directory)
            .build();
        let refusal = create_arguments(&fixture.settings, fixture.worker(0)).unwrap_err();
        assert_eq!(refusal.code, "unsafe_share_path", "{directory}");
    }
}
