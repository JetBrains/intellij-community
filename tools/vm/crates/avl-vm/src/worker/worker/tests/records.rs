//! The lease, the process receipt, the run argv and the suspended state record of a worker.

use pretty_assertions::assert_eq;

use super::*;

fn lease_of(worker: &str, token: &str) -> Lease {
    Lease {
        schema_version: SCHEMA_VERSION,
        backend: Backend::Tart,
        guest_os: GuestOs::Macos,
        worker: worker.to_owned(),
        token: token.to_owned(),
        holder: "a holder".to_owned(),
        acquired_at: "2026-10-01T12:00:00Z".to_owned(),
    }
}

// Two leases are one when the worker and the token agree, whoever holds them.
#[test]
fn a_lease_is_its_worker_and_its_token() {
    let lease = lease_of("air-macos-1", "token-1");
    assert!(lease.same_lease(&Lease {
        holder: "another holder".to_owned(),
        ..lease.clone()
    }));
    assert!(!lease.same_lease(&lease_of("air-macos-1", "token-2")));
    assert!(!lease.same_lease(&lease_of("air-macos-2", "token-1")));
}

// A probe inside a wait gets what is left of the wait, so a guest that stops answering cannot carry the wait past
// its budget; outside the last half minute it gets its own bound.
#[test]
fn a_probe_inside_a_wait_gets_what_is_left_of_it() {
    assert_eq!(probe_timeout(Duration::from_mins(10)), GUEST_PROBE_TIMEOUT);
    assert_eq!(probe_timeout(Duration::from_secs(5)), Duration::from_secs(5));
    assert_eq!(probe_timeout(Duration::ZERO), Duration::ZERO);
}

// --- the lease document ----------------------------------------------------------------------------------------

/// An absent lease is a free worker; anything present that cannot be read is a refusal. Conflating the two is how a
/// leased worker would be handed to a second holder.
#[test]
fn an_absent_lease_is_free_and_an_unreadable_one_refuses() {
    let fixture = Fixture::macos();
    let path = fixture.settings.lease_path(fixture.worker(0));
    assert_eq!(read_lease(&path).unwrap(), None);

    for (name, content) in [
        ("not JSON at all", "{"),
        ("an empty file", ""),
        (
            "a wrong schema",
            r#"{"schemaVersion":99,"backend":"tart","guestOs":"macos","worker":"w","token":"t","holder":"h","acquiredAt":"a"}"#,
        ),
        (
            "a missing token",
            r#"{"schemaVersion":1,"backend":"tart","guestOs":"macos","worker":"w","holder":"h","acquiredAt":"a"}"#,
        ),
        (
            "an unknown backend",
            r#"{"schemaVersion":1,"backend":"vmware","guestOs":"linux","worker":"w","token":"t","holder":"h","acquiredAt":"a"}"#,
        ),
        (
            "no backend",
            r#"{"schemaVersion":1,"guestOs":"linux","worker":"w","token":"t","holder":"h","acquiredAt":"a"}"#,
        ),
        (
            "no guest OS",
            r#"{"schemaVersion":1,"backend":"tart","worker":"w","token":"t","holder":"h","acquiredAt":"a"}"#,
        ),
    ] {
        std::fs::write(&path, content).unwrap();
        let refusal = read_lease(&path).unwrap_err();
        assert_eq!(refusal.code, "corrupt_lease", "{name}");
    }
}

/// A lease reads as it was written, both axes included.
#[test]
fn a_lease_reads_back_as_it_was_written() {
    let fixture = Fixture::macos();
    let path = fixture.settings.lease_path(fixture.worker(0));
    let written = r#"{"schemaVersion":1,"backend":"tart","guestOs":"macos","worker":"air-macos-1","token":"t","holder":"h","acquiredAt":"2026-08-23T00:00:00.000Z"}"#;
    std::fs::write(&path, format!("{written}\n")).unwrap();
    let lease = read_lease(&path).unwrap().unwrap();
    assert_eq!((lease.backend, lease.guest_os), (Backend::Tart, GuestOs::Macos));
    assert_eq!(serde_json::to_string(&lease).unwrap(), written);
}

// --- the run process's pid receipt -----------------------------------------------------------------------------

/// The receipt round-trips at mode 0600, and every field of the identity triple is required: a receipt that disagrees
/// with the process it names answers "absent" rather than a partial value.
#[tokio::test]
async fn the_process_receipt_round_trips_and_is_refused_field_by_field() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let identity = fixture.run_as_fake_process(worker).await;
    assert!(!identity.process.process_start.is_empty() && !identity.process.process_command.is_empty());
    let path = fixture.settings.pid_path(worker);
    assert_eq!(std::fs::metadata(&path).unwrap().permissions().mode() & 0o7777, 0o600);
    assert_eq!(tart(&fixture).read_process_identity(worker), Some(identity.clone()));
    // The document's keys, in their order.
    let written = std::fs::read_to_string(&path).unwrap();
    assert!(
        written.starts_with(&format!(
            "{{\"schemaVersion\":1,\"worker\":\"{worker}\",\"pid\":{},\"processStart\":",
            identity.process.pid
        )),
        "{written}"
    );

    let damaged = |edit: fn(&mut PidReceipt)| {
        let mut broken = PidReceipt {
            schema_version: SCHEMA_VERSION,
            worker: worker.to_owned(),
            process: avl_host_sys::ProcessIdentity {
                pid: 1,
                process_start: "s".to_owned(),
                process_command: "c".to_owned(),
            },
        };
        edit(&mut broken);
        broken
    };
    for (name, broken) in [
        (
            "a schema this build does not speak",
            damaged(|identity| identity.schema_version = 99),
        ),
        (
            "another worker's receipt",
            damaged(|identity| identity.worker = "somebody-else".to_owned()),
        ),
        ("no pid", damaged(|identity| identity.process.pid = 0)),
        ("no start time", damaged(|identity| identity.process.process_start.clear())),
        ("no command line", damaged(|identity| identity.process.process_command.clear())),
    ] {
        std::fs::write(&path, serde_json::to_vec(&broken).unwrap()).unwrap();
        assert_eq!(tart(&fixture).read_process_identity(worker), None, "{name}");
    }
}

