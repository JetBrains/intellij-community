use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};

use avl_wire::remote_container::docker::{CLIENT_KEY, DOCKERFILE, ENTRYPOINT, HOST_KEY};
use pretty_assertions::assert_eq;

use super::*;
use crate::step::Output;
use crate::step::tests_support::{Transcript, exited};

const DOCKER_PATH: &str = "/usr/bin/docker";
/// A text with the shape of a private key file. It is no key.
const CLIENT_KEY_TEXT: &str = "-----BEGIN OPENSSH PRIVATE KEY-----\nbm90IGEga2V5\n-----END OPENSSH PRIVATE KEY-----\n";

/// The command that asks the engine for its version, as the transcript names it.
fn version() -> String {
    format!("{DOCKER_PATH} version --format {{{{.Server.Version}}}}")
}

/// The engine commands of a run directory, as the transcript names them.
struct Lines {
    root: tempfile::TempDir,
    tag: String,
    reference: String,
    name: String,
}

impl Lines {
    fn new() -> Self {
        let root = tempfile::tempdir().unwrap();
        let tag = image_tag(image::WORKER_REPOSITORY, pins::docker_base_image());
        let reference = image::registry_reference(image::REGISTRY_DEFAULT, &tag);
        let name = container_name(root.path());
        Self {
            root,
            tag,
            reference,
            name,
        }
    }

    fn image(&self) -> String {
        format!("{DOCKER_PATH} image inspect {}", self.tag)
    }

    fn pull(&self) -> String {
        format!("{DOCKER_PATH} pull {}", self.reference)
    }

    fn revision(&self) -> String {
        format!(
            "{DOCKER_PATH} image inspect --format {} {}",
            image::revision_format(),
            self.reference
        )
    }

    fn tag_pulled(&self) -> String {
        format!("{DOCKER_PATH} tag {} {}", self.reference, self.tag)
    }

    fn remove_pulled(&self) -> String {
        format!("{DOCKER_PATH} image rm {}", self.reference)
    }

    fn context(&self) -> PathBuf {
        self.root.path().join("remote-image")
    }

    fn build(&self) -> String {
        format!(
            "{DOCKER_PATH} build --tag {tag} --build-arg AIR_BASE_IMAGE={base} --build-arg AIR_IMAGE_REVISION={digest} {context}",
            tag = self.tag,
            base = pins::docker_base_image(),
            digest = image::tag_digest(&self.tag),
            context = self.context().display()
        )
    }

    fn leftover(&self) -> String {
        format!("{DOCKER_PATH} container inspect {}", self.name)
    }

    fn create(&self) -> String {
        format!(
            "{DOCKER_PATH} create --name {name} --hostname {name} --init {}",
            self.tag,
            name = self.name
        )
    }

    fn start(&self) -> String {
        format!("{DOCKER_PATH} start {}", self.name)
    }

    fn keys(&self) -> String {
        format!("{DOCKER_PATH} exec {} /bin/cat {HOST_KEY} {CLIENT_KEY}", self.name)
    }

    fn address(&self) -> String {
        format!("{DOCKER_PATH} inspect --type container --format {ADDRESS_FORMAT} {}", self.name)
    }

    fn logs(&self) -> String {
        format!("{DOCKER_PATH} logs --tail 50 {}", self.name)
    }

    fn remove(&self) -> String {
        format!("{DOCKER_PATH} rm --force --volumes {}", self.name)
    }

    /// An engine that has the image, no container of the name, and a container that makes its keys at once and has
    /// the address 172.17.0.3.
    fn engine(&self) -> Transcript {
        let mut engine = Transcript::default();
        engine.answers.insert(version(), "29.1.0\n".to_owned());
        engine.fails.insert(self.leftover());
        engine
            .answers
            .insert(self.keys(), format!("ssh-ed25519 AAAAC3Nza root@{}\n{CLIENT_KEY_TEXT}", self.name));
        engine.answers.insert(self.address(), "172.17.0.3 \n".to_owned());
        engine
    }

