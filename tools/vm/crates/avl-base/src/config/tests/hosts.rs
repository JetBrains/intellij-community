//! The defaults of each host, the Windows host, the program name, the guest architecture and the retired names.

use pretty_assertions::assert_eq;

use super::*;

// A Docker worker on a Linux host, so the engine is the host engine and the defaults are the same on every host.
#[test]
fn the_linux_defaults_are_the_documented_ones() {
    let config = load_on(HostOs::Linux, docker(), &env(&[]));
    let cases = [
        ("vm user", config.vm_user.as_str(), "admin"),
        ("vm home", &config.vm_home, "/home/admin"),
        ("vm data", &config.vm_data, "/home/admin/WorkerData"),
        ("vm tmp", &config.vm_tmp, "/home/admin/WorkerData/tmp"),
        ("vm node", &config.vm_node, "/usr/local/bin/node"),
        ("vm uid", &config.vm_uid, "1000"),
        ("guest display", &config.guest_display, ":88"),
        ("share mount", config.guest.share_mount, "/mnt/AirVmShares"),
        ("link flags", config.guest.link_flags, "-sfn"),
    ];
    for (what, got, want) in cases {
        assert_eq!(got, want, "{what}");
    }
    // Host paths carry the host's own separator, so they are built rather than written out.
    assert_eq!(config.tart_home, Path::new("/Users/air").join(".tart"));
    assert_eq!(config.runtime_root, HostOs::Linux.runtime_root(Path::new("/Users/air"), &env(&[])));
    assert_eq!(config.image_root, Path::new(WORKSPACE).join("provision"));
    assert_eq!(config.vm_root_disk_gb, 0);
    assert_eq!(config.workers, ["air-docker-1", "air-docker-2"]);
    assert_eq!(config.tart, None);
    assert_eq!(
        config.daemon,
        DaemonBudgets {
            port: 27_100,
            boot: Duration::from_mins(20),
            health: Duration::from_secs(180),
            active_execution: Duration::from_mins(30),
            progress_gap: Duration::from_secs(300),
        }
    );
}

// The runtime root keeps its on-disk name: the live pool state and the image pipeline's Packer state are under it.
// The Bazel root is the `startup:<os> --output_user_root` of community/common.bazelrc. One variable moves each.
#[test]
fn the_runtime_root_keeps_its_on_disk_name() {
    let home = Path::new("/Users/air");
    let cases = [
        (
            HostOs::Macos,
            home.join("Library/Application Support/JetBrains/macos-vm-ui-tests"),
            home.join("Library/Caches/JetBrains/MonorepoBazel"),
        ),
        (
            HostOs::Linux,
            home.join(".local/state/JetBrains/air-vm-ui-tests"),
            home.join(".cache/JetBrains/MonorepoBazel"),
        ),
        (
            HostOs::Windows,
            home.join("AppData").join("Local").join("JetBrains").join("air-vm-ui-tests"),
            PathBuf::from("C:/ProgramData/_bazel"),
        ),
    ];
    for (host, runtime_root, bazel_user_root) in cases {
        let config = load_on(host, docker(), &env(&[]));
        assert_eq!(config.runtime_root, runtime_root, "{host}");
        assert_eq!(config.configured_bazel_user_root(), bazel_user_root, "{host}");
        let moved = load_on(
            host,
            docker(),
            &env(&[("AIR_VM_RUNTIME_ROOT", "/state"), ("AIR_VM_BAZEL_USER_ROOT", "/bazel")]),
        );
        assert_eq!(moved.runtime_root, Path::new("/state"), "{host}");
        assert_eq!(moved.configured_bazel_user_root(), Path::new("/bazel"), "{host}");
    }
    // Config::load resolves the defaults of the current host.
    let current = Config::load(HostFacts::without_memory(), docker(), &env(&[]), Path::new(WORKSPACE)).unwrap();
    assert_eq!(current.runtime_root, load_on(HostOs::CURRENT, docker(), &env(&[])).runtime_root);
}

// A Windows host keeps the runtime root in its local application data, which `LOCALAPPDATA` names. The home falls
// back to `USERPROFILE` there, because only a POSIX shell sets `HOME` on Windows. A Unix host reads `HOME` only.
#[test]
fn a_windows_host_reads_its_own_home_and_application_data() {
    let windows = Environment::from_pairs([("USERPROFILE", r"C:\Users\air"), ("LOCALAPPDATA", r"D:\Local")]);
    let config = load_on(HostOs::Windows, docker(), &windows);
    assert_eq!(
        config.runtime_root,
        Path::new(r"D:\Local").join("JetBrains").join("air-vm-ui-tests")
    );
    assert_eq!(config.tart_home, Path::new(r"C:\Users\air").join(".tart"));
    // `HOME` comes first where a shell set it.
    let shell = Environment::from_pairs([("HOME", "/c/air"), ("USERPROFILE", r"C:\Users\air")]);
    assert_eq!(
        load_on(HostOs::Windows, docker(), &shell).tart_home,
        Path::new("/c/air").join(".tart")
    );

    let unset = Environment::from_pairs([("HOME", "")]);
    let refusal = refuse_on(HostOs::Windows, docker(), &unset);
    assert_eq!(refusal.code, "invalid_environment");
    assert!(
        refusal.message.starts_with("HOME and USERPROFILE are not set;"),
        "{}",
        refusal.message
    );
    let profile_only = Environment::from_pairs([("USERPROFILE", "/Users/air")]);
    for host in [HostOs::Macos, HostOs::Linux] {
        assert_eq!(
            refuse_on(host, docker(), &profile_only).message,
            "HOME is not set; the runtime root and the Tart home are built from it",
            "{host}"
        );
    }
}

