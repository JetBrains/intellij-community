//! The acquisition of a lease: its receipt, its concurrency, its count, its pool and its refusals.

use pretty_assertions::assert_eq;

use super::*;

// --- the receipt gate ------------------------------------------------------------------------------------------

/// A receipt is a capability, so every way of presenting one that proves nothing is refused. The mode and the owner
/// are checked on the open descriptor rather than on the path, so nothing can be swapped in between.
#[cfg(unix)]
#[test]
fn a_receipt_is_refused_unless_it_is_private_well_formed_and_ours() {
    let fixture = pool("");
    let settings = &fixture.settings;
    let worker = fixture.worker(0);
    let lease = fixture.new_lease(worker, "the-token", "holder");
    assert!(try_atomic_lease(settings, worker, &lease).unwrap());

    let good = write_lease_receipt(settings, &lease).unwrap();
    let (path, active) = receipt_for_path(settings, &good).unwrap();
    assert_eq!((path, active), (good.clone(), lease.clone()));
    // The receipt is the lease's own document with the marker last.
    let written = std::fs::read_to_string(&good).unwrap();
    assert!(
        written.ends_with(&format!("\"acquiredAt\":\"{}\",\"kind\":\"{RECEIPT_KIND}\"}}\n", lease.acquired_at)),
        "{written}"
    );

    let refusal = required_receipt(None).unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("lease_file_required", Exit::USAGE));
    let refusal = receipt_for_path(settings, &fixture.root().join("nothing-here.json")).unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("invalid_lease_file", Exit::NO_PERM));

    // A world-readable receipt is refused rather than accepted with a warning: a receipt anybody may read is a
    // worker anybody may take over.
    std::fs::set_permissions(&good, std::fs::Permissions::from_mode(0o644)).unwrap();
    assert_eq!(code(receipt_for_path(settings, &good)), "invalid_lease_file_mode");
    std::fs::set_permissions(&good, std::fs::Permissions::from_mode(0o600)).unwrap();

    // A symlink where the receipt should be is refused rather than followed.
    let link = fixture.root().join("pointer.json");
    std::os::unix::fs::symlink(&good, &link).unwrap();
    assert_eq!(code(receipt_for_path(settings, &link)), "invalid_lease_file");

    let candidate = fixture.root().join("candidate.json");
    for (name, content) in [
        (
            "not a receipt at all",
            format!(
                r#"{{"schemaVersion":1,"backend":"tart","guestOs":"linux","kind":"something-else","worker":"{worker}","token":"the-token","holder":"h","acquiredAt":"a"}}"#
            ),
        ),
        (
            "a schema this build does not speak",
            format!(
                r#"{{"schemaVersion":99,"backend":"tart","guestOs":"linux","kind":"{RECEIPT_KIND}","worker":"{worker}","token":"the-token","holder":"h","acquiredAt":"a"}}"#
            ),
        ),
        (
            "no token",
            format!(
                r#"{{"schemaVersion":1,"backend":"tart","guestOs":"linux","kind":"{RECEIPT_KIND}","worker":"{worker}","holder":"h","acquiredAt":"a"}}"#
            ),
        ),
        ("not JSON", "{".to_owned()),
    ] {
        std::fs::write(&candidate, content).unwrap();
        std::fs::set_permissions(&candidate, std::fs::Permissions::from_mode(0o600)).unwrap();
        assert_eq!(code(receipt_for_path(settings, &candidate)), "invalid_lease_file", "{name}");
    }

    // A receipt selecting another backend is its own refusal, because the caller's repair is to invoke the controller
    // for that pool rather than to find a different receipt.
    let other = LeaseReceipt {
        lease: Lease {
            backend: Backend::Parallels,
            ..lease
        },
        kind: RECEIPT_KIND.to_owned(),
    };
    let parallels = fixture.root().join("parallels.json");
    std::fs::write(&parallels, serde_json::to_vec(&other).unwrap()).unwrap();
    std::fs::set_permissions(&parallels, std::fs::Permissions::from_mode(0o600)).unwrap();
    assert_eq!(code(receipt_for_path(settings, &parallels)), "lease_backend_mismatch");

    // And a receipt whose lease has since been released owns nothing, which is what makes a stale handle refuse
    // instead of authorizing.
    std::fs::remove_file(settings.lease_path(worker)).unwrap();
    assert_eq!(code(receipt_for_path(settings, &good)), "invalid_lease_file");
}

