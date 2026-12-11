//! The Docker backend: its defaults, its pool, its registry, its image mirror and its guest.

use pretty_assertions::assert_eq;

use super::*;

// --- the Docker pool -----------------------------------------------------------------------------------------

/// A Docker worker has the Linux guest's account and paths, and a pool of two containers, as a Tart pool has two
/// workers, unless the operator asks for another size.
#[test]
fn the_docker_defaults_are_the_linux_guests_with_two_slots() {
    let config = load(docker(), &env(&[]));
    assert_eq!((config.backend, config.guest_os), (Backend::Docker, GuestOs::Linux));
    assert_eq!(config.workers, ["air-docker-1", "air-docker-2"]);
    assert_eq!(
        (
            config.vm_user.as_str(),
            config.vm_uid.as_str(),
            config.vm_home.as_str(),
            config.vm_data.as_str(),
        ),
        ("admin", "1000", "/home/admin", "/home/admin/WorkerData")
    );
    assert_eq!(config.guest.share_mount, "/mnt/AirVmShares");
    // A macOS host resolves the pinned CLI; another host runs `docker` on `PATH`.
    assert_eq!(config.docker, (POOL_HOST != HostOs::Macos).then(|| PathBuf::from("docker")));
    assert_eq!(config.docker_image, "air-ui-worker");
    assert_eq!(config.docker_base_image, pins::docker_base_image());
    // The image is pulled from the JetBrains registry by default, and never pushed by default.
    assert_eq!(
        config.docker_registry.as_deref(),
        Some("registry.jetbrains.team/p/ij/containers-public")
    );
    assert!(!config.docker_push);
    // A container has no disk that the controller sizes.
    assert_eq!(config.vm_root_disk_gb, 0);
    assert_eq!(config.vm_screen, None);
    // A slot of its own directory, so a container cannot share state with a Tart slot of the same name.
    assert_eq!(config.worker_key("air-docker-1"), "docker-air-docker-1");
    let root = config.runtime_root.clone();
    assert_eq!(
        config.docker_create_record_path("air-docker-1"),
        root.join("workers/docker-air-docker-1/docker-create.json")
    );
    assert_eq!(config.docker_build_log_path(), root.join("docker-build.log"));
    assert_eq!(config.docker_pull_log_path(), root.join("docker-pull.log"));
    assert_eq!(config.docker_push_log_path(), root.join("docker-push.log"));
    assert_eq!(config.docker_image_record_path(), root.join("docker-image.json"));
    // The Tart pool keeps its own defaults.
    assert_eq!(load(tart_macos(), &env(&[])).workers, ["air-macos-1", "air-macos-2"]);
}

#[test]
fn a_docker_pool_reads_its_own_settings_and_bounds() {
    let config = load(
        docker(),
        &env(&[
            ("DOCKER_BIN", "/opt/orbstack/bin/docker"),
            ("AIR_VM_DOCKER_IMAGE", "registry.example/air/ui-worker"),
            ("AIR_VM_MAX_WORKERS", "3"),
            ("AIR_VM_SCREEN", "2560x1440x24"),
        ]),
    );
    assert_eq!(config.docker.as_deref(), Some(Path::new("/opt/orbstack/bin/docker")));
    assert_eq!(config.docker_engine, DockerEngine::Host);
    assert_eq!(config.docker_image, "registry.example/air/ui-worker");
    assert_eq!(config.workers, ["air-docker-1", "air-docker-2", "air-docker-3"]);
    assert_eq!(config.vm_screen.as_deref(), Some("2560x1440x24"));

    let refusal = refuse(docker(), &env(&[("AIR_VM_MAX_WORKERS", "17")]));
    assert_eq!(refusal.code, "invalid_environment");
    // A tag or a capital is refused: the controller appends the tag, and Docker refuses capitals.
    for image in ["air-ui-worker:latest", "Air-UI", "air//worker", "/air"] {
        let refusal = refuse(docker(), &env(&[("AIR_VM_DOCKER_IMAGE", image)]));
        assert_eq!(refusal.code, "invalid_environment", "{image}");
    }
    // The screen grammar of `air-display`: three digit groups joined by `x`.
    for screen in [
        "1920x1080",
        "1920x1080x24x1",
        "x1080x24",
        "1920xx24",
        "1920x1080x",
        "1920X1080X24",
        "wide",
    ] {
        let refusal = refuse(docker(), &env(&[("AIR_VM_SCREEN", screen)]));
        assert_eq!(refusal.code, "invalid_environment", "{screen}");
        assert!(refusal.message.contains("AIR_VM_SCREEN"), "{}", refusal.message);
    }
    assert_eq!(config.docker_image_lock_path(), config.runtime_root.join("docker-image.lock"));
}

