//! The daemon budgets, the presentation, the pins, the macOS defaults, the Linux Node, the run secrets and the bridged network.

use pretty_assertions::assert_eq;

use super::*;

// The daemon budgets are read once with every other setting, so a malformed one refuses at load.
#[test]
fn the_daemon_budgets_come_from_the_environment() {
    let tuned = load(
        docker(),
        &env(&[
            ("AIR_VM_DAEMON_PORT", "9000"),
            ("AIR_VM_DAEMON_BOOT_TIMEOUT", "60"),
            ("AIR_VM_DAEMON_HEALTH_TIMEOUT", "240"),
            ("AIR_VM_DAEMON_EXECUTION_TIMEOUT", "900"),
            ("AIR_VM_DAEMON_PROGRESS_TIMEOUT", "30"),
        ]),
    );
    assert_eq!(
        tuned.daemon,
        DaemonBudgets {
            port: 9_000,
            boot: Duration::from_mins(1),
            health: Duration::from_secs(240),
            active_execution: Duration::from_mins(15),
            progress_gap: Duration::from_secs(30),
        }
    );
}

// Presentation is lenient: only `off` turns the viewer or the dashboard off, and an unknown theme asks the terminal.
#[test]
fn the_presentation_defaults_on_and_turns_off_by_name() {
    assert_eq!(Presentation::load(&env(&[])), Presentation::default());
    assert_eq!(
        Presentation::default(),
        Presentation {
            viewer: true,
            dashboard: true,
            theme: None
        }
    );
    let off = Presentation::load(&env(&[
        (VIEWER_OFF_VARIABLE, "off"),
        (DASHBOARD_OFF_VARIABLE, "off"),
        (THEME_VARIABLE, "dark"),
    ]));
    assert_eq!(
        off,
        Presentation {
            viewer: false,
            dashboard: false,
            theme: Some(Theme::Dark)
        }
    );
    let other = Presentation::load(&env(&[(VIEWER_OFF_VARIABLE, "no"), (THEME_VARIABLE, "solarized")]));
    assert!(other.viewer && other.theme.is_none(), "{other:?}");
    assert_eq!(Presentation::load(&env(&[(THEME_VARIABLE, "light")])).theme, Some(Theme::Light));
}

// The pins come from the image pipeline's own `versions.env`, embedded at compile time. This reads the same file
// at run time, so an `include_str!` path that points anywhere else fails here. It also checks every name the crate
// reads: `GOLDEN_VM`, `NODE_MAJOR` and `DOCKER_BASE_IMAGE`.
#[test]
fn the_pins_are_the_image_pipelines_own() {
    let path = avl_testkit::repo_path("tools/vm/provision/versions.env");
    let on_disk = std::fs::read_to_string(&path).unwrap_or_else(|error| panic!("cannot read {}: {error}", path.display()));
    assert_eq!(on_disk, pins::VERSIONS_ENV, "the embedded versions.env is another file");

    let parsed = pins::parse(&on_disk).expect("versions.env parses");
    assert!(!parsed.contains_key("LINUX_BASE_REFERENCE"), "the Tart Linux base is retired");
    assert!(!parsed.keys().any(|name| name.starts_with("LIMA_")), "the Lima engine is retired");
    assert_ne!(pins::tart_golden_vm(), "");
    assert!(pins::guest_node_major() > 0);
    // A Docker Hub reference, pinned by digest.
    let docker_base = pins::docker_base_image();
    assert!(
        docker_base.starts_with("ubuntu:") && docker_base.contains("@sha256:"),
        "{docker_base}"
    );
}

#[test]
fn an_unexpanded_reference_in_the_pins_is_refused() {
    pins::parse("A=${B}\nB=1\n").unwrap_err();
    let parsed = pins::parse("# comment\nB=1\nA=x${B}y\n").expect("parses");
    assert_eq!(parsed["A"], "x1y");
}

#[test]
fn the_macos_defaults_differ_only_where_they_should() {
    let config = load(tart_macos(), &env(&[]));
    assert_eq!((config.vm_home.as_str(), config.vm_uid.as_str()), ("/Users/admin", "501"));
    assert_eq!(
        config.vm_node,
        format!("/opt/homebrew/opt/node@{}/bin/node", pins::guest_node_major())
    );
    assert_eq!((config.vm_memory_mib, config.vm_root_disk_gb), (32_768, 120));
    assert_eq!(
        (config.guest.share_mount, config.guest.link_flags),
        ("/Volumes/AirVmShares", "-sfh")
    );
    assert_eq!(config.workers, ["air-macos-1", "air-macos-2"]);
    assert_eq!(config.golden_vm, pins::tart_golden_vm());

    // Parallels differs again, and only in the two places it was set up differently.
    let parallels = load(parallels(), &env(&[]));
    assert_eq!(
        (parallels.vm_user.as_str(), parallels.vm_node.as_str()),
        ("test", "/opt/homebrew/bin/node")
    );
    assert_eq!(parallels.workers, ["macOS"]);
}

