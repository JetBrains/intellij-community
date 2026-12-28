//! The container-linux backend, the container engine, the macOS release and the container worker.

use pretty_assertions::assert_eq;

use super::*;

// --- the testing-ui container ----------------------------------------------------------------------------------

/// The testing-ui container is the skill's: its `ubuntu` account, its Xvnc on `:1`, and one slot. The writable state
/// lives on the container disk under the account's home, as on every other backend. The two settings that name the
/// skill's script and its output root default under the checkout that holds the skill directory, and every default
/// yields to its variable.
#[test]
fn the_container_linux_defaults_are_the_skills_container() {
    let config = load(container_linux(), &env(&[]));
    assert_eq!((config.backend, config.guest_os), (Backend::ContainerLinux, GuestOs::Linux));
    assert_eq!(config.workers, ["container-linux-1"]);
    assert_eq!(
        (
            config.vm_user.as_str(),
            config.vm_uid.as_str(),
            config.vm_home.as_str(),
            config.vm_data.as_str(),
        ),
        ("ubuntu", "1000", "/home/ubuntu", "/home/ubuntu/WorkerData")
    );
    assert_eq!(config.vm_tmp, "/home/ubuntu/WorkerData/tmp");
    assert_eq!(config.vm_runs_root, "/home/ubuntu/WorkerData/state/ui-runs");
    assert_eq!(config.vm_agent, "/home/ubuntu/WorkerData/state/vm-guest-agent");
    assert_eq!(config.guest_display, ":1");
    // A container has no disk of its own to grow, and the slot has a directory of its own under the runtime root.
    assert_eq!(config.vm_root_disk_gb, 0);
    assert_eq!(config.worker_key("container-linux-1"), "container-linux-container-linux-1");
    let checkout = Path::new("/repo");
    assert_eq!(
        config.container_linux_script,
        checkout.join(".agents/skills/testing-ui/scripts/container.cmd")
    );
    assert_eq!(config.container_linux_root, checkout.join("out/testing-ui"));
    // The published host port of the daemon derives from the checkout: off the skill's own ranges, and stable.
    assert!((12_000..20_000).contains(&config.daemon_host_port), "{}", config.daemon_host_port);
    assert_eq!(config.daemon_host_port, load(container_linux(), &env(&[])).daemon_host_port);
    // The Docker pool keeps its own defaults.
    let docker = load(docker(), &env(&[]));
    assert_eq!((docker.vm_user.as_str(), docker.guest_display.as_str()), ("admin", ":88"));

    let moved = load(
        container_linux(),
        &env(&[
            ("AIR_VM_USER", "tester"),
            ("AIR_VM_DATA", "/work/elsewhere"),
            ("AIR_VM_DISPLAY", ":2"),
            ("AIR_VM_DAEMON_HOST_PORT", "15555"),
        ]),
    );
    assert_eq!(
        (moved.vm_user.as_str(), moved.vm_home.as_str(), moved.vm_data.as_str()),
        ("tester", "/home/tester", "/work/elsewhere")
    );
    assert_eq!(moved.guest_display, ":2");
    assert_eq!(moved.daemon_host_port, 15_555);
}

/// The profile follows the selection: a Docker guest gets the profile of its OS, and the testing-ui container gets
/// the Linux spellings, its shares at their host paths, and no root.
#[test]
fn the_profile_follows_the_selection() {
    assert_eq!(docker().profile(), GuestOs::Linux.profile());
    assert!(docker().profile().privileged);
    for selection in [tart_macos(), parallels()] {
        assert_eq!(selection.profile(), GuestOs::Macos.profile(), "{selection}");
        assert!(selection.profile().privileged, "{selection}");
    }
    let profile = container_linux().profile();
    let linux = GuestOs::Linux.profile();
    assert_eq!(
        (profile.os, profile.privileged, profile.shares_at_host_paths),
        (GuestOs::Linux, false, true)
    );
    assert_eq!(
        (
            profile.share_mount,
            profile.chown,
            profile.link_flags,
            profile.virtiofs,
            linux.shares_at_host_paths
        ),
        (linux.share_mount, linux.chown, linux.link_flags, linux.virtiofs, false)
    );
    // The loaded settings carry the selection's profile, not the OS one.
    assert_eq!(load(container_linux(), &env(&[])).guest, profile);
    assert_eq!(load(docker(), &env(&[])).guest, linux);
}

