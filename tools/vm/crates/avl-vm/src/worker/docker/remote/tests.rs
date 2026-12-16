//! The remote container of a Docker worker, over the fake `docker`. The fake holds one container, so each test here
//! drives the remote container alone.

use avl_base::SCHEMA_VERSION;
use avl_testkit::tartfake::Answer;
use pretty_assertions::assert_eq;

use super::*;
use crate::worker::docker::{DOCKERFILE, image_tag_for};
use crate::worker::testing::{Fixture, ctx, docker};

const WORKER: &str = "air-docker-1";
const REMOTE: &str = "air-docker-1-remote";

/// What the one `docker exec` of the access prints: the public host key file, then the private key file of the
/// client.
const KEY_FILES: &str = "ssh-ed25519 AAAAhost root@air-docker-1-remote\n-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaA==\n-----END \
                         OPENSSH PRIVATE KEY-----\n";

fn count(fixture: &Fixture, verb: &str) -> usize {
    fixture.fake.calls().into_iter().filter(|call| call.starts_with(verb)).count()
}

fn calls_about_the_remote(fixture: &Fixture) -> Vec<String> {
    fixture.fake.calls().into_iter().filter(|call| call.contains(REMOTE)).collect()
}

/// The remote image has a repository and a digest of its own: the digest covers its Dockerfile, its entrypoint and the
/// base pin, and a change of the worker image leaves it.
#[test]
fn the_remote_image_tag_is_a_digest_of_its_dockerfile_its_entrypoint_and_the_base_pin() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    let tag = backend.remote_image_tag();
    assert_eq!(
        tag,
        image_tag_for(
            "air-ui-worker-remote",
            REMOTE_DOCKERFILE,
            REMOTE_ENTRYPOINT,
            &fixture.settings.docker_base_image,
            &[]
        )
    );
    let without_entrypoint = image_tag_for(
        "air-ui-worker-remote",
        REMOTE_DOCKERFILE,
        "",
        &fixture.settings.docker_base_image,
        &[],
    );
    assert_ne!(tag, without_entrypoint, "a change of the entrypoint keeps the tag");
    assert_ne!(tag.rsplit(':').next(), backend.image_tag().rsplit(':').next());
    assert_ne!(REMOTE_DOCKERFILE, DOCKERFILE);
}

/// The Dockerfile reads the two build arguments that the build passes, makes the account that the controller names,
/// keeps no host key of the SSH server in the image, and starts the entrypoint alone.
#[test]
fn the_remote_dockerfile_reads_the_build_arguments_and_makes_the_account() {
    for needle in [
        "ARG AIR_BASE_IMAGE",
        "ARG AIR_IMAGE_REVISION",
        "openssh-server",
        "rm -f /etc/ssh/ssh_host_*_key /etc/ssh/ssh_host_*_key.pub",
        "useradd --uid 1000 --create-home --shell /bin/bash agent",
        // The key of the client is the one way in.
        "PasswordAuthentication no\\nKbdInteractiveAuthentication no\\nPermitRootLogin no",
        "COPY --chmod=0755 air-remote /usr/local/sbin/air-remote",
        "ENTRYPOINT [\"/usr/local/sbin/air-remote\"]",
    ] {
        assert!(REMOTE_DOCKERFILE.contains(needle), "remote.Dockerfile lacks {needle:?}");
    }
    assert_eq!(REMOTE_USER, "agent");
}

/// The entrypoint makes the keys in the files that the controller reads, accepts the client key for the account that
/// the controller names, makes the copy of the host key last, and then runs the SSH server.
#[test]
fn the_entrypoint_makes_the_keys_that_the_controller_reads() {
    let directory = HOST_KEY.rsplit_once('/').unwrap().0;
    assert_eq!(CLIENT_KEY.rsplit_once('/').unwrap().0, directory);
    let lines = [
        format!("keys={directory}"),
        "ssh-keygen -A".to_owned(),
        "ssh-keygen -q -t ed25519 -N '' -C air-remote-client -f \"$keys/client_key\"".to_owned(),
        format!("install -m 600 -o {REMOTE_USER} -g {REMOTE_USER} \"$keys/client_key.pub\" /home/{REMOTE_USER}/.ssh/authorized_keys"),
        "mv \"$keys/host_key.pub.new\" \"$keys/host_key.pub\"".to_owned(),
        "exec /usr/sbin/sshd -D -e".to_owned(),
    ];
    let mut rest = REMOTE_ENTRYPOINT;
    for line in &lines {
        let (_, after) = rest
            .split_once(line.as_str())
            .unwrap_or_else(|| panic!("air-remote lacks {line:?} after the lines before it"));
        rest = after;
    }
    assert!(HOST_KEY.ends_with("/host_key.pub") && CLIENT_KEY.ends_with("/client_key"));
}