    fn started(&self, engine: &mut Transcript) -> Result<(Container, String), AgentRefusal> {
        start(DOCKER_PATH, self.root.path(), engine)
    }
}

// Only the value 1 asks for the remote container. A build that sets no value, an empty one or 0 has none. Another
// value is a typo of the build, and the run refuses it by name before it starts an IDE.
#[test]
fn only_the_value_1_of_the_variable_asks_for_the_remote_container() {
    let asked_with = |value: Option<&'static str>| asked(&move |name: &str| (name == VARIABLE).then_some(value?.to_owned()));

    assert!(!asked_with(None).unwrap());
    assert!(!asked_with(Some("")).unwrap());
    assert!(!asked_with(Some("0")).unwrap());
    assert!(asked_with(Some("1")).unwrap());
    assert!(asked_with(Some(" 1\n")).unwrap());

    let refusal = asked_with(Some("true")).unwrap_err();
    assert_eq!(&*refusal.code, CODE);
    assert_eq!(refusal.message, "$AIR_LANE_REMOTE_PROJECT is \"true\", and it takes only 1 or 0");
}

// The name is of the run directory. So each run of one directory has one name, and it finds the container that an
// earlier run left. Two run directories have two names, so their runs do not remove the container of each other.
#[test]
fn the_name_of_the_container_is_of_the_run_directory() {
    let name = container_name(Path::new("/tmp/bazel/_tmp/1/air-lane"));

    assert_eq!(name, container_name(Path::new("/tmp/bazel/_tmp/1/air-lane")));
    assert_ne!(name, container_name(Path::new("/tmp/bazel/_tmp/2/air-lane")));
    let digits = name.strip_prefix("air-lane-remote-").unwrap();
    assert_eq!(digits.len(), 8);
    assert!(digits.bytes().all(|byte| byte.is_ascii_hexdigit()), "{name}");
}

// The lane IDE reaches the container at its address on the network of the engine. Only a Linux host routes to that
// network, so another host is refused with the command that works there. A host without the Docker CLI is refused
// too, and the refusal names where the run looked.
#[test]
fn a_host_that_is_not_linux_or_has_no_docker_is_refused() {
    let only = |programs: &'static [&'static str]| move |path: &Path| programs.iter().any(|program| path == Path::new(program));

    refuse_other_host(true).unwrap();
    let refusal = refuse_other_host(false).unwrap_err();
    assert_eq!(&*refusal.code, CODE);
    assert!(refusal.message.contains("on a Linux host only"), "{}", refusal.message);
    assert!(refusal.message.contains("`vm.cmd run --remote-project`"), "{}", refusal.message);

    assert_eq!(
        docker_program(Some("/opt/engine/bin"), &only(&["/opt/engine/bin/docker", "/usr/bin/docker"])).unwrap(),
        "/opt/engine/bin/docker"
    );
    assert_eq!(
        docker_program(None, &only(&["/usr/local/bin/docker"])).unwrap(),
        "/usr/local/bin/docker"
    );
    let refusal = docker_program(Some("/opt/engine/bin"), &only(&[])).unwrap_err();
    assert_eq!(&*refusal.code, CODE);
    assert_eq!(
        refusal.message,
        "$AIR_LANE_REMOTE_PROJECT asks for a remote container, and docker is not on the PATH nor in /usr/bin, \
         /usr/local/bin; the remote container runs on the Docker engine of the host"
    );
}