// A Docker worker runs the Node of its image. An operator's `AIR_VM_NODE` still wins.
#[test]
fn the_linux_node_is_the_images_unless_it_is_overridden() {
    assert_eq!(load(docker(), &env(&[])).vm_node, "/usr/local/bin/node");
    let overridden = load(docker(), &env(&[("AIR_VM_NODE", "/usr/bin/node")]));
    assert_eq!(overridden.vm_node, "/usr/bin/node");
}

// A run secret stays off the persistent data volume: a Linux guest keeps it on tmpfs. A macOS guest has none, so its
// directory follows the run scratch. Nothing overrides it: `AIR_VM_RUN_SECRETS` may only repeat the derived path.
#[test]
fn a_linux_guest_keeps_run_secrets_on_tmpfs() {
    assert_eq!(load(docker(), &env(&[])).vm_run_secrets, "/dev/shm/air-run-secrets");
    let macos = load(tart_macos(), &env(&[]));
    assert_eq!(macos.vm_run_secrets, format!("{}/run-secrets", macos.vm_tmp));
    let moved_tmp = load(tart_macos(), &env(&[("AIR_VM_TMP", "/Volumes/scratch/tmp")]));
    assert_eq!(moved_tmp.vm_run_secrets, "/Volumes/scratch/tmp/run-secrets");
    let repeated = load(docker(), &env(&[("AIR_VM_RUN_SECRETS", "/dev/shm/air-run-secrets")]));
    assert_eq!(repeated.vm_run_secrets, "/dev/shm/air-run-secrets");
    // A lease release removes the directory whole, so every other path is refused, the guest's root among them.
    for refused in ["/run/air-secrets", "/", "//", "air-secrets", "/dev/shm/air-run-secrets/"] {
        let refusal = refuse(docker(), &env(&[("AIR_VM_RUN_SECRETS", refused)]));
        assert_eq!(refusal.code, "invalid_environment", "{refused}");
        assert!(refusal.message.contains("AIR_VM_RUN_SECRETS"), "{}", refusal.message);
    }
}

// What `rm -rf` may be handed: the derived directory of the guest, and nothing a hand-built `Config` put in its place.
#[test]
fn only_the_derived_run_secrets_directory_is_removable() {
    let linux = load(docker(), &env(&[]));
    assert_eq!(linux.removable_run_secrets_dir().unwrap(), "/dev/shm/air-run-secrets");
    let macos = load(tart_macos(), &env(&[]));
    assert_eq!(macos.removable_run_secrets_dir().unwrap(), format!("{}/run-secrets", macos.vm_tmp));
    let refused = |config: &Config| {
        let refusal = config.removable_run_secrets_dir().unwrap_err();
        assert_eq!(refusal.code, "internal_error", "{}", refusal.message);
        assert!(refusal.message.contains("not removed"), "{}", refusal.message);
    };
    for directory in ["/", "/home/admin", "/dev/shm", "/dev/shm/air-run-secrets/..", "relative"] {
        refused(&Config {
            vm_run_secrets: directory.to_owned(),
            ..linux.clone()
        });
    }
    // The macOS form on a Linux guest is not the Linux one, and a macOS scratch that is relative or climbs out is not
    // the controller's either.
    refused(&Config {
        vm_run_secrets: format!("{}/run-secrets", linux.vm_tmp),
        ..linux
    });
    for vm_tmp in ["/Users/admin/..", "tmp"] {
        refused(&Config {
            vm_tmp: vm_tmp.to_owned(),
            vm_run_secrets: format!("{vm_tmp}/run-secrets"),
            ..macos.clone()
        });
    }
}

#[test]
fn an_empty_variable_is_unset() {
    let config = load(
        docker(),
        &env(&[
            ("AIR_VM_DATA", ""),
            ("AIR_VM_NETWORK", ""),
            ("AIR_VM_CPU", ""),
            ("AIR_VM_SUSPENDABLE", ""),
            ("AIR_VM_WORKERS", ""),
        ]),
    );
    assert_eq!(config.vm_data, "/home/admin/WorkerData");
    assert_eq!((config.vm_network.as_str(), config.vm_cpu, config.vm_suspendable), ("nat", 8, true));
    assert_eq!(config.workers.len(), 2);
}

// Bridged mode carries a second setting; an interface with no mode is carried and unused rather than refused.
#[test]
fn bridged_networking_carries_its_interface() {
    let config = load(
        tart_macos(),
        &env(&[("AIR_VM_NETWORK", "bridged"), ("AIR_VM_BRIDGED_INTERFACE", "en0")]),
    );
    assert_eq!(
        (config.vm_network.as_str(), config.vm_bridged_interface.as_deref()),
        ("bridged", Some("en0"))
    );
    let unused = load(tart_macos(), &env(&[("AIR_VM_BRIDGED_INTERFACE", "en0")]));
    assert_eq!(
        (unused.vm_network.as_str(), unused.vm_bridged_interface.as_deref()),
        ("nat", Some("en0"))
    );
}