// --- atomicity -------------------------------------------------------------------------------------------------

/// The failure this whole module exists to prevent: two holders of one worker. Many callers race for one free slot and
/// exactly one may win, because the placement is a no-clobber move onto a name that must not exist and not a check
/// followed by a write.
#[test]
fn only_one_of_many_concurrent_placements_wins_one_worker() {
    let fixture = pool("");
    let worker = fixture.worker(0);
    let outcomes: Vec<Result<bool, Refusal>> = std::thread::scope(|scope| {
        #[expect(
            clippy::needless_collect,
            reason = "every contender is spawned before the first join, or the race runs one lease at a time"
        )]
        let contenders: Vec<_> = (0..16)
            .map(|index| {
                let lease = fixture.new_lease(worker, &format!("token-{index}"), "holder");
                let settings = &fixture.settings;
                scope.spawn(move || try_atomic_lease(settings, worker, &lease))
            })
            .collect();
        contenders.into_iter().map(|contender| contender.join().unwrap()).collect()
    });
    let winners = outcomes
        .into_iter()
        .map(|outcome| outcome.expect("a contender loses rather than failing"))
        .filter(|won| *won)
        .count();
    assert_eq!(winners, 1);
    // The losers' staging files must not survive: the worker directory is also where the lease itself lives.
    for entry in std::fs::read_dir(fixture.settings.worker_dir(worker)).unwrap() {
        let name = entry.unwrap().file_name();
        assert!(!name.to_string_lossy().ends_with(".tmp"), "{name:?}");
    }
    assert!(read_lease(&fixture.settings.lease_path(worker)).unwrap().is_some());
}

/// Two acquisitions running at once take two *different* workers. The pool-wide lock is what makes that true: without
/// it both would survey the same free pool and place a lease on its first slot.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn two_concurrent_acquisitions_take_different_workers() {
    let fixture = pool("air-macos-1,air-macos-2");
    let (first, second) = tokio::join!(acquire(&fixture, "agent-a"), acquire(&fixture, "agent-b"));
    let (first, second) = (first.unwrap(), second.unwrap());
    assert_ne!(text(&first.data, "worker"), text(&second.data, "worker"));
    for outcome in [first, second] {
        assert_eq!(outcome.data["recovered"], false);
    }
}

// --- counts and rollback ---------------------------------------------------------------------------------------

/// The count is a ceiling: a shardable lane spreads its trials over whatever the pool can give it, and a run that
/// silently waited for a busy worker would be worse than a narrower one. Both counts are always reported, and the
/// sharded reply is its own shape.
#[tokio::test]
async fn count_is_a_ceiling_and_exact_refuses_short_without_leaving_leases() {
    let fixture = pool("air-macos-1,air-macos-2");
    let outcome = command_lease_acquire(&ctx(), &fixture.manager, &request("shardable", 4, false))
        .await
        .unwrap();
    assert_eq!(
        (&outcome.data["requested"], &outcome.data["acquired"]),
        (&Value::from(4), &Value::from(2))
    );
    assert!(outcome.data.get("worker").is_none(), "{}", outcome.data);
    for item in outcome.data["leases"].as_array().unwrap() {
        assert!(text(item, "holder").starts_with("shardable#"), "{item}");
    }
    assert!(outcome.text.starts_with("requested=4\nacquired=2\n"), "{}", outcome.text);

    // `--exact` refuses a short set - and unwinds every lease it placed on the way, because a worker owned by nobody is
    // worse than an acquisition that failed.
    let fixture = pool("air-macos-1,air-macos-2");
    let refusal = command_lease_acquire(&ctx(), &fixture.manager, &request("measurement", 3, true))
        .await
        .unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("pool_exhausted", Exit::TEMP_FAIL));
    for worker in &fixture.settings.workers {
        assert_eq!(read_lease(&fixture.settings.lease_path(worker)).unwrap(), None);
    }
    assert_eq!(receipt_files(&fixture.settings), Vec::<PathBuf>::new());
}

