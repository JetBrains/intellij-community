//! The pool size from the host memory, the idle stop, the export, the slots, the profiles and the root disk options.

use pretty_assertions::assert_eq;

use super::*;

/// A Docker pool on a macOS 26 host of `memory_mib`, which runs the Apple `container` engine.
fn container_pool(memory_mib: Option<u64>, pairs: &[(&str, &str)]) -> Config {
    let facts = HostFacts {
        macos: Some(MACOS_26),
        memory_mib,
    };
    Config::load_on(HostOs::Macos, facts, docker(), &env(pairs), Path::new(WORKSPACE))
        .unwrap_or_else(|refusal| panic!("the environment was refused: {refusal:?}"))
}

const GIB: u64 = 1024;

/// The variables of one case.
type Pairs<'a> = &'a [(&'a str, &'a str)];

// On the Apple `container` engine the workers get at most a quarter of the host memory, from 2 slots to 16.
#[test]
fn the_container_pool_follows_the_host_memory() {
    let cases: [(Option<u64>, Pairs<'_>, usize); 7] = [
        (Some(128 * GIB), &[], 4),
        (Some(256 * GIB), &[], 8),
        (Some(64 * GIB), &[], 2),
        (Some(32 * GIB), &[], 2),
        (Some(1024 * GIB), &[], 16),
        (None, &[], 2),
        // Larger workers give fewer slots.
        (Some(128 * GIB), &[("AIR_VM_MEMORY_MB", "16384")], 2),
    ];
    for (memory_mib, pairs, slots) in cases {
        let config = container_pool(memory_mib, pairs);
        assert_eq!(config.docker_engine, DockerEngine::AppleContainer);
        assert_eq!(config.workers.len(), slots, "{memory_mib:?} {pairs:?}");
        assert_eq!(config.host_memory_mib, memory_mib);
    }
    let sized = container_pool(Some(128 * GIB), &[]);
    assert_eq!(sized.workers[3], "air-docker-4");
    assert_eq!(sized.pool_rule.to_string(), "host 128 GiB, 8 GiB per worker");
    assert_eq!(container_pool(None, &[]).pool_rule, PoolRule::UnknownHostMemory);
}

// `AIR_VM_MAX_WORKERS` and `AIR_VM_WORKERS` win over the host memory rule.
#[test]
fn a_pool_setting_wins_over_the_host_memory() {
    let max = container_pool(Some(128 * GIB), &[("AIR_VM_MAX_WORKERS", "3")]);
    assert_eq!((max.workers.len(), max.pool_rule), (3, PoolRule::MaxWorkers));
    assert_eq!(max.pool_rule.to_string(), "AIR_VM_MAX_WORKERS");
    let named = container_pool(Some(128 * GIB), &[("AIR_VM_WORKERS", "air-docker-1")]);
    assert_eq!((named.workers.len(), named.pool_rule), (1, PoolRule::Named));
}

// A container on the host engine has no cap, so that pool keeps 2 slots on a large host: a named engine and an older
// Mac alike. A Tart pool keeps 2 slots too.
#[test]
fn only_the_container_pool_follows_the_host_memory() {
    let named = container_pool(Some(128 * GIB), &[("DOCKER_HOST", "unix:///var/run/docker.sock")]);
    assert_eq!(named.docker_engine, DockerEngine::Host);
    assert_eq!((named.workers.len(), named.pool_rule), (2, PoolRule::Default));
    let older_facts = HostFacts {
        macos: Some(MACOS_15),
        memory_mib: Some(128 * GIB),
    };
    let older = Config::load_on(HostOs::Macos, older_facts, docker(), &env(&[]), Path::new(WORKSPACE)).unwrap();
    assert_eq!(older.docker_engine, DockerEngine::Host);
    assert_eq!((older.workers.len(), older.pool_rule), (2, PoolRule::Default));
    let facts = HostFacts {
        macos: Some(MACOS_26),
        memory_mib: Some(128 * GIB),
    };
    let tart = Config::load_on(HostOs::Macos, facts, tart_macos(), &env(&[]), Path::new(WORKSPACE)).unwrap();
    assert_eq!(tart.workers.len(), 2);
}

// An idle Apple `container` worker stops an hour after its release by default. Seconds, zero included, or `off`
// change it, and a malformed value is refused. Every other engine and backend has no idle stop.
#[test]
fn the_idle_stop_is_the_container_engines_alone() {
    let pool = |pairs: &[(&str, &str)]| container_pool(Some(128 * GIB), pairs).idle_stop;
    assert_eq!(pool(&[]), Some(IDLE_STOP_DEFAULT));
    assert_eq!(IDLE_STOP_DEFAULT, Duration::from_secs(3_600));
    assert_eq!(pool(&[("AIR_VM_IDLE_STOP", "60")]), Some(Duration::from_secs(60)));
    assert_eq!(pool(&[("AIR_VM_IDLE_STOP", "0")]), Some(Duration::ZERO));
    assert_eq!(pool(&[("AIR_VM_IDLE_STOP", "off")]), None);
    assert_eq!(
        pool(&[("AIR_VM_IDLE_STOP", "60"), ("DOCKER_HOST", "unix:///var/run/docker.sock")]),
        None
    );
    assert_eq!(load(docker(), &env(&[("AIR_VM_IDLE_STOP", "60")])).idle_stop, None);
    assert_eq!(load(tart_macos(), &env(&[])).idle_stop, None);
    for malformed in ["-1", "1h", "1.5", "never"] {
        let refusal = refuse(docker(), &env(&[("AIR_VM_IDLE_STOP", malformed)]));
        assert_eq!(refusal.code, "invalid_environment", "{malformed}");
        assert!(refusal.message.contains("AIR_VM_IDLE_STOP"), "{}", refusal.message);
    }
}

// A run exports nothing by default. `failed` and `all` name what it exports, always into the export directory of the
// checkout, and any other value is refused.
#[test]
fn the_export_is_off_unless_the_environment_names_it() {
    let settings = load(docker(), &env(&[]));
    assert_eq!(settings.export, Export::Off);
    assert_eq!(settings.export_root, Path::new("/repo/out/air/vm-export"));
    assert_eq!(load(docker(), &env(&[("AIR_VM_EXPORT", "failed")])).export, Export::Failed);
    assert_eq!(load(docker(), &env(&[("AIR_VM_EXPORT", "all")])).export, Export::All);
    let refusal = refuse(docker(), &env(&[("AIR_VM_EXPORT", "yes")]));
    assert_eq!(refusal.code, "invalid_environment");
    assert!(refusal.message.contains("AIR_VM_EXPORT"), "{}", refusal.message);
}

#[test]
fn the_default_slots_are_a_pure_rule() {
    assert_eq!(default_docker_slots(Some(128 * GIB), 8_192), 4);
    assert_eq!(default_docker_slots(Some(128 * GIB), 0), MAX_POOL_SLOTS);
    assert_eq!(default_docker_slots(Some(u64::MAX), 1), MAX_POOL_SLOTS);
    assert_eq!(default_docker_slots(None, 8_192), DEFAULT_POOL_SLOTS);
    assert_eq!(
        PoolRule::HostMemory {
            host_mib: 7_680,
            worker_mib: 2_048
        }
        .to_string(),
        "host 7.5 GiB, 2 GiB per worker"
    );
}

// The set of guests is closed, so a guest with no profile cannot be constructed; its spelling is a usage
// refusal, and every profile field is set.
#[test]
fn a_guest_with_no_profile_is_refused() {
    let refusal = "windows".parse::<GuestOs>().expect_err("no windows profile");
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("usage", Exit::USAGE));
    for os in [GuestOs::Macos, GuestOs::Linux] {
        let profile = os.profile();
        assert_eq!(profile.os, os);
        for field in [profile.share_mount, profile.chown, profile.link_flags] {
            assert!(!field.is_empty(), "{os}: {profile:?}");
        }
        assert_eq!(os.as_str().parse::<GuestOs>(), Ok(os));
    }
}