/// The remote container shares nothing with its worker: its create names no share, no volume and no port.
#[test]
fn the_remote_create_argv_declares_the_name_and_the_image_alone() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    assert_eq!(
        backend.remote_create_argv(WORKER),
        [
            backend.program(),
            "create".to_owned(),
            "--name".to_owned(),
            REMOTE.to_owned(),
            "--hostname".to_owned(),
            REMOTE.to_owned(),
            "--init".to_owned(),
            backend.remote_image_tag(),
        ]
    );
}

/// The first `ensure_remote_image` builds from a context that holds the Dockerfile and the entrypoint, and pulls
/// nothing. The next one finds the image and builds nothing.
#[tokio::test]
async fn the_remote_image_is_built_once_and_never_pulled() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    let tag = backend.ensure_remote_image(&ctx()).await.unwrap();
    assert_eq!(tag, backend.remote_image_tag());
    assert_eq!(count(&fixture, "build "), 1);
    assert!(
        fixture
            .fake
            .saw_call_containing(&format!("build --tag {tag} --build-arg AIR_BASE_IMAGE="))
    );
    let context = fixture
        .settings
        .runtime_root
        .join("docker-context")
        .join(tag.rsplit(':').next().unwrap());
    assert_eq!(std::fs::read_to_string(context.join("Dockerfile")).unwrap(), REMOTE_DOCKERFILE);
    assert_eq!(std::fs::read_to_string(context.join("air-remote")).unwrap(), REMOTE_ENTRYPOINT);
    assert_eq!(std::fs::read_dir(&context).unwrap().count(), 2);
    assert!(fixture.settings.docker_remote_build_log_path().exists());

    assert_eq!(backend.ensure_remote_image(&ctx()).await.unwrap(), tag);
    assert_eq!(count(&fixture, "build "), 1, "a present image is built again");
    assert_eq!(count(&fixture, "pull "), 0, "{:#?}", fixture.fake.calls());
}

/// A worker without a remote container: the remote container is created, recorded and started. The next call keeps
/// the running container and asks the engine for its state and its id alone.
#[tokio::test]
async fn the_remote_container_is_created_recorded_and_started_once() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    let record = backend.read_remote_record(WORKER).unwrap();
    assert_eq!(
        (record.schema_version, record.worker.as_str(), &record.argv),
        (SCHEMA_VERSION, REMOTE, &backend.remote_create_argv(WORKER))
    );
    assert!(
        fixture
            .fake
            .saw_call_containing(&format!("create --name {REMOTE} --hostname {REMOTE} --init"))
    );
    assert!(fixture.fake.saw_call_containing(&format!("start {REMOTE}")));

    let before = fixture.fake.calls().len();
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    let later: Vec<String> = fixture.fake.calls().split_off(before);
    assert!(later.iter().all(|call| call.starts_with("inspect ")), "{later:#?}");
    assert_eq!(backend.read_remote_record(WORKER).unwrap(), record);
}

/// A remote container that this controller did not record is made again: no record vouches for its image.
#[tokio::test]
async fn a_remote_container_without_a_current_record_is_made_again() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    std::fs::remove_file(fixture.settings.docker_remote_record_path(WORKER)).unwrap();
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    assert!(fixture.fake.saw_call_containing(&format!("rm --force {REMOTE}")));
    let creates = fixture.fake.calls().into_iter().filter(|call| call.starts_with("create ")).count();
    assert_eq!(creates, 2);
    assert!(backend.read_remote_record(WORKER).is_some());
}

/// A stop and a removal of the remote container act only when the worker has one, so a worker that never ran with
/// `--remote-project` costs no engine call.
#[tokio::test]
async fn a_worker_without_a_remote_container_costs_no_engine_call() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend.stop_remote(&ctx(), WORKER).await.unwrap();
    backend.remove_remote(&ctx(), WORKER).await.unwrap();
    assert_eq!(fixture.fake.calls(), Vec::<String>::new());
}