// An engine that has the image pulls nothing and builds nothing. The container gets the shared create arguments, and
// the access is the account of the image, the address on the network of the engine, and the keys of the container.
// The note of the run stream names the container, the address and where the image came from, and no key.
#[test]
fn a_run_on_an_engine_with_the_image_starts_the_container_and_reads_its_access() {
    let lines = Lines::new();
    let mut engine = lines.engine();

    let (container, note) = lines.started(&mut engine).unwrap();

    assert_eq!(
        engine.lines(),
        [
            version(),
            lines.image(),
            lines.leftover(),
            lines.create(),
            lines.start(),
            lines.keys(),
            lines.address()
        ]
    );
    assert_eq!(engine.paused, []);
    assert!(engine.steps.iter().all(|step| step.timeout.is_some()), "{:?}", engine.steps);
    assert!(!lines.context().exists());
    assert_eq!(container.docker, DOCKER_PATH);
    assert_eq!(container.name, lines.name);
    assert_eq!(container.access.user, "agent");
    assert_eq!(container.access.host, "172.17.0.3");
    assert_eq!(container.access.host_name, lines.name);
    assert_eq!(container.access.host_key, "ssh-ed25519 AAAAC3Nza");
    assert_eq!(container.access.client_key, CLIENT_KEY_TEXT);
    assert_eq!(
        note,
        format!(
            "the run has the remote container {} at agent@172.17.0.3, from the image {}, which the engine had",
            lines.name, lines.tag
        )
    );
    assert!(!note.contains("PRIVATE KEY"));
}

// An engine without the image pulls it from the registry by its tag. The pulled image is used only when its revision
// label is the digest of the tag, and it then gets the local tag. So the run builds nothing.
#[test]
fn an_image_that_the_engine_lacks_is_pulled_and_checked_against_its_tag() {
    let lines = Lines::new();
    let mut engine = lines.engine();
    engine.fails.insert(lines.image());
    engine
        .answers
        .insert(lines.revision(), format!("{}\n", image::tag_digest(&lines.tag)));

    let (_, note) = lines.started(&mut engine).unwrap();

    assert_eq!(
        engine.lines()[1..6],
        [lines.image(), lines.pull(), lines.revision(), lines.tag_pulled(), lines.leftover()]
    );
    assert!(!engine.ran(&format!("{DOCKER_PATH} build")));
    assert!(!lines.context().exists());
    assert!(note.ends_with(", pulled from the registry"), "{note}");
}

// A pulled image that says another revision is not the image of the tag. It leaves the engine, so no later run finds
// it, and the run builds the image from the embedded files with the shared build arguments.
#[test]
fn a_pulled_image_of_another_revision_is_removed_and_the_image_is_built() {
    let lines = Lines::new();
    let mut engine = lines.engine();
    engine.fails.insert(lines.image());
    engine.answers.insert(lines.revision(), "0123456789ab\n".to_owned());

    let (_, note) = lines.started(&mut engine).unwrap();

    assert_eq!(
        engine.lines()[1..7],
        [
            lines.image(),
            lines.pull(),
            lines.revision(),
            lines.remove_pulled(),
            lines.build(),
            lines.leftover()
        ]
    );
    assert!(!engine.ran(&lines.tag_pulled()));
    assert_eq!(fs::read_to_string(lines.context().join("Dockerfile")).unwrap(), DOCKERFILE);
    assert_eq!(fs::read_to_string(lines.context().join("air-remote")).unwrap(), ENTRYPOINT);
    assert!(note.ends_with(", built on this host"), "{note}");
}

// A tag that nobody published is the ordinary failed pull. The run then builds the image, and a build context of an
// earlier run does not stay in the new one. A build that fails is the refusal, and it starts no container.
#[test]
fn a_failed_pull_is_a_build_and_a_failed_build_is_the_refusal() {
    let lines = Lines::new();
    fs::create_dir_all(lines.context()).unwrap();
    fs::write(lines.context().join("stale"), "of an earlier run").unwrap();
    let mut engine = lines.engine();
    engine.fails.insert(lines.image());
    engine.fails.insert(lines.pull());

    lines.started(&mut engine).unwrap();

    assert_eq!(engine.lines()[1..5], [lines.image(), lines.pull(), lines.build(), lines.leftover()]);
    assert!(!engine.ran(&lines.remove_pulled()));
    assert!(!lines.context().join("stale").exists());
    assert!(lines.context().join("Dockerfile").exists());

    let mut engine = lines.engine();
    engine.fails.insert(lines.image());
    engine.fails.insert(lines.pull());
    engine.fails.insert(lines.build());
    let refusal = lines.started(&mut engine).err().unwrap();
    assert_eq!(&*refusal.code, CODE);
    assert_eq!(
        refusal.message,
        format!(
            "the build of the image of the remote container failed: {} failed: exit status: 1",
            lines.build()
        )
    );
    assert!(!engine.ran(&lines.create()));
}

