//! The remote container of a Docker worker, over the fake `docker`. The fake holds one container, so each test here
//! drives the remote container alone.

use avl_base::SCHEMA_VERSION;
use pretty_assertions::assert_eq;

use super::*;
use crate::worker::docker::{DOCKERFILE, image_tag_for};
use crate::worker::testing::{Fixture, ctx, docker};

const WORKER: &str = "air-docker-1";
const REMOTE: &str = "air-docker-1-remote";

fn calls_about_the_remote(fixture: &Fixture) -> Vec<String> {
    fixture.fake.calls().into_iter().filter(|call| call.contains(REMOTE)).collect()
}

/// The remote image has a repository and a digest of its own: the digest covers its Dockerfile and the base pin, and
/// a change of the worker image leaves it.
#[test]
fn the_remote_image_tag_is_a_digest_of_its_dockerfile_and_the_base_pin() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    let tag = backend.remote_image_tag();
    assert_eq!(
        tag,
        image_tag_for(
            "air-ui-worker-remote",
            REMOTE_DOCKERFILE,
            "",
            &fixture.settings.docker_base_image,
            &[]
        )
    );
    assert_ne!(tag.rsplit(':').next(), backend.image_tag().rsplit(':').next());
    assert_ne!(REMOTE_DOCKERFILE, DOCKERFILE);
}

/// The Dockerfile reads the two build arguments that the build passes, makes the account that the controller names,
/// and starts the SSH server alone.
#[test]
fn the_remote_dockerfile_reads_the_build_arguments_and_makes_the_account() {
    for needle in [
        "ARG AIR_BASE_IMAGE",
        "ARG AIR_IMAGE_REVISION",
        "openssh-server",
        "useradd --uid 1000 --create-home --shell /bin/bash agent",
        "ENTRYPOINT [\"/usr/sbin/sshd\", \"-D\", \"-e\"]",
    ] {
        assert!(REMOTE_DOCKERFILE.contains(needle), "remote.Dockerfile lacks {needle:?}");
    }
    assert_eq!(REMOTE_USER, "agent");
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

/// The first `ensure_remote_image` builds from a context that holds the Dockerfile alone, and pulls nothing. The
/// next one finds the image and builds nothing.
#[tokio::test]
async fn the_remote_image_is_built_once_and_never_pulled() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    let tag = backend.ensure_remote_image(&ctx()).await.unwrap();
    assert_eq!(tag, backend.remote_image_tag());
    let builds = || fixture.fake.calls().into_iter().filter(|call| call.starts_with("build ")).count();
    assert_eq!(builds(), 1);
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
    assert_eq!(std::fs::read_dir(&context).unwrap().count(), 1);
    assert!(fixture.settings.docker_remote_build_log_path().exists());

    assert_eq!(backend.ensure_remote_image(&ctx()).await.unwrap(), tag);
    assert_eq!(builds(), 1, "a present image is built again");
    assert!(!fixture.fake.saw_call_containing("pull "), "{:#?}", fixture.fake.calls());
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

/// The public key of the worker travels on stdin into the one file that the SSH server reads.
#[tokio::test]
async fn the_key_of_the_worker_is_the_authorized_key_of_the_remote_account() {
    let fixture = Fixture::docker();
    let backend = docker(&fixture);
    backend
        .authorize_remote_key(&ctx(), WORKER, "ssh-ed25519 AAAAkey air-worker\n")
        .await
        .unwrap();
    assert!(
        fixture.fake.saw_call_containing(&format!(
            "exec -i {REMOTE} /bin/sh -c umask 077 && cat > /home/agent/.ssh/authorized_keys && chown agent:agent \
             /home/agent/.ssh/authorized_keys"
        )),
        "{:#?}",
        fixture.fake.calls()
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