/// The remote container stops and goes with its worker: a running one is stopped, and a removal takes the container
/// and its record.
#[tokio::test]
async fn the_remote_container_stops_and_goes_with_its_record() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    backend.stop_remote(&ctx(), WORKER).await.unwrap();
    assert!(fixture.fake.saw_call_containing(&format!("stop --time 10 {REMOTE}")));
    backend.remove_remote(&ctx(), WORKER).await.unwrap();
    assert!(fixture.fake.saw_call_containing(&format!("rm --force {REMOTE}")));
    assert!(!fixture.settings.docker_remote_record_path(WORKER).exists());
    let before = calls_about_the_remote(&fixture).len();
    backend.remove_remote(&ctx(), WORKER).await.unwrap();
    assert_eq!(calls_about_the_remote(&fixture).len(), before);
}

/// The access names the account, the address that the engine gave the container, and the two keys that the
/// container made. One `docker exec` reads both key files, and no call writes into the container.
#[tokio::test]
async fn the_access_is_the_address_and_the_keys_that_the_container_made() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    fixture.fake.forget_calls();
    fixture.fake.answer(Answer::ExecStdout, KEY_FILES);
    fixture.fake.answer(Answer::ContainerAddress, "172.17.0.3 \n");
    let access = backend.remote_access(&ctx(), WORKER).await.unwrap();
    assert_eq!(
        access,
        RemoteAccess {
            user: "agent".to_owned(),
            host: "172.17.0.3".to_owned(),
            host_name: REMOTE.to_owned(),
            host_key: "ssh-ed25519 AAAAhost".to_owned(),
            client_key: "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaA==\n-----END OPENSSH PRIVATE KEY-----\n".to_owned(),
        }
    );
    let calls = fixture.fake.calls();
    assert_eq!(
        calls.first().map(String::as_str),
        Some("exec air-docker-1-remote /bin/cat /etc/air-remote/host_key.pub /etc/air-remote/client_key"),
        "{calls:#?}"
    );
    assert_eq!(count(&fixture, "exec "), 1, "{calls:#?}");
}

/// A remote container whose entrypoint made no keys is refused after the budget, and the refusal names the log of the
/// container. A read that the engine fails counts as no keys too.
#[tokio::test]
async fn a_remote_container_without_keys_is_refused_with_its_log_named() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    let budget = Duration::from_millis(1);
    for (stdout, exit) in [("", "1"), ("ssh-ed25519 AAAAhost\n", "0"), (KEY_FILES, "1")] {
        fixture.fake.answer(Answer::ExecStdout, stdout);
        fixture.fake.answer(Answer::ExecExit, exit);
        let refusal = backend.remote_keys(&ctx(), WORKER, budget, budget).await.unwrap_err();
        assert_eq!(refusal.code, "remote_container_unreachable", "{stdout:?} and exit {exit}");
        assert!(refusal.message.contains(&format!("logs {REMOTE}")), "{}", refusal.message);
        assert!(!refusal.message.contains("said"), "{}", refusal.message);
    }
    // What the last read said on stderr is the cause, so the refusal carries it.
    fixture
        .fake
        .answer(Answer::ExecStderr, "cat: /etc/air-remote/client_key: No such file or directory\n");
    let refusal = backend.remote_keys(&ctx(), WORKER, budget, budget).await.unwrap_err();
    assert!(
        refusal
            .message
            .contains("; the last read said: cat: /etc/air-remote/client_key: No such file or directory; `"),
        "{}",
        refusal.message
    );
}

/// A read that comes before the keys repeats, so the first start of a container needs no pause before the read.
#[tokio::test]
async fn the_read_of_the_keys_repeats_until_the_container_made_them() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend.ensure_remote_container(&ctx(), WORKER).await.unwrap();
    fixture.fake.forget_calls();
    // A container that made its host key and not yet the key of its client.
    fixture
        .fake
        .answer(Answer::ExecStdout, "ssh-ed25519 AAAAhost root@air-docker-1-remote\n");
    let poll = Duration::from_millis(20);
    let context = ctx();
    let read = backend.remote_keys(&context, WORKER, Duration::from_secs(30), poll);
    let container = async {
        // The second read starts after the first one ended, so the first one saw no keys.
        while count(&fixture, "exec ") < 2 {
            tokio::time::sleep(poll).await;
        }
        fixture.fake.answer(Answer::ExecStdout, KEY_FILES);
    };
    let (keys, ()) = tokio::join!(read, container);
    assert_eq!(keys.unwrap().0, "ssh-ed25519 AAAAhost");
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