// A run that the host killed leaves its container. The next run of the same run directory removes it before it makes
// its own, so the keys and the files of the project of an earlier run never reach a later one.
#[test]
fn a_container_that_an_earlier_run_left_is_removed_before_the_new_one() {
    let lines = Lines::new();
    let mut engine = lines.engine();
    engine.fails.remove(&lines.leftover());

    lines.started(&mut engine).unwrap();

    assert_eq!(
        engine.lines()[1..5],
        [lines.image(), lines.leftover(), lines.remove(), lines.create()]
    );

    let mut engine = lines.engine();
    engine.fails.remove(&lines.leftover());
    engine.fails.insert(lines.remove());
    let refusal = lines.started(&mut engine).err().unwrap();
    assert_eq!(
        refusal.message,
        format!(
            "cannot remove the remote container {}: {} failed: exit status: 1",
            lines.name,
            lines.remove()
        )
    );
    assert!(!engine.ran(&lines.create()));
}

// The entrypoint makes the keys after the start of the container, so the first reads can fail or answer a part. The
// run reads again after a pause. A container that makes no keys in the budget shows the end of its log, leaves the
// engine, and is the refusal.
#[test]
fn the_run_waits_for_the_keys_and_refuses_a_container_that_makes_none() {
    let lines = Lines::new();
    let mut engine = lines.engine();
    engine.fails_first.insert(lines.keys(), 2);

    let (container, _) = lines.started(&mut engine).unwrap();

    assert_eq!(engine.paused, [KEYS_POLL; 2]);
    assert_eq!(engine.attempts[&lines.keys()], 3);
    assert_eq!(container.access.client_key, CLIENT_KEY_TEXT);

    let mut engine = lines.engine();
    engine
        .answers
        .insert(lines.keys(), "ssh-ed25519 AAAAC3Nza root@remote\n".to_owned());
    let refusal = lines.started(&mut engine).err().unwrap();
    assert_eq!(&*refusal.code, CODE);
    assert_eq!(
        refusal.message,
        format!(
            "the remote container {} made no SSH keys within 30 s; the end of its log is above",
            lines.name
        )
    );
    assert_eq!(engine.paused.len(), 120);
    assert_eq!(engine.attempts[&lines.keys()], 121);
    let ran = engine.lines();
    assert_eq!(ran[ran.len() - 2..], [lines.logs(), lines.remove()]);
}

// A container that does not start, and one that has no address on the network of the engine, cannot serve the run.
// Each leaves the engine before the refusal, so a refused run leaves no container.
#[test]
fn a_container_that_does_not_start_or_has_no_address_is_removed_and_refused() {
    let lines = Lines::new();
    let mut engine = lines.engine();
    engine.fails.insert(lines.start());

    let refusal = lines.started(&mut engine).err().unwrap();

    assert_eq!(
        refusal.message,
        format!("cannot start the remote container: {} failed: exit status: 1", lines.start())
    );
    assert_eq!(engine.lines().last(), Some(&lines.remove()));

    let mut engine = lines.engine();
    engine.answers.insert(lines.address(), " \n".to_owned());
    let refusal = lines.started(&mut engine).err().unwrap();
    assert_eq!(&*refusal.code, CODE);
    assert_eq!(
        refusal.message,
        format!("the engine names no network address of the remote container {}", lines.name)
    );
    assert_eq!(engine.lines().last(), Some(&lines.remove()));
}

