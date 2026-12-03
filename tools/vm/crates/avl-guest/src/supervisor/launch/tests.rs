//! The launch of the supervisor: its argv, its host and a launch that cannot run.

use std::ffi::OsString;
use std::path::Path;

use avl_wire::supervisor::AgentExit;
use pretty_assertions::assert_eq;

use super::*;
use crate::supervisor::open_append;

fn strings(argv: &[OsString]) -> Vec<String> {
    argv.iter().map(|word| word.to_string_lossy().into_owned()).collect()
}

/// Every guest launches the bare `supervise` verb of this binary. The verb is one that the dispatch accepts, so the
/// supervisor supervises the run that `start` waits for.
#[test]
fn the_launch_is_the_supervise_verb_itself() {
    let launch = supervise_launch_for(
        Path::new("/home/admin/WorkerData/state/vm-guest-agent"),
        Path::new("/home/admin/WorkerData/state/ui-runs"),
        "run-ui-daemon-1",
    );
    let argv = strings(&launch.argv);
    assert_eq!(
        argv,
        [
            "/home/admin/WorkerData/state/vm-guest-agent",
            "supervise",
            "--root",
            "/home/admin/WorkerData/state/ui-runs",
            "--run",
            "run-ui-daemon-1",
        ]
    );
    let parsed = crate::cli::parse(&argv.iter().map(OsString::from).collect::<Vec<_>>());
    assert!(matches!(parsed.unwrap().verb, crate::cli::Verb::Supervise(_)));
}

/// The launch host is the guest OS of this build. No guest runs systemd, so the OS is the whole answer.
#[test]
fn the_launch_host_is_the_guest_os() {
    let wanted = if cfg!(target_os = "linux") {
        LaunchHost::Linux
    } else {
        LaunchHost::Macos
    };
    assert_eq!(LaunchHost::current(), wanted);
    assert_eq!((LaunchHost::Linux.as_str(), LaunchHost::Macos.as_str()), ("linux", "macos"));
}

/// A launch that cannot run is a refusal at once, and not a `start_timeout` 15 s later.
#[test]
fn a_launch_that_cannot_run_is_refused() {
    let directory = tempfile::tempdir().unwrap();
    let log = open_append(&directory.path().join("supervisor.log")).unwrap();
    let launch = SuperviseLaunch {
        argv: vec![directory.path().join("no-such-agent").into()],
    };
    let refusal = launch.start(&log).unwrap_err();
    assert_eq!(
        (refusal.code.as_ref(), refusal.exit),
        ("internal_error", AgentExit::Failure),
        "{refusal:?}"
    );
    assert!(SuperviseLaunch { argv: Vec::new() }.start(&log).is_err());
}