/// A full pool is `pool_exhausted` rather than a wait, because the caller is better placed to decide whether to retry
/// than this command is to hold a lock while it does.
#[tokio::test]
async fn a_full_pool_is_exhausted_rather_than_waited_on() {
    let fixture = pool("air-macos-1");
    acquire(&fixture, "first").await.unwrap();
    assert_eq!(code(acquire(&fixture, "second").await), "pool_exhausted");
}

// --- recovery --------------------------------------------------------------------------------------------------

/// An acquisition is idempotent through its own receipt: a retried command finds the lease it already holds and is
/// handed the *same* handle rather than a second one.
#[tokio::test]
async fn an_acquisition_is_idempotent_through_its_original_receipt() {
    let fixture = pool("air-macos-1,air-macos-2");
    let first = acquire(&fixture, "agent").await.unwrap();
    let second = acquire(&fixture, "agent").await.unwrap();
    assert_eq!(text(&first.data, "worker"), text(&second.data, "worker"));
    assert_eq!(lease_file(&first), lease_file(&second));
    assert_eq!(first.data["recovered"], false);
    assert_eq!(second.data["recovered"], true);
    assert!(second.text.contains("\nrecovered=true\n"), "{}", second.text);
    // The reply names why the slot was chosen: the first one by its state, the second one by the recovery.
    assert_eq!(first.data["slotReason"], "absent");
    assert_eq!(second.data["slotReason"], "recovered");
    assert!(second.text.ends_with("slot_reason=recovered"), "{}", second.text);
    assert_eq!(receipt_files(&fixture.settings).len(), 1);
}

/// Without the original receipt there is nothing proving the caller is the holder, so recovery refuses rather than
/// handing a live lease to whoever asks for it under the right name.
#[tokio::test]
async fn recovery_without_the_original_receipt_refuses() {
    let fixture = pool("air-macos-1");
    let outcome = acquire(&fixture, "agent").await.unwrap();
    std::fs::remove_file(lease_file(&outcome)).unwrap();
    assert_eq!(code(acquire(&fixture, "agent").await), "lease_recovery_receipt_missing");
}

/// A recovered lease of the other guest refuses the whole acquisition. Handing both guests to one sharded run would
/// make each shard configure Bazel differently, and the two configurations evict each other's analysis cache.
#[tokio::test]
async fn an_acquisition_spanning_guest_oses_is_refused() {
    let fixture = pool("air-macos-1");
    let worker = fixture.worker(0);
    let lease = Lease {
        guest_os: GuestOs::Linux,
        ..fixture.new_lease(worker, "token", "agent")
    };
    assert!(try_atomic_lease(&fixture.settings, worker, &lease).unwrap());
    write_lease_receipt(&fixture.settings, &lease).unwrap();
    assert_eq!(code(acquire(&fixture, "agent").await), "lease_guest_os_mismatch");
}

// --- the request -----------------------------------------------------------------------------------------------