// The run owns its container, so the end of the run removes it, running or not, with its volumes. The drop runs the
// Docker CLI of the host, which is a script here that records its arguments.
#[test]
fn the_end_of_the_run_removes_the_container() {
    let root = tempfile::tempdir().unwrap();
    let asked = root.path().join("asked");
    let docker = root.path().join("docker");
    fs::write(&docker, format!("#!/bin/sh\necho \"$@\" >> '{}'\n", asked.display())).unwrap();
    fs::set_permissions(&docker, fs::Permissions::from_mode(0o755)).unwrap();
    let container = Container {
        docker: docker.to_string_lossy().into_owned(),
        name: "air-lane-remote-0a1b2c3d".to_owned(),
        access: access(
            "air-lane-remote-0a1b2c3d",
            "172.17.0.3".parse().unwrap(),
            ("ssh-ed25519 AAAAC3Nza".to_owned(), CLIENT_KEY_TEXT.to_owned()),
        ),
    };

    let owned = Owned(container);
    assert_eq!(owned.access().host, "172.17.0.3");
    assert!(!asked.exists());
    drop(owned);

    assert_eq!(
        fs::read_to_string(&asked).unwrap(),
        "rm --force --volumes air-lane-remote-0a1b2c3d\n"
    );
}

// The secret of the run is the private key of the client. The command that prints the keys keeps its output for the
// caller, so the key does not go to the log of the run, which a TeamCity build publishes. No refusal of the start
// quotes what a command printed, so a refusal cannot carry the key into the envelope and the build log. The note of
// the run stream names the container and no key.
#[test]
fn the_keys_reach_no_log_no_note_and_no_refusal() {
    let lines = Lines::new();
    let mut engine = lines.engine();

    let (_, note) = lines.started(&mut engine).unwrap();

    assert_eq!(engine.step(&lines.keys()).output, Output::Capture);
    assert!(!note.contains("PRIVATE KEY") && !note.contains("AAAAC3Nza"), "{note}");

    let mut engine = lines.engine();
    engine.answers.insert(lines.address(), "none\n".to_owned());
    let refusal = lines.started(&mut engine).err().unwrap();
    assert!(!refusal.message.contains("PRIVATE KEY"), "{}", refusal.message);
    assert!(!refusal.message.contains("AAAAC3Nza"), "{}", refusal.message);
}

// A host can have the Docker CLI and no running engine. The first command asks the engine for its version, so such a
// host is refused by that name, and no later command reports it as an absent image and a failed build. An engine
// command that does not end in its time is a refusal too: a pull that stalls starts no build.
#[test]
fn an_engine_that_does_not_answer_is_refused_before_the_image() {
    let lines = Lines::new();
    let mut engine = lines.engine();
    engine.fails.insert(version());

    let refusal = lines.started(&mut engine).err().unwrap();

    assert_eq!(&*refusal.code, CODE);
    assert_eq!(
        refusal.message,
        format!(
            "the Docker engine of the host does not answer, and the remote container runs on it: {} failed: exit status: 1",
            version()
        )
    );
    assert_eq!(engine.lines(), [version()]);

    let mut ran = Vec::new();
    let mut stalled_pull = |step: &Step| {
        let line = step.command_line();
        ran.push(line.clone());
        if line == lines.image() {
            Err(exited(step, 1))
        } else if line == lines.pull() {
            Err(StepError::Timeout {
                line,
                after: Duration::from_mins(10),
            })
        } else {
            Ok(String::new())
        }
    };
    let refusal = start(DOCKER_PATH, lines.root.path(), &mut stalled_pull).err().unwrap();
    assert_eq!(
        refusal.message,
        format!(
            "the engine of the remote container did not answer: {} did not end within 600 s",
            lines.pull()
        )
    );
    assert_eq!(ran, [version(), lines.image(), lines.pull()]);
}
