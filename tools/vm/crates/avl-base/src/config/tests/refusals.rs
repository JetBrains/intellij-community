//! The refusal codes, the backend flags, the host repository and the worker names of the pools.

use pretty_assertions::assert_eq;

use super::*;

#[test]
fn every_refusal_has_its_code_and_exit_status() {
    type Case<'a> = (&'a str, &'a [(&'a str, &'a str)], &'a str, &'a str);
    let cases: [Case<'_>; 20] = [
        (
            "no home to build the runtime root from",
            &[("HOME", "")],
            "invalid_environment",
            "HOME",
        ),
        (
            "a non-enumerated network",
            &[("AIR_VM_NETWORK", "host-only")],
            "invalid_environment",
            "softnet",
        ),
        (
            "bridged with no interface",
            &[("AIR_VM_NETWORK", "bridged")],
            "invalid_environment",
            "AIR_VM_BRIDGED_INTERFACE",
        ),
        (
            "malformed root-disk options",
            &[("AIR_VM_ROOT_DISK_OPTS", "caching=CACHED;sync")],
            "invalid_environment",
            "AIR_VM_ROOT_DISK_OPTS",
        ),
        (
            "a non-integer count",
            &[("AIR_VM_CPU", "many")],
            "invalid_environment",
            "AIR_VM_CPU",
        ),
        ("a zero count", &[("AIR_VM_CPU", "0")], "invalid_environment", "AIR_VM_CPU"),
        ("a negative count", &[("AIR_VM_CPU", "-1")], "invalid_environment", "AIR_VM_CPU"),
        (
            "a count past its ceiling",
            &[("AIR_VM_MAX_WORKERS", "17")],
            "invalid_environment",
            "must not exceed 16",
        ),
        (
            "a non-boolean",
            &[("AIR_VM_SUSPENDABLE", "maybe")],
            "invalid_environment",
            "boolean",
        ),
        (
            "the removed repository share",
            &[("AIR_VM_REPO_SHARE_NAME", "air-macos-repo")],
            "invalid_environment",
            "AIR_VM_REPO_SHARE_NAME is removed",
        ),
        (
            "an unsafe bazel share name",
            &[("AIR_VM_BAZEL_SHARE_NAME", "a/b")],
            "unsafe_name",
            "Bazel share name",
        ),
        (
            "an unsafe worker prefix",
            &[("AIR_VM_WORKER_PREFIX", "air docker")],
            "unsafe_name",
            "worker name prefix",
        ),
        (
            "an unsafe explicit worker",
            &[("AIR_VM_WORKERS", "air-docker-1,air docker 2")],
            "unsafe_name",
            "worker name",
        ),
        (
            "a malformed boot timeout",
            &[("AIR_VM_BOOT_TIMEOUT", "soon")],
            "invalid_environment",
            "AIR_VM_BOOT_TIMEOUT",
        ),
        (
            "a zero daemon health budget",
            &[("AIR_VM_DAEMON_HEALTH_TIMEOUT", "0")],
            "invalid_environment",
            "AIR_VM_DAEMON_HEALTH_TIMEOUT",
        ),
        (
            "a fractional daemon health budget",
            &[("AIR_VM_DAEMON_HEALTH_TIMEOUT", "1.5")],
            "invalid_environment",
            "AIR_VM_DAEMON_HEALTH_TIMEOUT",
        ),
        (
            "a float progress budget",
            &[("AIR_VM_DAEMON_PROGRESS_TIMEOUT", "8.0")],
            "invalid_environment",
            "AIR_VM_DAEMON_PROGRESS_TIMEOUT",
        ),
        (
            "a daemon port past the TCP range",
            &[("AIR_VM_DAEMON_PORT", "70000")],
            "invalid_environment",
            "AIR_VM_DAEMON_PORT",
        ),
        (
            "an empty explicit pool",
            &[("AIR_VM_WORKERS", ", ,")],
            "invalid_worker_pool",
            "names no workers",
        ),
        (
            "a duplicated explicit pool",
            &[("AIR_VM_WORKERS", "air-docker-1,air-docker-1")],
            "invalid_worker_pool",
            "distinct",
        ),
    ];
    // A Docker pool on a macOS host, which reads every variable of the table.
    for (what, pairs, code, mentions) in cases {
        let refusal = refuse_on(HostOs::Macos, docker(), &env(pairs));
        assert_eq!(refusal.code, code, "{what}: {}", refusal.message);
        assert_eq!(refusal.exit, Exit::USAGE, "{what}");
        assert!(refusal.message.contains(mentions), "{what}: {}", refusal.message);
    }
}