/// The registry is a path the controller prefixes to the image repository, so it takes a host with an optional
/// port and path components, and `off` turns the pull off. An empty value is unset, which is the default, so
/// `off` is the one spelling that disables it. A push with the registry off has nowhere to go.
#[test]
fn the_docker_registry_is_a_registry_path_or_off() {
    for (value, want) in [
        ("registry.example", Some("registry.example")),
        ("localhost:5000", Some("localhost:5000")),
        ("localhost:5000/air", Some("localhost:5000/air")),
        (
            "registry.example/p/ij/containers-public",
            Some("registry.example/p/ij/containers-public"),
        ),
        ("off", None),
        ("", Some("registry.jetbrains.team/p/ij/containers-public")),
    ] {
        let config = load(docker(), &env(&[("AIR_VM_DOCKER_REGISTRY", value)]));
        assert_eq!(config.docker_registry.as_deref(), want, "{value:?}");
    }
    for value in [
        "Registry.Example",
        "registry.example/",
        "/air",
        "registry.example//air",
        "registry.example:port",
        "registry.example:",
        "registry.example/air:latest",
    ] {
        let refusal = refuse(docker(), &env(&[("AIR_VM_DOCKER_REGISTRY", value)]));
        assert_eq!(refusal.code, "invalid_environment", "{value}");
        assert!(refusal.message.contains("AIR_VM_DOCKER_REGISTRY"), "{}", refusal.message);
    }
    let config = load(docker(), &env(&[("AIR_VM_DOCKER_PUSH", "1")]));
    assert!(config.docker_push);
    let refusal = refuse(docker(), &env(&[("AIR_VM_DOCKER_PUSH", "yes"), ("AIR_VM_DOCKER_REGISTRY", "off")]));
    assert_eq!(refusal.code, "invalid_environment");
    assert!(refusal.message.contains("AIR_VM_DOCKER_PUSH"), "{}", refusal.message);
    let refusal = refuse(docker(), &env(&[("AIR_VM_DOCKER_PUSH", "maybe")]));
    assert_eq!(refusal.code, "invalid_environment");
}

/// The file mirror is an http or https URL the controller appends a path to, and `off` turns the mirror pull off. On
/// the Apple `container` engine a push goes to the mirror, so it needs the mirror and not the registry. The token is
/// read, and its `Debug` hides the value.
#[test]
fn the_image_mirror_is_a_url_or_off() {
    let config = load(docker(), &env(&[]));
    assert_eq!(config.image_mirror.as_deref(), Some(IMAGE_MIRROR_DEFAULT));
    assert_eq!(config.image_mirror_token, None);
    assert_eq!(config.host_curl, "curl");
    for (value, want) in [
        ("https://mirror.example/files", Some("https://mirror.example/files")),
        ("http://localhost:8080", Some("http://localhost:8080")),
        ("off", None),
    ] {
        let config = load(docker(), &env(&[("AIR_VM_IMAGE_MIRROR", value)]));
        assert_eq!(config.image_mirror.as_deref(), want, "{value:?}");
    }
    for value in [
        "mirror.example/files",
        "https://",
        "https://mirror.example/",
        "https:///files",
        "https://a b",
        "ftp://x",
    ] {
        let refusal = refuse(docker(), &env(&[("AIR_VM_IMAGE_MIRROR", value)]));
        assert_eq!(refusal.code, "invalid_environment", "{value}");
        assert!(refusal.message.contains("AIR_VM_IMAGE_MIRROR"), "{}", refusal.message);
    }

    let apple = |pairs: &[(&str, &str)]| {
        let mut all = vec![("AIR_VM_DOCKER_PUSH", "1")];
        all.extend_from_slice(pairs);
        env(&all)
    };
    let config = load_on_release(HostOs::Macos, MACOS_26, docker(), &apple(&[("AIR_VM_DOCKER_REGISTRY", "off")]));
    assert!(config.runs_container_engine() && config.docker_push);
    let refusal = refuse_on_release(HostOs::Macos, MACOS_26, docker(), &apple(&[("AIR_VM_IMAGE_MIRROR", "off")]));
    assert_eq!(refusal.code, "invalid_environment");
    assert!(refusal.message.contains("AIR_VM_IMAGE_MIRROR=off"), "{}", refusal.message);
    // The other engines keep the registry rule.
    let refusal = refuse_on(
        HostOs::Macos,
        docker(),
        &env(&[("AIR_VM_DOCKER_PUSH", "1"), ("AIR_VM_DOCKER_REGISTRY", "off")]),
    );
    assert!(refusal.message.contains("AIR_VM_DOCKER_REGISTRY=off"), "{}", refusal.message);

    let config = load(
        docker(),
        &env(&[("AIR_VM_IMAGE_MIRROR_TOKEN", "secret-token"), ("AIR_VM_HOST_CURL", "/usr/bin/curl")]),
    );
    assert_eq!(config.image_mirror_token.as_ref().map(Secret::expose), Some("secret-token"));
    assert_eq!(config.host_curl, "/usr/bin/curl");
    let printed = format!("{config:?}");
    assert!(!printed.contains("secret-token") && printed.contains("Secret(..)"), "{printed}");
}

/// A container shares the kernel of the engine's Linux VM, so there is no macOS guest to put in it. Refused here,
/// once, like the Parallels Linux pairing, for the Docker container and for the testing-ui container alike.
#[test]
fn a_docker_backend_with_a_macos_guest_is_refused() {
    for backend in [Backend::Docker, Backend::ContainerLinux] {
        let refusal = refuse(
            Selection {
                backend,
                guest_os: GuestOs::Macos,
            },
            &env(&[]),
        );
        assert_eq!(
            (refusal.code.as_ref(), refusal.exit),
            ("unsupported_backend_operation", Exit::USAGE),
            "{backend}"
        );
        assert!(refusal.message.contains("--backend tart"), "{backend}: {}", refusal.message);
    }
    assert!(
        refuse(
            Selection {
                backend: Backend::ContainerLinux,
                guest_os: GuestOs::Macos,
            },
            &env(&[]),
        )
        .message
        .starts_with("a container-linux worker is a Linux container;")
    );
}