/// Every request that exists passed these rules; the argv spellings (`--holder=agent`, a missing value) are the
/// command line's to parse.
#[test]
fn acquire_refuses_an_invocation_it_cannot_honour() {
    let refused = |holder: &str, count: u8| AcquireRequest::new(holder, count, false).unwrap_err().code.into_owned();
    assert_eq!(refused("", 1), "usage");
    assert_eq!(refused("agent", 0), "invalid_count");
    assert_eq!(refused("agent", 100), "invalid_count");
    // `#` separates a holder from its shard index, so a holder carrying one could collide with another caller's shard -
    // and that collision surfaces as a missing receipt, which is a confusing way to learn about a naming clash.
    assert_eq!(refused("agent#1", 1), "invalid_holder");
    assert_eq!(refused("tab\there", 1), "invalid_holder");
    assert_eq!(refused("naïve", 1), "invalid_holder");
    let longest = "h".repeat(MAX_HOLDER_LENGTH);
    assert_eq!(refused(&format!("{longest}h"), 1), "invalid_holder");
    AcquireRequest::new(longest.clone(), 1, false).unwrap();
    // A shard suffix is part of the bound.
    assert_eq!(refused(&longest, 2), "invalid_holder");
    AcquireRequest::new(&longest[3..], 99, true).unwrap();

    for count in ["0", "100", "1.0", "+1", " 1", "", "01"] {
        let refusal = parse_count(count).unwrap_err();
        assert_eq!((refusal.code.as_ref(), refusal.exit), ("invalid_count", Exit::USAGE), "{count:?}");
    }
    assert_eq!(parse_count("1").unwrap(), 1);
    assert_eq!(parse_count("99").unwrap(), 99);
}

// --- the backend a receipt selects -----------------------------------------------------------------------------

/// This runs before a config exists - it is what lets `--lease-file` decide the pool without the caller repeating
/// `--backend` - so it reads the marker and the two axes and validates nothing else. A receipt missing an axis, or
/// naming one this build does not know, selects nothing.
#[test]
fn a_receipt_selects_the_pool_it_names() {
    let directory = tempfile::tempdir().unwrap();
    let write = |name: &str, content: &str| {
        let path = directory.path().join(name);
        std::fs::write(&path, content).unwrap();
        path
    };
    assert_eq!(receipt_backend(Path::new("")), None);
    assert_eq!(receipt_backend(&directory.path().join("absent.json")), None);
    assert_eq!(receipt_backend(&write("other.json", r#"{"kind":"something-else"}"#)), None);
    assert_eq!(receipt_backend(&write("junk.json", "{")), None);

    let no_axes = write("no-axes.json", &format!(r#"{{"kind":"{RECEIPT_KIND}","worker":"w"}}"#));
    assert_eq!(receipt_backend(&no_axes), None);
    let current = write(
        "current.json",
        &format!(r#"{{"kind":"{RECEIPT_KIND}","backend":"parallels","guestOs":"linux","worker":"w"}}"#),
    );
    assert_eq!(
        receipt_backend(&current),
        Some(avl_base::Selection {
            backend: Backend::Parallels,
            guest_os: GuestOs::Linux
        })
    );
    let unknown = write(
        "unknown.json",
        &format!(r#"{{"kind":"{RECEIPT_KIND}","backend":"vmware","guestOs":"linux"}}"#),
    );
    assert_eq!(receipt_backend(&unknown), None);
}

// --- the lease-operation window --------------------------------------------------------------------------------

/// A receipt is validated before the worker's lock is taken, so the lease can change in between - and an operation
/// that ran anyway would act on another holder's worker with a handle that looked valid when it was checked.
#[tokio::test]
async fn a_lease_that_changed_under_the_operation_refuses() {
    let fixture = pool("air-macos-1");
    let worker = fixture.worker(0);
    let lease = fixture.new_lease(worker, "the-original", "holder");
    assert!(try_atomic_lease(&fixture.settings, worker, &lease).unwrap());
    // Released and taken by somebody else between the receipt's validation and the operation.
    std::fs::remove_file(fixture.settings.lease_path(worker)).unwrap();
    let successor = fixture.new_lease(worker, "somebody-elses", "another-holder");
    assert!(try_atomic_lease(&fixture.settings, worker, &successor).unwrap());

    let refusal = with_lease(
        &ctx(),
        &fixture.manager,
        &lease,
        "suite",
        LeaseUse::LockedAction,
        async |_| -> Result<(), Refusal> { panic!("the operation must not run against a lease that changed") },
    )
    .await
    .unwrap_err();
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("lease_changed", Exit::NO_PERM));

    let ran = with_lease(
        &ctx(),
        &fixture.manager,
        &successor,
        "suite",
        LeaseUse::LockedAction,
        async |current| Ok(current),
    )
    .await
    .unwrap();
    assert_eq!(ran, successor);
}