/// The skill's script runs one container, so the pool has one slot, and a request for more is refused by the name
/// of the variable and of the backend. A Docker pool still scales.
#[test]
fn a_container_linux_pool_has_one_slot() {
    assert_eq!(load(container_linux(), &env(&[])).workers, ["container-linux-1"]);
    assert_eq!(
        load(container_linux(), &env(&[("AIR_VM_MAX_WORKERS", "1")])).workers,
        ["container-linux-1"]
    );
    let refusal = refuse(container_linux(), &env(&[("AIR_VM_MAX_WORKERS", "2")]));
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("invalid_worker_pool", Exit::USAGE));
    assert!(
        refusal.message.contains("AIR_VM_MAX_WORKERS") && refusal.message.contains("container-linux"),
        "{}",
        refusal.message
    );
    assert_eq!(load(docker(), &env(&[("AIR_VM_MAX_WORKERS", "2")])).workers.len(), 2);
}

// --- the Docker engine -----------------------------------------------------------------------------------------

/// The engine rule: a variable that names an engine wins on every host. With neither set, a macOS 15 host keeps the
/// host engine with the pinned CLI, and another host runs `docker` on `PATH` against the engine it has.
#[test]
fn the_docker_engine_follows_the_environment_and_the_host() {
    let docker_on_path = Some(PathBuf::from("docker"));
    let named = Some(PathBuf::from("/opt/orbstack/bin/docker"));
    type Case<'a> = (HostOs, &'a [(&'a str, &'a str)], Option<PathBuf>);
    let cases: [Case<'_>; 9] = [
        (HostOs::Macos, &[], None),
        (HostOs::Macos, &[("DOCKER_BIN", "/opt/orbstack/bin/docker")], named.clone()),
        (HostOs::Macos, &[("DOCKER_HOST", "unix:///var/run/docker.sock")], None),
        (HostOs::Linux, &[], docker_on_path.clone()),
        (HostOs::Linux, &[("DOCKER_BIN", "/opt/orbstack/bin/docker")], named.clone()),
        (HostOs::Linux, &[("DOCKER_HOST", "tcp://engine:2375")], docker_on_path.clone()),
        (HostOs::Windows, &[], docker_on_path.clone()),
        (HostOs::Windows, &[("DOCKER_BIN", "/opt/orbstack/bin/docker")], named),
        (
            HostOs::Windows,
            &[("DOCKER_HOST", "npipe:////./pipe/docker_engine")],
            docker_on_path,
        ),
    ];
    for (host, pairs, program) in cases {
        let config = load_on(host, docker(), &env(pairs));
        assert_eq!(config.docker_engine, DockerEngine::Host, "{host} {pairs:?}");
        assert_eq!(config.docker, program, "{host} {pairs:?}");
        assert!(!config.runs_container_engine(), "{host} {pairs:?}");
        assert_eq!(
            config.docker_host.as_deref(),
            pairs.iter().find(|(name, _)| *name == "DOCKER_HOST").map(|(_, value)| *value),
            "{host} {pairs:?}"
        );
    }
}

/// The version rule of a macOS host that names no engine: macOS 26 or newer on Apple silicon runs Apple `container`.
/// An older macOS, an Intel Mac and a Mac of unknown release keep the host engine. `DOCKER_BIN` and `DOCKER_HOST`
/// name the host engine on every release. Decision 2026-11-18-the-docker-backend-runs-on-the-host-engine-or-apple-container records the rule.
#[test]
fn the_macos_version_chooses_the_engine() {
    let intel_26 = MacosHost {
        apple_silicon: false,
        ..MACOS_26
    };
    let macos_27 = MacosHost { major: 27, ..MACOS_26 };
    type Case<'a> = (MacosHost, &'a [(&'a str, &'a str)], DockerEngine);
    let cases: [Case<'_>; 7] = [
        (MACOS_26, &[], DockerEngine::AppleContainer),
        (macos_27, &[], DockerEngine::AppleContainer),
        (MACOS_15, &[], DockerEngine::Host),
        // Apple builds `container` for Apple silicon only.
        (intel_26, &[], DockerEngine::Host),
        (MACOS_26, &[("DOCKER_HOST", "unix:///var/run/docker.sock")], DockerEngine::Host),
        (MACOS_26, &[("DOCKER_BIN", "/opt/orbstack/bin/docker")], DockerEngine::Host),
        (MACOS_15, &[("DOCKER_BIN", "/opt/orbstack/bin/docker")], DockerEngine::Host),
    ];
    for (macos, pairs, engine) in cases {
        let config = load_on_release(HostOs::Macos, macos, docker(), &env(pairs));
        assert_eq!(config.docker_engine, engine, "{macos:?} {pairs:?}");
        assert_eq!(
            config.runs_container_engine(),
            engine == DockerEngine::AppleContainer,
            "{macos:?} {pairs:?}"
        );
    }
    // A macOS host whose release is unknown keeps the host engine.
    let unknown = Config::load_on(HostOs::Macos, HostFacts::default(), docker(), &env(&[]), Path::new(WORKSPACE)).unwrap();
    assert_eq!(unknown.docker_engine, DockerEngine::Host);
    // The release takes no part on another host.
    for host in [HostOs::Linux, HostOs::Windows] {
        assert_eq!(
            load_on_release(host, MACOS_26, docker(), &env(&[])).docker_engine,
            DockerEngine::Host,
            "{host}"
        );
    }
    // A macOS 26 worker gets the memory of one container, and no disk.
    let config = load_on_release(HostOs::Macos, MACOS_26, docker(), &env(&[]));
    assert_eq!((config.vm_memory_mib, config.vm_root_disk_gb), (CONTAINER_WORKER_MEMORY_MIB, 0));
    assert_eq!(CONTAINER_MACOS_MAJOR, 26);
    assert_eq!(
        (DockerEngine::Host.as_str(), DockerEngine::AppleContainer.as_str()),
        ("host", "container")
    );
    // The engine is a fact of the Docker backend only: a Tart pool on such a Mac runs no Apple `container`.
    assert!(!load_on_release(HostOs::Macos, MACOS_26, tart_macos(), &env(&[])).runs_container_engine());
}