/// A process nothing can identify is refused rather than recorded: a receipt naming a pid whose start time and command
/// line could not be read would be a worker nothing could ever recognise again.
#[tokio::test]
async fn an_unidentifiable_process_is_refused_rather_than_recorded() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let refusal = fixture.manager.write_process_identity(&ctx(), worker, -1).await.unwrap_err();
    assert_eq!(refusal.code, "process_identity_unavailable");
    assert!(!fixture.settings.pid_path(worker).exists());
}

// --- the run argv --------------------------------------------------------------------------------------------

/// `--suspendable` is the device set that `tart suspend` needs. `AIR_VM_SUSPENDABLE` turns it off.
#[test]
fn the_run_argv_declares_suspendable_only_when_it_is_on() {
    for (setting, want) in [("0", false), ("1", true)] {
        let fixture = Fixture::builder(GuestOs::Macos).env("AIR_VM_SUSPENDABLE", setting).build();
        let worker = fixture.worker(0);
        let argv = fixture.manager.tart_run_argv(worker).unwrap();
        let joined = argv.join(" ");
        assert_eq!(joined.contains("--suspendable"), want, "AIR_VM_SUSPENDABLE={setting}: {joined}");
        assert_eq!(argv.last().map(String::as_str), Some(worker), "{joined}");
        // The share grammar is the backend's, and it must reach the argv by name rather than by tag. The one share
        // is the Bazel output root: no share holds the checkout.
        assert!(
            joined.contains(&format!("--dir={}:", fixture.settings.bazel_share_name)),
            "{joined}"
        );
        assert_eq!(joined.matches("--dir=").count(), 1, "{joined}");
    }
}

/// The network mode reaches `tart run` as at most one flag, and the three modes are alternatives. `nat` declares
/// nothing at all, which is what makes it the mode that needs nothing of the host.
#[test]
fn the_run_argv_declares_the_chosen_network_mode() {
    for (mode, overrides, want) in [
        ("nat", vec![], None),
        ("softnet", vec![("AIR_VM_NETWORK", "softnet")], Some("--net-softnet")),
        (
            "bridged",
            vec![("AIR_VM_NETWORK", "bridged"), ("AIR_VM_BRIDGED_INTERFACE", "en0")],
            Some("--net-bridged=en0"),
        ),
    ] {
        let mut builder = Fixture::builder(GuestOs::Macos);
        for (name, value) in overrides {
            builder = builder.env(name, value);
        }
        let fixture = builder.build();
        let argv = fixture.manager.tart_run_argv(fixture.worker(0)).unwrap();
        let declared: Vec<&str> = argv
            .iter()
            .map(String::as_str)
            .filter(|argument| argument.starts_with("--net-"))
            .collect();
        assert_eq!(declared, want.into_iter().collect::<Vec<_>>(), "{mode}");
    }
}

/// A share declared at the empty path is the failure that is invisible on the host: the VM boots and every guest probe
/// afterwards blames the guest. The refusal is the hypervisor's, and this makes sure the run argv cannot route around
/// it.
#[test]
fn the_run_argv_refuses_unresolved_host_paths() {
    let fixture = Fixture::builder(GuestOs::Macos).unresolved_host_paths().build();
    let refusal = fixture.manager.tart_run_argv(fixture.worker(0)).unwrap_err();
    assert_eq!(refusal.code, "host_paths_unresolved");
}

// --- the suspended-state record ----------------------------------------------------------------------------------

/// The record is refused field by field for the same reason the pid receipt is: the question it answers is "may I
/// resume against my current declaration", and a damaged record must answer no rather than nearly.
#[test]
fn a_suspended_state_record_is_refused_field_by_field() {
    let fixture = Fixture::macos();
    let worker = fixture.worker(0);
    let path = fixture.settings.suspended_state_path(worker);

    // A complete record.
    std::fs::write(
        &path,
        format!(r#"{{"schemaVersion":1,"worker":"{worker}","runArgv":["tart","run"]}}"#),
    )
    .unwrap();
    assert_eq!(
        fixture.manager.read_suspended_state(worker),
        Some(SuspendedState {
            schema_version: 1,
            worker: worker.to_owned(),
            run_argv: words(["tart", "run"]),
        })
    );

    for (name, content) in [
        (
            "a wrong schema",
            format!(r#"{{"schemaVersion":99,"worker":"{worker}","runArgv":[]}}"#),
        ),
        (
            "another worker",
            r#"{"schemaVersion":1,"worker":"somebody-else","runArgv":[]}"#.to_owned(),
        ),
        ("no argv at all", format!(r#"{{"schemaVersion":1,"worker":"{worker}"}}"#)),
        (
            "a null argv",
            format!(r#"{{"schemaVersion":1,"worker":"{worker}","runArgv":null}}"#),
        ),
        ("not an object", "{".to_owned()),
    ] {
        std::fs::write(&path, content).unwrap();
        assert_eq!(fixture.manager.read_suspended_state(worker), None, "{name}");
    }
}
