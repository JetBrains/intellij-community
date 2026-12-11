//! The exit code and the exit class of a process, and the identity of a live process.

use std::path::Path;
use std::process::Command;

use pretty_assertions::assert_eq;

use super::{classify_exit, identity_matches, normalized_exit_code};
use crate::supervisor::{LiveSystem, identity};

#[test]
fn a_normalized_exit_code_is_the_code_else_128_plus_the_signal_else_255() {
    assert_eq!(normalized_exit_code(Some(3), Some("SIGKILL")), 3);
    assert_eq!(normalized_exit_code(None, Some("SIGKILL")), 137);
    assert_eq!(normalized_exit_code(None, Some("SIGTERM")), 143);
    assert_eq!(normalized_exit_code(None, Some("SIGINT")), 130);
    assert_eq!(normalized_exit_code(None, Some("SIGHUP")), 129);
    assert_eq!(normalized_exit_code(None, Some("not a signal")), 255);
    assert_eq!(normalized_exit_code(None, None), 255);
}

#[test]
fn an_exit_is_classified_by_its_code_or_by_its_signal_name() {
    let status = |script: &str| Command::new("/bin/sh").args(["-c", script]).status().unwrap();
    assert_eq!(
        classify_exit(status("exit 4")),
        identity::ExitOutcome {
            code: Some(4),
            signal: None
        }
    );
    assert_eq!(classify_exit(status("kill -KILL $$")).signal.as_deref(), Some("SIGKILL"));
    assert_eq!(classify_exit(status("kill -TERM $$")).signal.as_deref(), Some("SIGTERM"));
    assert_eq!(classify_exit(status("kill -TERM $$")).code, None);
}

/// This process's own identity reads back through `ps` and matches itself; its group is alive, and a group that
/// cannot exist is not.
#[test]
fn a_live_process_has_an_identity_that_matches_itself() {
    if !Path::new("/bin/ps").is_file() {
        eprintln!("skipped: /bin/ps is not on this host");
        return;
    }
    let own = identity::read_identity(i32::try_from(std::process::id()).unwrap()).unwrap();
    assert!(!own.process_start.is_empty() && !own.process_start.contains("  "), "{own:?}");
    assert!(identity_matches(&LiveSystem, &own));
    let mut recycled = own.clone();
    recycled.process_start.push('!');
    assert!(!identity_matches(&LiveSystem, &recycled));
    assert!(identity::group_alive(own.pgid));
    assert!(!identity::group_alive(0));
    assert_eq!(identity::read_identity(0), None);
}