/// The settings keep the release of a macOS host, which the gate of the Apple `container` engine reads. Another host
/// keeps no release.
#[test]
fn the_settings_keep_the_macos_release() {
    let older = load_on_release(HostOs::Macos, MACOS_15, docker(), &env(&[]));
    assert_eq!((older.docker_engine, older.macos), (DockerEngine::Host, Some(MACOS_15)));
    assert_eq!(load_on_release(HostOs::Linux, MACOS_26, docker(), &env(&[])).macos, None);
}

/// A macOS host reads its release from its version file, and another host has none.
#[test]
fn the_host_reads_its_own_release() {
    let release = MacosHost::read();
    if HostOs::CURRENT == HostOs::Macos {
        let release = release.expect("a macOS host names its release");
        assert!(release.major >= 11, "{release:?}");
        assert_eq!(release.apple_silicon, cfg!(target_arch = "aarch64"));
    } else {
        assert_eq!(release, None);
    }
}

/// The release comes from `ProductVersion` of `SystemVersion.plist`, in the XML that macOS 27.0.1 writes.
#[test]
fn the_macos_release_is_the_major_of_the_product_version() {
    let plist = |version: &str| {
        format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plist version=\"1.0\">\n<dict>\n\t<key>ProductBuildVersion</key>\n\
             \t<string>26A434</string>\n\t<key>ProductUserVisibleVersion</key>\n\t<string>{version}</string>\n\
             \t<key>ProductVersion</key>\n\t<string>{version}</string>\n</dict>\n</plist>\n"
        )
    };
    assert_eq!(product_major(&plist("27.0.1")), Some(27));
    assert_eq!(product_major(&plist("26.0")), Some(26));
    assert_eq!(product_major(&plist("15.7.3")), Some(15));
    assert_eq!(product_major(&plist("26")), Some(26));
    assert_eq!(product_major(&plist("")), None);
    assert_eq!(product_major(&plist("x.1")), None);
    assert_eq!(product_major("<plist><dict></dict></plist>"), None);
}

/// `AIR_VM_DOCKER_ENGINE` is removed. A set value of any word is refused on every host and every backend, and the
/// message says that the macOS version chooses the engine. An empty value reads as unset.
#[test]
fn the_removed_engine_variable_is_refused() {
    for host in [HostOs::Macos, HostOs::Linux, HostOs::Windows] {
        for value in ["container", "lima", "orbstack"] {
            let refusal = refuse_on(host, docker(), &env(&[("AIR_VM_DOCKER_ENGINE", value)]));
            assert_eq!(
                (refusal.code.as_ref(), refusal.exit),
                ("invalid_environment", Exit::USAGE),
                "{host} {value}"
            );
            for named in [
                "AIR_VM_DOCKER_ENGINE is removed",
                "the macOS version chooses the engine",
                "DOCKER_HOST",
            ] {
                assert!(refusal.message.contains(named), "{named:?} in {}", refusal.message);
            }
        }
    }
    let refusal = refuse_on_release(
        HostOs::Macos,
        MACOS_26,
        tart_macos(),
        &env(&[("AIR_VM_DOCKER_ENGINE", "container")]),
    );
    assert_eq!(refusal.code, "invalid_environment");
    let empty = load_on_release(HostOs::Macos, MACOS_26, docker(), &env(&[("AIR_VM_DOCKER_ENGINE", "")]));
    assert_eq!(empty.docker_engine, DockerEngine::AppleContainer);
}