// Only a Tart worker has a disk that the controller sizes: 120 GB by default, from 80 to 4000. The floor holds the
// macOS image and the writable state. A Docker pool does not read the setting, so a value that a shell still exports
// is not refused there.
#[test]
fn only_a_tart_worker_has_a_disk_size() {
    assert_eq!(load(tart_macos(), &env(&[])).vm_root_disk_gb, 120);
    assert_eq!(load(tart_macos(), &env(&[("AIR_VM_ROOT_DISK_GB", "80")])).vm_root_disk_gb, 80);
    for (value, mentions) in [("79", "at least 80"), ("4001", "4000"), ("many", "AIR_VM_ROOT_DISK_GB")] {
        let refusal = refuse(tart_macos(), &env(&[("AIR_VM_ROOT_DISK_GB", value)]));
        assert_eq!(
            (refusal.code.as_ref(), refusal.exit),
            ("invalid_environment", Exit::USAGE),
            "{value}"
        );
        assert!(refusal.message.contains(mentions), "{value}: {}", refusal.message);
    }
    for host in [HostOs::Macos, HostOs::Linux, HostOs::Windows] {
        for value in ["39", "4001", "many"] {
            let pool = load_on(host, docker(), &env(&[("AIR_VM_ROOT_DISK_GB", value)]));
            assert_eq!(pool.vm_root_disk_gb, 0, "{host} {value}");
        }
    }
}

// A count is a trimmed base-ten integer and nothing else: every other spelling is refused rather than
// reinterpreted as a different number.
#[test]
fn a_count_is_a_strict_base_ten_positive_integer() {
    for spelling in ["8.0", "0x10", "1e3", "0b1000", "0o10", "1_000", "Infinity", "+8"] {
        let refusal = refuse(docker(), &env(&[("AIR_VM_CPU", spelling)]));
        assert_eq!(refusal.code, "invalid_environment", "AIR_VM_CPU={spelling}");
    }
    assert_eq!(load(docker(), &env(&[("AIR_VM_CPU", "  12  ")])).vm_cpu, 12);
}

// The two axes are not independent, and the pair is refused once here. Parallels needs an Aqua session, and Tart runs
// the macOS golden only, so each refuses a Linux guest, and the message says why.
#[test]
fn parallels_and_tart_refuse_a_linux_guest() {
    for (backend, reason) in [(Backend::Parallels, "Aqua session"), (Backend::Tart, "--backend docker")] {
        let refusal = refuse(
            Selection {
                backend,
                guest_os: GuestOs::Linux,
            },
            &env(&[]),
        );
        assert_eq!(
            (refusal.code.as_ref(), refusal.exit),
            ("unsupported_backend_operation", Exit::USAGE),
            "{backend:?}"
        );
        assert!(refusal.message.contains(reason), "{backend:?}: {}", refusal.message);
    }
}

#[test]
fn backend_parsing_is_one_flag_over_two_axes() {
    for (value, backend, guest_os) in [
        ("tart", Backend::Tart, GuestOs::Macos),
        ("parallels", Backend::Parallels, GuestOs::Macos),
        ("docker", Backend::Docker, GuestOs::Linux),
        ("container-linux", Backend::ContainerLinux, GuestOs::Linux),
    ] {
        let selection: Selection = value.parse().expect("a known backend");
        assert_eq!(selection, Selection { backend, guest_os });
        assert_eq!(selection.label(), value);
        assert_eq!(selection.to_string(), value);
    }
    // `linux` named the retired Tart Linux pool.
    for retired in ["vmware", "linux"] {
        let refusal = retired.parse::<Selection>().expect_err("an unknown backend");
        assert_eq!(refusal.code, "usage");
        // The refusal lists every spelling, so an operator who typed a wrong one reads the right one.
        assert_eq!(refusal.message, "--backend must be tart, parallels, docker or container-linux");
    }
    // One value rather than two defaults: falling back to the axes separately can compose a rejected pair.
    assert_eq!(Selection::DEFAULT, docker());
    assert_eq!(Selection::DEFAULT.label(), "docker");
    assert_eq!(Selection::default(), Selection::DEFAULT);
}

