use pretty_assertions::assert_eq;

use super::*;

/// What the one `exec` of the access prints: the public host key file, then the private key file of the client.
const KEY_FILES: &str = "ssh-ed25519 AAAAhost root@air-docker-1-remote\n-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaA==\n-----END \
                         OPENSSH PRIVATE KEY-----\n";

/// The image has a repository of its own beside the repository of the worker image. Its tag is a digest of its
/// Dockerfile, its entrypoint and the base pin, so a change of one of them is another image.
#[test]
fn the_image_tag_is_a_digest_of_the_dockerfile_the_entrypoint_and_the_base_pin() {
    let tag = image_tag("air-ui-worker", "ubuntu@sha256:1");
    assert_eq!(tag, tag_for("air-ui-worker-remote", DOCKERFILE, ENTRYPOINT, "ubuntu@sha256:1", &[]));
    assert_ne!(tag, tag_for("air-ui-worker-remote", DOCKERFILE, "", "ubuntu@sha256:1", &[]));
    assert_ne!(tag, image_tag("air-ui-worker", "ubuntu@sha256:2"));
    assert_eq!(
        BUILD_CONTEXT.map(|(name, text)| (name, text.len())),
        [("Dockerfile", DOCKERFILE.len()), ("air-remote", ENTRYPOINT.len())]
    );
    assert_eq!(
        build_arguments("air-ui-worker-remote:0123456789ab", "ubuntu@sha256:1"),
        [
            "--build-arg",
            "AIR_BASE_IMAGE=ubuntu@sha256:1",
            "--build-arg",
            "AIR_IMAGE_REVISION=0123456789ab"
        ]
    );
}

/// The Dockerfile reads the two build arguments that a build passes, makes the account of the access, keeps no host
/// key of the SSH server in the image, accepts a key only, and starts the entrypoint alone.
#[test]
fn the_dockerfile_reads_the_build_arguments_and_makes_the_account() {
    for needle in [
        "ARG AIR_BASE_IMAGE",
        "ARG AIR_IMAGE_REVISION",
        "LABEL org.opencontainers.image.revision=${AIR_IMAGE_REVISION}",
        "openssh-server",
        "rm -f /etc/ssh/ssh_host_*_key /etc/ssh/ssh_host_*_key.pub",
        "useradd --uid 1000 --create-home --shell /bin/bash agent",
        // The key of the client is the one way in.
        "PasswordAuthentication no\\nKbdInteractiveAuthentication no\\nPermitRootLogin no",
        "COPY --chmod=0755 air-remote /usr/local/sbin/air-remote",
        "ENTRYPOINT [\"/usr/local/sbin/air-remote\"]",
    ] {
        assert!(DOCKERFILE.contains(needle), "remote.Dockerfile lacks {needle:?}");
    }
    assert_eq!(USER, "agent");
}

/// The entrypoint makes the keys in the files that the access reads, accepts the client key for the account of the
/// access, makes the copy of the host key last, and then runs the SSH server.
#[test]
fn the_entrypoint_makes_the_keys_that_the_access_reads() {
    let directory = HOST_KEY.rsplit_once('/').unwrap().0;
    assert_eq!(CLIENT_KEY.rsplit_once('/').unwrap().0, directory);
    let lines = [
        format!("keys={directory}"),
        "ssh-keygen -A".to_owned(),
        "ssh-keygen -q -t ed25519 -N '' -C air-remote-client -f \"$keys/client_key\"".to_owned(),
        format!("install -m 600 -o {USER} -g {USER} \"$keys/client_key.pub\" /home/{USER}/.ssh/authorized_keys"),
        "mv \"$keys/host_key.pub.new\" \"$keys/host_key.pub\"".to_owned(),
        "exec /usr/sbin/sshd -D -e".to_owned(),
    ];
    let mut rest = ENTRYPOINT;
    for line in &lines {
        let (_, after) = rest
            .split_once(line.as_str())
            .unwrap_or_else(|| panic!("air-remote lacks {line:?} after the lines before it"));
        rest = after;
    }
    assert!(HOST_KEY.ends_with("/host_key.pub") && CLIENT_KEY.ends_with("/client_key"));
}

/// The remote container shares nothing with the machine of the IDE: its create names no share, no volume and no
/// port. One `exec` reads both key files.
#[test]
fn the_create_names_the_container_and_the_image_alone_and_one_exec_reads_the_keys() {
    assert_eq!(
        create_arguments("air-docker-1-remote", "air-ui-worker-remote:0123456789ab"),
        [
            "create",
            "--name",
            "air-docker-1-remote",
            "--hostname",
            "air-docker-1-remote",
            "--init",
            "air-ui-worker-remote:0123456789ab"
        ]
    );
    assert_eq!(
        keys_arguments("air-docker-1-remote"),
        [
            "exec",
            "air-docker-1-remote",
            "/bin/cat",
            "/etc/air-remote/host_key.pub",
            "/etc/air-remote/client_key"
        ]
    );
}

#[test]
fn the_address_is_the_first_one_that_the_engine_names() {
    assert_eq!(first_address("172.17.0.3 \n"), Some("172.17.0.3".parse().unwrap()));
    assert_eq!(first_address(" 10.0.0.7 172.17.0.3 "), Some("10.0.0.7".parse().unwrap()));
    assert_eq!(first_address("\n"), None);
    assert_eq!(first_address("running/0"), None);
}

#[test]
fn the_host_key_is_the_type_and_the_key_without_the_comment() {
    assert_eq!(
        host_key_of("ssh-ed25519 AAAAC3Nza root@buildkitsandbox\n").as_deref(),
        Some("ssh-ed25519 AAAAC3Nza")
    );
    assert_eq!(host_key_of("ssh-ed25519\n"), None);
    assert_eq!(host_key_of(""), None);
}

/// The text of the two key files is a host key line and a private key file. A text without the private key, such as
/// the read of a container that made only its host key, holds no keys.
#[test]
fn the_keys_are_the_host_key_line_and_the_private_key_file() {
    let (host_key, client_key) = keys_of(KEY_FILES).unwrap();
    assert_eq!(host_key, "ssh-ed25519 AAAAhost");
    assert!(client_key.starts_with("-----BEGIN OPENSSH PRIVATE KEY-----\n") && client_key.ends_with("KEY-----\n"));
    assert_eq!(keys_of("ssh-ed25519 AAAAhost root@x\n"), None);
    assert_eq!(keys_of("ssh-ed25519\n-----BEGIN OPENSSH PRIVATE KEY-----\n"), None);
    assert_eq!(keys_of(""), None);
}

/// The access names the account of the image, the address, the name of the container as the host name, and both
/// keys.
#[test]
fn the_access_is_the_account_the_address_and_the_keys() {
    let access = access("air-docker-1-remote", "172.17.0.3".parse().unwrap(), keys_of(KEY_FILES).unwrap());
    assert_eq!(
        (
            access.user.as_str(),
            access.host.as_str(),
            access.host_name.as_str(),
            access.host_key.as_str()
        ),
        ("agent", "172.17.0.3", "air-docker-1-remote", "ssh-ed25519 AAAAhost")
    );
    assert!(access.client_key.starts_with("-----BEGIN OPENSSH PRIVATE KEY-----\n"));
}