/// `AIR_VM_LIMA_HOME` is removed with the Lima engine. A set value is refused on every host and every backend, and
/// the message says that the variable is removed. An empty value reads as unset.
#[test]
fn the_removed_lima_home_is_refused() {
    let lima_home = [("AIR_VM_LIMA_HOME", "/Users/air/.local/state/JetBrains/air-vm-ui-tests/lima")];
    for host in [HostOs::Macos, HostOs::Linux, HostOs::Windows] {
        let refusal = refuse_on(host, docker(), &env(&lima_home));
        assert_eq!(
            (refusal.code.as_ref(), refusal.exit),
            ("invalid_environment", Exit::USAGE),
            "{host}"
        );
        assert!(
            refusal.message.starts_with("AIR_VM_LIMA_HOME is removed with the Lima engine"),
            "{}",
            refusal.message
        );
    }
    assert_eq!(refuse(tart_macos(), &env(&lima_home)).code, "invalid_environment");
    load_on(HostOs::Macos, docker(), &env(&[("AIR_VM_LIMA_HOME", "")]));
}

/// On the Apple `container` engine the memory is per worker, the CPUs are those of a Linux worker, no disk is sized,
/// and `CONTAINER_BIN` and `AIR_VM_DNS` are read.
#[test]
fn a_container_worker_has_its_own_memory_and_takes_a_nameserver() {
    let config = load_on_release(HostOs::Macos, MACOS_26, docker(), &env(&[]));
    assert_eq!(
        (config.vm_cpu, config.vm_memory_mib, config.vm_root_disk_gb),
        (8, CONTAINER_WORKER_MEMORY_MIB, 0)
    );
    assert_eq!(CONTAINER_WORKER_MEMORY_MIB, 8_192);
    assert_eq!(config.vm_dns, None);
    assert_eq!(config.container_system_log_path(), config.runtime_root.join("container-system.log"));
    let named = load_on_release(
        HostOs::Macos,
        MACOS_26,
        docker(),
        &env(&[
            ("CONTAINER_BIN", "/usr/local/bin/container"),
            ("AIR_VM_DNS", "10.0.0.53"),
            ("AIR_VM_MEMORY_MB", "6144"),
        ]),
    );
    assert!(named.runs_container_engine());
    assert_eq!(named.container.as_deref(), Some(Path::new("/usr/local/bin/container")));
    assert_eq!(named.vm_dns.as_deref(), Some("10.0.0.53"));
    assert_eq!(named.vm_memory_mib, 6_144);
    let refusal = refuse_on_release(HostOs::Macos, MACOS_26, docker(), &env(&[("AIR_VM_DNS", "dns.example")]));
    assert_eq!(refusal.code, "invalid_environment");
    assert!(refusal.message.contains("AIR_VM_DNS"), "{}", refusal.message);
    assert_eq!(CONTAINER_LABEL, "@community//tools/vm:air_container_darwin_arm64");
    assert_eq!(label_target(CONTAINER_LABEL), "air_container_darwin_arm64");
}

/// A worker on Apple `container` is host-only, because a NAT network makes macOS hold DNS port 53 of the host. An
/// explicit `nat` is kept, and the two modes that only Tart has are refused. No other pool takes `host-only`.
#[test]
fn a_container_worker_is_host_only_by_default() {
    let network = |environment: &Environment| load_on_release(HostOs::Macos, MACOS_26, docker(), environment).vm_network;
    assert_eq!(network(&env(&[])), VmNetwork::HostOnly);
    for mode in [VmNetwork::HostOnly, VmNetwork::Nat] {
        assert_eq!(network(&env(&[("AIR_VM_NETWORK", mode.as_str())])), mode);
    }
    for mode in ["softnet", "bridged", "none"] {
        let refusal = refuse_on_release(HostOs::Macos, MACOS_26, docker(), &env(&[("AIR_VM_NETWORK", mode)]));
        assert_eq!(refusal.code, "invalid_environment");
        assert!(refusal.message.contains(r#""host-only" or "nat""#), "{}", refusal.message);
    }

    let host_engine = env(&[("DOCKER_HOST", "unix:///var/run/docker.sock")]);
    assert_eq!(network(&host_engine), VmNetwork::Nat);
    assert_eq!(load(tart_macos(), &env(&[])).vm_network, VmNetwork::Nat);
    for selection in [tart_macos(), docker()] {
        let refusal = refuse(selection, &env(&[("AIR_VM_NETWORK", "host-only")]));
        assert_eq!(refusal.code, "invalid_environment");
        assert!(refusal.message.contains("softnet"), "{}", refusal.message);
    }
}

/// The labels name the aliases of the repositories of `docker.MODULE.bazel`, one per host architecture, and the target
/// of each alias is the repository name.
#[test]
fn the_pinned_docker_cli_labels_follow_the_architecture() {
    assert_eq!(docker_cli_label(GuestArch::Arm64), "@community//tools/vm:air_docker_darwin_arm64");
    assert_eq!(docker_cli_label(GuestArch::X86_64), "@community//tools/vm:air_docker_darwin_x86_64");
    assert_eq!(label_target(TART_LABEL), "air_tart");
}
