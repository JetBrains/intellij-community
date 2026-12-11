//! The idle stop of the server, also while its watcher is stalled.

use super::*;

// --- the idle stop -------------------------------------------------------------------------------------------

#[tokio::test(flavor = "multi_thread")]
async fn the_server_stops_when_idle_but_not_while_a_stream_is_open() {
    let scratch = Scratch::default();
    let mut settings = test_settings(&scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    let idle = Duration::from_millis(300);
    settings.idle_exit = Some(idle);
    let server = Server::new(settings);
    let listener = TcpListener::bind(("127.0.0.1", 0)).await.expect("listen");
    let port = listener.local_addr().expect("an address").port();
    let mut stopped = tokio::spawn(Arc::clone(&server).run(listener, CancellationToken::new()));

    // An open stream keeps the server up for three idle periods.
    let mut stream = tokio::task::spawn_blocking(move || {
        let mut stream = TcpStream::connect(("127.0.0.1", port)).expect("connect to the server");
        write!(stream, "GET {EVENTS_ROUTE} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\n\r\n").expect("send");
        let mut head = [0; 64];
        let read = stream.read(&mut head).expect("read the answer's head");
        assert!(
            head[..read].starts_with(b"HTTP/1.1 200"),
            "{:?}",
            String::from_utf8_lossy(&head[..read])
        );
        stream
    })
    .await
    .expect("open the stream");
    if let Ok(result) = tokio::time::timeout(3 * idle, &mut stopped).await {
        panic!("the server stopped with a stream open: {result:?}");
    }
    stream.flush().expect("the stream is open");
    drop(stream);
    let result = tokio::time::timeout(Duration::from_secs(30), stopped)
        .await
        .expect("the idle server did not stop")
        .expect("the server did not panic");
    assert!(result.is_ok(), "the idle server stopped with {result:?}");
}

/// A watcher whose every call blocks until the test lets it go, the way FSEvents blocks on a loaded fseventsd.
struct StalledWatcher {
    entered: std::sync::mpsc::Sender<()>,
    release: std::sync::mpsc::Receiver<()>,
}

impl StalledWatcher {
    fn stall(&self) {
        // A failed send means the test no longer waits; a failed receive means it let go.
        let _ = self.entered.send(());
        let _ = self.release.recv();
    }
}

impl notify::Watcher for StalledWatcher {
    fn new<F: notify::EventHandler>(_: F, _: notify::Config) -> notify::Result<Self> {
        Err(notify::Error::generic("a stalled watcher is made by its test"))
    }

    fn watch(&mut self, _: &Path, _: notify::RecursiveMode) -> notify::Result<()> {
        self.stall();
        Ok(())
    }

    fn unwatch(&mut self, _: &Path) -> notify::Result<()> {
        self.stall();
        Ok(())
    }

    fn kind() -> notify::WatcherKind {
        notify::WatcherKind::NullWatcher
    }
}

/// Dropping FSEvents' watcher joins its run loop, which waits for fseventsd too.
impl Drop for StalledWatcher {
    fn drop(&mut self) {
        self.stall();
    }
}

/// A listening server whose watcher is stuck in its first watch.
struct Stalled {
    port: u16,
    cancel: CancellationToken,
    stopped: tokio::task::JoinHandle<io::Result<()>>,
    /// Lets the watcher go when dropped.
    _release: std::sync::mpsc::Sender<()>,
    _scratch: Scratch,
}

async fn start_stalled(idle_exit: Option<Duration>) -> Stalled {
    let scratch = Scratch::default();
    let mut settings = test_settings(&scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    settings.idle_exit = idle_exit;
    let (entered_sender, entered) = std::sync::mpsc::channel();
    let (release, release_receiver) = std::sync::mpsc::channel();
    let watcher = Mutex::new(Some(StalledWatcher {
        entered: entered_sender,
        release: release_receiver,
    }));
    settings.watch = Arc::new(move |_| {
        let watcher = watcher.lock().expect("the watcher lock").take();
        match watcher {
            Some(watcher) => Ok(Box::new(watcher)),
            None => Err(notify::Error::generic("one watcher for each test")),
        }
    });
    let server = Server::new(settings);
    let listener = TcpListener::bind(("127.0.0.1", 0)).await.expect("listen");
    let port = listener.local_addr().expect("an address").port();
    let cancel = CancellationToken::new();
    let stopped = tokio::spawn(server.run(listener, cancel.clone()));
    let entered = tokio::task::spawn_blocking(move || entered.recv_timeout(Duration::from_secs(10)))
        .await
        .expect("the wait ran");
    assert!(entered.is_ok(), "the watcher was never asked to watch");
    Stalled {
        port,
        cancel,
        stopped,
        _release: release,
        _scratch: scratch,
    }
}

impl Stalled {
    async fn wait_stopped(self, budget: Duration) {
        let result = tokio::time::timeout(budget, self.stopped)
            .await
            .expect("the server waited for its watcher to stop")
            .expect("the server did not panic");
        assert!(result.is_ok(), "the server stopped with {result:?}");
    }
}

/// The listing and the cancel do not wait for a watcher stuck in fseventsd.
#[tokio::test(flavor = "multi_thread")]
async fn the_server_stops_while_its_watcher_is_stalled() {
    let stalled = start_stalled(None).await;
    let port = stalled.port;
    let body = tokio::time::timeout(
        Duration::from_secs(5),
        tokio::task::spawn_blocking(move || http_get(port, RUNS_ROUTE)),
    )
    .await
    .expect("the listing waited for the watcher")
    .expect("the listing was read");
    assert!(body.contains("generation"), "{body}");
    stalled.cancel.cancel();
    stalled.wait_stopped(SHUTDOWN_GRACE + Duration::from_secs(2)).await;
}

/// The idle stop does not wait for a watcher stuck in fseventsd.
#[tokio::test(flavor = "multi_thread")]
async fn the_idle_server_stops_while_its_watcher_is_stalled() {
    let idle = Duration::from_millis(300);
    let stalled = start_stalled(Some(idle)).await;
    stalled.wait_stopped(idle + SHUTDOWN_GRACE + Duration::from_secs(2)).await;
}