// A backend is written into a lease and a worker state file with the spelling `--backend` accepts, and reads back.
#[test]
fn a_backend_serializes_as_its_flag_spelling() {
    for (backend, spelling) in [
        (Backend::Tart, "tart"),
        (Backend::Parallels, "parallels"),
        (Backend::Docker, "docker"),
        (Backend::ContainerLinux, "container-linux"),
    ] {
        assert_eq!(backend.as_str(), spelling);
        assert_eq!(backend.to_string(), spelling);
        let json = serde_json::to_string(&backend).expect("a backend serializes");
        assert_eq!(json, format!("\"{spelling}\""));
        assert_eq!(serde_json::from_str::<Backend>(&json).expect("a backend reads back"), backend);
    }
    serde_json::from_str::<Backend>("\"testingui\"").expect_err("the lowercase spelling is not a backend");
}

#[test]
fn the_host_repo_refuses_to_be_read_before_it_is_resolved() {
    let config = load(docker(), &env(&[]));
    let refusal = config.host_repo().expect_err("an unresolved repository");
    assert_eq!(refusal.code, "host_paths_unresolved");
    assert!(refusal.message.contains("ensure_host_paths"), "{}", refusal.message);
    config.host_bazel_user_root().unwrap_err();
    // The configured value is still readable: it is what the resolver realpaths.
    let configured = POOL_HOST.bazel_user_root(Path::new("/Users/air"));
    assert_eq!(config.configured_bazel_user_root(), configured);

    // Resolving to nothing is refused rather than recorded.
    assert!(config.set_host_paths("", "/x").is_err());
    let root = configured.as_path();
    config.set_host_paths("/repo", root).expect("the paths are recorded");
    assert_eq!(config.host_repo(), Ok(Path::new("/repo")));
    assert_eq!(config.host_bazel_user_root(), Ok(Path::new(root)));
    // Set once: the same paths again are fine, other paths are refused rather than silently replacing them.
    config.set_host_paths("/repo", root).unwrap();
    let conflict = config.set_host_paths("/elsewhere", root).expect_err("other paths are refused");
    assert_eq!(conflict.code, "host_paths_conflict");
    assert_eq!(config.host_repo(), Ok(Path::new("/repo")));
}

// A Parallels worker's name comes from the user's own VM and could collide with a Tart slot, so its directory is
// keyed apart.
#[test]
fn a_parallels_worker_directory_is_keyed_apart() {
    let tart = load(tart_macos(), &env(&[]));
    let parallels = load(parallels(), &env(&[("AIR_VM_PARALLELS_VM", "air-macos-1")]));
    let workers = tart.runtime_root.join("workers");
    assert_eq!(tart.worker_dir("air-macos-1"), workers.join("air-macos-1"));
    assert_eq!(parallels.worker_dir("air-macos-1"), workers.join("parallels-air-macos-1"));
    let dir = tart.worker_dir("air-macos-1");
    assert_eq!(tart.pid_path("air-macos-1"), dir.join("tart.pid"));
    assert_eq!(tart.lease_path("air-macos-1"), dir.join("lease.json"));
    assert_eq!(tart.worker_provenance_path("air-macos-1"), dir.join("provenance.json"));
    assert_eq!(tart.suspended_state_path("air-macos-1"), dir.join("suspended.json"));
    assert_eq!(tart.tart_log_path("air-macos-1"), dir.join("tart.log"));
    assert_eq!(tart.guest_boot_build_log_path(), tart.runtime_root.join("guest-boot-build.log"));
}

#[test]
fn a_worker_outside_the_pool_is_refused() {
    let config = load(docker(), &env(&[]));
    config.require_pool_worker("air-docker-2").unwrap();
    let refusal = config.require_pool_worker("air-macos-1").expect_err("a worker from another pool");
    assert_eq!(refusal.code, "unknown_worker");
    // The message names the pool, so the reader does not have to guess which pool they reached.
    assert!(refusal.message.contains("air-docker-1, air-docker-2"), "{}", refusal.message);
}

#[test]
fn the_pool_names_are_distinct_per_guest() {
    let linux = load(docker(), &env(&[])).workers;
    let macos = load(tart_macos(), &env(&[])).workers;
    assert!(linux.iter().all(|name| !macos.contains(name)), "{linux:?} {macos:?}");
}

#[test]
fn an_explicit_pool_fixes_its_size() {
    let config = load(
        docker(),
        &env(&[("AIR_VM_WORKERS", " air-docker-7 , air-docker-9 "), ("AIR_VM_MAX_WORKERS", "16")]),
    );
    assert_eq!(config.workers, ["air-docker-7", "air-docker-9"]);
    let scaled = load(docker(), &env(&[("AIR_VM_MAX_WORKERS", "5")]));
    assert_eq!(scaled.workers.len(), 5);
    assert_eq!(scaled.workers[4], "air-docker-5");
}
