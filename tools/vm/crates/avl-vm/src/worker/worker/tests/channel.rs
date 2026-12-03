//! The guest channel and the connect of each backend.

use pretty_assertions::assert_eq;

use super::*;

// --- the guest channel ---------------------------------------------------------------------------------------

/// A tty is asked for exactly when there is stdin to carry. Without it the one caller that writes a file into the
/// guest produces an empty file and exits 0, which is a failure nothing downstream can see.
#[tokio::test]
async fn the_guest_channel_asks_for_a_tty_only_when_there_is_stdin() {
    let fixture = Fixture::macos();
    // The hypervisor-backed channel, not the suite's: the argv shape is the subject here.
    let manager = manager_over(&fixture.settings, fixture.runner(), None, builds_nothing());
    let channel = manager.channel(fixture.worker(0));

    channel
        .exec(&ctx(), &words(["/usr/bin/true"]), &SpawnOptions::within(Duration::from_mins(1)))
        .await
        .unwrap();
    assert!(!fixture.fake.saw_call_containing("exec -i"));
    let with_stdin = SpawnOptions {
        stdin: Some(b"content".to_vec()),
        ..SpawnOptions::within(Duration::from_mins(1))
    };
    channel.exec(&ctx(), &words(["/usr/bin/tee", "/tmp/x"]), &with_stdin).await.unwrap();
    assert!(
        fixture
            .fake
            .saw_call_containing(&format!("exec -i {} /usr/bin/tee", fixture.worker(0))),
        "{:?}",
        fixture.fake.calls()
    );
}

/// A loopback listener that answers `reply` to its first connection and then closes it.
async fn one_reply(reply: &'static [u8]) -> (u16, tokio::task::JoinHandle<()>) {
    use tokio::io::AsyncWriteExt as _;
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let served = tokio::spawn(async move {
        let (mut connection, _) = listener.accept().await.unwrap();
        connection.write_all(reply).await.unwrap();
    });
    (port, served)
}

async fn read_all(channel: &dyn Channel, port: u16) -> Vec<u8> {
    use tokio::io::AsyncReadExt as _;
    let mut stream = channel.connect(&ctx(), port).await.unwrap();
    let mut received = Vec::new();
    tokio::time::timeout(Duration::from_secs(20), stream.read_to_end(&mut received))
        .await
        .expect("the relay did not end")
        .unwrap();
    received
}

/// A connect is the agent's `relay` verb over the exec channel, with stdin carried: on Tart that is `-i`, and the
/// agent is the installed one, run without the worker prefix. The fake `tart` bridges the relay to a loopback
/// listener, so the bytes cross the production stream too.
#[tokio::test]
async fn a_tart_connect_is_the_installed_agent_relay_with_stdin_carried() {
    let fixture = Fixture::macos();
    let manager = manager_over(&fixture.settings, fixture.runner(), None, builds_nothing());
    let worker = fixture.worker(0);
    let channel = manager.channel(worker);
    let (port, served) = one_reply(b"HTTP/1.1 200 OK\r\n\r\n").await;
    assert_eq!(read_all(channel.as_ref(), port).await, b"HTTP/1.1 200 OK\r\n\r\n");
    served.await.unwrap();
    let port = port.to_string();
    assert_eq!(
        fixture.fake.argvs().last().map(Vec::as_slice),
        Some(words(["exec", "-i", worker, &fixture.settings.vm_agent, AgentVerb::Relay.as_str(), &port]).as_slice())
    );
}

/// A macOS pool on Parallels, the manager over it, and its first worker.
fn parallels_manager() -> (avl_host_testkit::HostPool, Manager, String) {
    let pool = avl_host_testkit::HostPool::builder(Backend::Parallels, GuestOs::Macos, crate::worker::tart::MINIMUM_VERSION)
        .with_parallels()
        .build();
    let manager = manager_over(&pool.settings, pool.runner(), None, builds_nothing());
    let worker = pool.settings.workers[0].clone();
    (pool, manager, worker)
}

/// On Parallels the relay is one shell string, like every guest command there, and no tty flag is passed.
#[tokio::test]
async fn a_parallels_connect_is_the_installed_agent_relay_in_one_shell_string() {
    let (pool, manager, worker) = parallels_manager();
    let channel = manager.channel(&worker);
    let (port, served) = one_reply(b"from the macOS guest").await;
    assert_eq!(read_all(channel.as_ref(), port).await, b"from the macOS guest");
    served.await.unwrap();
    let line = format!("'{}' '{}' '{port}'", pool.settings.vm_agent, AgentVerb::Relay.as_str());
    assert_eq!(
        pool.fake.argvs().last().map(Vec::as_slice),
        Some(words(["exec", &worker, &line]).as_slice())
    );
}

/// A Parallels VM that does not run, a suspended or a stopped one, runs nothing, so a release frees its lease without
/// starting it. A running VM has a guest that the commands must reach.
#[tokio::test]
async fn a_parallels_vm_that_does_not_run_runs_nothing() {
    let (pool, manager, worker) = parallels_manager();
    for (status, runs_nothing) in [("suspended", true), ("stopped", true), ("running", false)] {
        pool.fake.answer(Answer::Status, format!("VM \"{worker}\" exist {status}\n"));
        assert_eq!(manager.runs_nothing(&ctx(), &worker).await.unwrap(), runs_nothing, "{status}");
    }
    assert!(!pool.fake.saw_call_containing("start"), "{:?}", pool.fake.calls());
}

/// A connect to a port where nothing listens is a refused connection at the first read, with the reason, as the
/// HTTP client expects of a socket.
#[tokio::test]
async fn a_connect_to_a_closed_port_is_refused_at_the_first_read() {
    use tokio::io::AsyncReadExt as _;
    let fixture = Fixture::macos();
    let manager = manager_over(&fixture.settings, fixture.runner(), None, builds_nothing());
    let channel = manager.channel(fixture.worker(0));
    let (port, _held) = avl_testkit::closed_port().await;
    let mut stream = channel.connect(&ctx(), port).await.unwrap();
    let error = stream.read(&mut [0; 16]).await.unwrap_err();
    assert_eq!(error.kind(), std::io::ErrorKind::ConnectionRefused, "{error}");
    assert!(error.to_string().contains("relay"), "{error}");
}

/// A peer that is not running has no channel, because a stopped worker cannot share an SSH identity with anything -
/// which is the whole question the guest module asks this for.
#[tokio::test]
async fn a_peer_that_is_not_running_has_no_channel() {
    let fixture = Fixture::macos();
    let peer = fixture.settings.workers.last().unwrap().clone();
    assert!(fixture.manager.peer(&ctx(), &peer).await.unwrap().is_none());
    fixture.run_as_fake_process(&peer).await;
    let channel = fixture.manager.peer(&ctx(), &peer).await.unwrap();
    assert_eq!(channel.map(|channel| channel.worker().to_owned()), Some(peer));
}