// A Windows host drives the two Linux containers, Docker and container-linux. The two macOS VM backends are refused
// by name before a setting is read, and a macOS or a Linux host drives them all.
#[test]
fn a_windows_host_drives_the_two_container_backends() {
    for selection in [tart_macos(), parallels()] {
        let refusal = refuse_on(HostOs::Windows, selection, &env(&[]));
        assert_eq!(
            (refusal.code.as_ref(), refusal.exit),
            ("unsupported_host_backend", Exit::USAGE),
            "{selection}"
        );
        assert_eq!(
            refusal.message,
            format!(
                "a windows host drives the Docker and the container-linux backends, and --backend {selection} needs a \
                 macOS or a Linux host; pass --backend docker or container-linux"
            )
        );
        for host in [HostOs::Macos, HostOs::Linux] {
            assert!(host.drives(selection.backend), "{host} {selection}");
        }
    }
    assert_eq!(load_on(HostOs::Windows, docker(), &env(&[])).backend, Backend::Docker);
    assert_eq!(
        load_on(HostOs::Windows, container_linux(), &env(&[])).backend,
        Backend::ContainerLinux
    );
}

// Every host that is given no backend runs the Docker pool and loads its settings: a Mac of macOS 15, a Linux host,
// which has no Tart, and a Windows host, which drives Docker only, each on the engine of its host environment.
#[test]
fn every_host_defaults_to_docker() {
    for (host, engine) in [
        (HostOs::Macos, DockerEngine::Host),
        (HostOs::Linux, DockerEngine::Host),
        (HostOs::Windows, DockerEngine::Host),
    ] {
        let config = load_on(host, Selection::DEFAULT, &env(&[]));
        assert_eq!(
            (config.backend, config.guest_os, config.docker_engine),
            (Backend::Docker, GuestOs::Linux, engine),
            "{host}"
        );
    }
}

// Windows compares environment names without case, so an override spelled `PATH` replaces the `Path` a Windows
// process inherits. A Unix host keeps two names that differ in case apart.
#[test]
fn a_windows_host_compares_variable_names_without_case() {
    use std::cmp::Ordering;
    let windows = HostOs::Windows;
    assert_eq!(windows.compare_variables("Path", "PATH"), Ordering::Equal);
    assert_eq!(windows.compare_variables("path", "PATHEXT"), Ordering::Less);
    assert_eq!(windows.compare_variables("TEMP", "tmp"), Ordering::Less);
    for host in [HostOs::Macos, HostOs::Linux] {
        assert_eq!(host.compare_variables("Path", "PATH"), Ordering::Greater);
        assert_eq!(host.compare_variables("PATH", "PATH"), Ordering::Equal);
    }
}

// A message names a host program by the last component of its path. On Windows either slash separates the
// components and the `.exe` suffix is dropped. A Unix host keeps a backslash and a suffix, which a file name there
// can hold.
#[test]
fn a_program_is_named_by_the_last_component_of_its_path() {
    let cases = [
        (HostOs::Windows, r"C:\Program Files\Docker\docker.exe", "docker"),
        (HostOs::Windows, "C:/tools/Git.EXE", "Git"),
        (HostOs::Windows, "docker", "docker"),
        (HostOs::Windows, ".exe", ""),
        (HostOs::Windows, "exe", "exe"),
        (HostOs::Windows, r"bin\täst.exe", "täst"),
        (HostOs::Linux, "/usr/bin/docker", "docker"),
        (HostOs::Linux, r"odd\name.exe", r"odd\name.exe"),
        (HostOs::Macos, "/opt/homebrew/bin/tart", "tart"),
        (HostOs::Macos, "prlctl", "prlctl"),
    ];
    for (host, program, name) in cases {
        assert_eq!(host.program_name(program), name, "{host} {program}");
    }
}

// The guest's architecture is nothing a selection names: Tart and Parallels run Apple-silicon guests, and a Docker
// worker runs the host's own architecture, x86_64 on any x86_64 host and arm64 on any arm64 host.
#[test]
fn the_guest_architecture_follows_the_backend_and_the_host() {
    for selection in [tart_macos(), parallels()] {
        assert_eq!(load(selection, &env(&[])).guest_arch, GuestArch::Arm64, "{selection:?}");
    }
    let docker = load(docker(), &env(&[])).guest_arch;
    assert_eq!(docker, GuestArch::of(Backend::Docker));
    let x86_64_host = cfg!(target_arch = "x86_64");
    assert_eq!(docker == GuestArch::X86_64, x86_64_host);
    assert_eq!(load(container_linux(), &env(&[])).guest_arch, docker);
    assert_eq!((GuestArch::Arm64.as_str(), GuestArch::Arm64.oci_arch()), ("aarch64", "arm64"));
    assert_eq!((GuestArch::X86_64.as_str(), GuestArch::X86_64.oci_arch()), ("x86_64", "amd64"));
}

// Each setting has one name: a spelling another controller once read is not read.
#[test]
fn a_retired_name_is_not_read() {
    let config = load(
        docker(),
        &env(&[
            ("VM_DATA", "/retired"),
            ("PARALLELS_VM_DATA", "/retired"),
            ("VM_USER", "retired"),
            ("TART_RUNTIME_ROOT", "/retired"),
            ("MACOS_VM_RUNTIME_ROOT", "/retired"),
            ("TART_BOOT_TIMEOUT", "1"),
            ("VM_CPU", "1"),
        ]),
    );
    assert_eq!(config.vm_data, "/home/admin/WorkerData");
    assert_eq!(config.vm_user, "admin");
    assert_eq!(config.runtime_root, load(docker(), &env(&[])).runtime_root);
    assert_eq!((config.boot_timeout_seconds, config.vm_cpu), (180, 8));
}