// Only a macOS guest has the VirtioFS device. Its mount binaries are absolute, because the remount sweep runs under
// `sudo -H`, whose `secure_path` on a macOS guest has no `/sbin`.
#[test]
fn only_the_macos_guest_has_a_virtiofs_device_with_absolute_binaries() {
    assert_eq!(GuestOs::Linux.profile().virtiofs, None);
    let virtiofs = GuestOs::Macos.profile().virtiofs.expect("the macOS guest has the device");
    for field in [virtiofs.mounted_filesystem, virtiofs.mount_shares] {
        assert!(!field.is_empty(), "{virtiofs:?}");
    }
    assert!(
        virtiofs.mount_binary.starts_with('/') && virtiofs.umount_binary.starts_with('/'),
        "{virtiofs:?}"
    );
}

// First refusal wins, in the order the readers run, so one invalid environment produces one message.
#[test]
fn the_first_refusal_wins() {
    let refusal = refuse(
        docker(),
        &env(&[
            ("AIR_VM_NETWORK", "bridged"),
            ("AIR_VM_ROOT_DISK_OPTS", "NOPE;"),
            ("AIR_VM_CPU", "many"),
        ]),
    );
    assert!(refusal.message.contains("AIR_VM_NETWORK"), "{}", refusal.message);
}

// Root-disk options are concatenated into a `tart run` argv, so a shell metacharacter is an injection site.
#[test]
fn root_disk_options_accept_only_tarts_own_spelling() {
    for value in ["caching=cached,sync=none", "sync=none", "caching", ""] {
        let result = Config::load_on(
            POOL_HOST,
            facts(MACOS_15),
            tart_macos(),
            &env(&[("AIR_VM_ROOT_DISK_OPTS", value)]),
            Path::new("/repo"),
        );
        assert!(result.is_ok(), "{value:?} was refused: {result:?}");
    }
    for value in ["caching=Cached", "sync=none;rm -rf /", "sync = none", "caching,,sync"] {
        let result = Config::load_on(
            POOL_HOST,
            facts(MACOS_15),
            tart_macos(),
            &env(&[("AIR_VM_ROOT_DISK_OPTS", value)]),
            Path::new("/repo"),
        );
        assert!(result.is_err(), "{value:?} was accepted");
    }
}

#[test]
fn a_name_is_what_a_shell_carries_unquoted() {
    for name in ["air-docker-1", "run.2026_09", "A-z.0_9"] {
        assert!(validate_name(name, "worker name").is_ok(), "{name}");
    }
    for name in ["", "../escape", "a b", "a/b", "semi;colon", "ünicode"] {
        let refusal = validate_name(name, "run id").expect_err(name);
        assert_eq!((refusal.code.as_ref(), refusal.exit), ("unsafe_name", Exit::USAGE));
        assert!(refusal.message.starts_with("run id contains"), "{}", refusal.message);
    }
}

// `get` treats an empty value as unset, but a child's environment is built from `pairs`, and a child that was given
// `NO_COLOR=` must see it as given.
#[test]
fn the_pairs_keep_an_empty_value() {
    let environment = Environment::from_pairs([("NO_COLOR", ""), ("HOME", "/Users/air")]);
    assert_eq!(environment.get("NO_COLOR"), None);
    let mut pairs: Vec<(String, String)> = environment.pairs().collect();
    pairs.sort();
    assert_eq!(
        pairs,
        [("HOME".to_owned(), "/Users/air".to_owned()), ("NO_COLOR".to_owned(), String::new())]
    );
}
