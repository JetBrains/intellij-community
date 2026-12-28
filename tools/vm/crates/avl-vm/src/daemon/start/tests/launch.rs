//! The tree of the guest, the parity probe and the launch of the lane daemon.

use pretty_assertions::assert_eq;

use super::*;

/// The guest builds its own tree inside the parity probe phase, before the probe and before the supervisor start, at
/// the root the launch already names. The first request carries no bytes; a guest without the tree refuses it, and the
/// second request carries the bytes of every staged runfile after the request line.
#[tokio::test]
async fn the_guest_builds_its_tree_before_the_probe_and_gets_the_bytes_when_it_has_none() {
    let (fixture, prep) = start_ready().await;
    let root = prep.guest_runfiles_root.clone();
    fixture.on(
        "runfiles-tree",
        handler(move |_, options| {
            let stdin = options.stdin.as_deref().unwrap_or_default();
            let (line, _) = avl_wire::runfiles::split_request_stdin(stdin);
            let request: avl_wire::runfiles::RunfilesTreeRequest = serde_json::from_slice(line).unwrap();
            if !request.with_bytes {
                return Ok(Captured {
                    exit_code: 70,
                    stderr: json!({"schemaVersion": 1, "ok": false, "command": "runfiles-tree",
                        "error": {"code": avl_wire::runfiles::STAGED_BYTES_MISSING_CODE, "message": "no tree"}})
                    .to_string(),
                    ..Captured::default()
                });
            }
            Ok(agent_reply(
                "runfiles-tree",
                &json!({"root": root, "digest": "d", "entries": 11, "reused": false}),
            ))
        }),
    );
    start(&fixture, &prep).await.unwrap();

    let calls = fixture.channel().calls();
    let trees: Vec<usize> = (0..calls.len())
        .filter(|index| calls[*index].line().contains(" runfiles-tree"))
        .collect();
    assert_eq!(trees.len(), 2, "{:?}", fixture.channel().lines());
    let at = |fragment: &str| position_of(&calls, fragment);
    assert!(trees[1] < at(&format!("/bin/test -f {}", self_location(&prep))));
    assert!(trees[1] < at("vm-guest-agent start"));
    let stdin = |index: usize| calls[index].options.stdin.clone().unwrap();
    let first = stdin(trees[0]);
    let (line, bytes) = avl_wire::runfiles::split_request_stdin(&first);
    let request: avl_wire::runfiles::RunfilesTreeRequest = serde_json::from_slice(line).unwrap();
    assert_eq!((request.with_bytes, bytes.len()), (false, 0));
    assert_eq!(
        request.path_map,
        *avl_host_sys::paths::GuestPaths::of(&fixture.settings).unwrap().map()
    );
    let second = stdin(trees[1]);
    let (_, bytes) = avl_wire::runfiles::split_request_stdin(&second);
    let expected: Vec<u8> = prep
        .guest_tree
        .staged_files
        .iter()
        .flat_map(|file| std::fs::read(file).unwrap())
        .collect();
    assert_eq!(bytes, expected.as_slice());
    // What the guest runs from is the built tree.
    assert!(
        self_location(&prep).starts_with(&format!("{}/", prep.guest_runfiles_root)),
        "{}",
        self_location(&prep)
    );
}

// The label-derived guest probe path replaces `//` and the first `:` once, and the pinned path is what the parity
// probe actually asks for.
#[tokio::test]
async fn the_parity_probe_asks_for_the_label_derived_descriptor() {
    let (fixture, prep) = start_ready().await;
    start(&fixture, &prep).await.unwrap();
    // The fixture is a Linux guest, so the descriptor is the one of the Linux-guest daemon target.
    assert_eq!(prep.label, avl_wire::daemon::LINUX_GUEST_LABEL);
    let expected = format!(
        "{}/_main/plugins/air/tests/integration/ui/ui_daemon_linux_guest.runtime.json",
        prep.guest_runfiles_root
    );
    assert_eq!(self_location(&prep), expected);
    let probes = fixture.channel().calls_containing(&format!("/bin/test -f {expected}"));
    assert_eq!(probes.len(), 1, "{:?}", fixture.channel().calls_containing("/bin/test -f"));
}

/// On container-linux the daemon binds every interface of the container, because the published port forwards to
/// the container's address and not to its loopback. The argument of the lane-daemon verb says so, and the other
/// backends keep the loopback default.
#[cfg(unix)]
#[tokio::test]
async fn a_container_linux_launch_binds_every_interface_of_the_container() {
    let started = |fixture: &Fixture| fixture.channel().calls_containing("vm-guest-agent start").concat();
    let (fixture, prep) = ready(Fixture::over_container_linux().await).await;
    start(&fixture, &prep).await.unwrap();
    let call = started(&fixture);
    assert!(call.contains(" lane-daemon ") && call.ends_with(" --bind 0.0.0.0"), "{call}");

    let (tart, prep) = start_ready().await;
    start(&tart, &prep).await.unwrap();
    let call = started(&tart);
    assert!(call.contains(" lane-daemon ") && !call.contains("--bind"), "{call}");
}

/// On the Apple `container` engine the daemon also listens on the guest end of the published socket. The launch of the
/// other engines names no socket.
#[cfg(unix)]
#[tokio::test]
async fn an_apple_container_launch_names_the_published_socket() {
    let (_fixture, prep) = start_ready().await;
    let command = |pool: avl_host_testkit::HostPoolBuilder| {
        let pool = pool.build();
        daemon_command(&pool.settings, &prep, "/vm/data/daemon", "/runfiles/ui_daemon.runtime.json")
    };
    let docker = || avl_host_testkit::HostPool::builder(Backend::Docker, avl_base::GuestOs::Linux, "2.0.0");
    let published = command(docker().with_container_engine());
    let socket = published
        .iter()
        .position(|word| word == "--socket")
        .expect("the launch names a socket");
    assert_eq!(published[socket + 1], GUEST_DAEMON_SOCKET);
    assert!(!command(docker()).contains(&"--socket".to_owned()));
}

// The run slot holds the `lane-daemon` verb of the installed guest agent. It gets the state directory, the port, the
// launch digest, the runtime descriptor, the runfiles root, the IDE root and the home in the state directory.
#[tokio::test]
async fn the_daemon_runner_starts_the_lane_daemon_verb_of_the_installed_agent() {
    let (fixture, prep) = start_ready().await;
    let settings = &fixture.settings;
    assert_eq!(
        daemon_command(settings, &prep, "/vm/data/daemon", "/runfiles/_main/ui_daemon.runtime.json"),
        [
            settings.vm_agent.as_str(),
            "lane-daemon",
            "--state-dir",
            "/vm/data/daemon",
            "--port",
            "27100",
            "--launch-digest",
            &prep.launch_digest,
            "--descriptor",
            "/runfiles/_main/ui_daemon.runtime.json",
            "--runfiles-root",
            &prep.guest_runfiles_root,
            "--ide-root",
            "/vm/data/ide",
            "--home",
            "/vm/data/daemon/home",
        ]
    );
}
