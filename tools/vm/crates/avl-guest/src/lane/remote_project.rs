//! The remote container that `lane-run` owns: the machine of the project and of the agent of a run with a remote
//! project, on a host without a controller.
//!
//! A controller starts the remote container of a worker for `run --remote-project`. A TeamCity agent has no
//! controller, so `lane-run` starts the container itself, on the Docker engine of the host, when [`VARIABLE`] asks for
//! it. `avl_wire::remote_container::docker` holds what the two programs share: the image, the arguments of the engine
//! commands, and the reading of their answers.
//!
//! - **the image** comes as the controller takes it. An image on the engine is used. Else `lane-run` pulls it from
//!   the registry by its tag and checks it against the tag digest. Else it builds the image.
//! - **the container** has a name of the run directory ([`container_name`]). So a run removes the container that an
//!   earlier run of the same directory left, and the runs of two directories have two containers.
//! - **the end**: [`Owned`] removes the container at its drop, after the lane IDE quit. The hard stop of the monitor
//!   exits the process and drops nothing, and so does a kill by the host. Such a run leaves its container. The next
//!   run of the directory removes it, and a TeamCity build removes each container whose name starts with
//!   [`NAME_PREFIX`].
//!
//! The answer is the [`RemoteAccess`] that a controller sends in the run request. So the rest of the run is the same
//! in both: the guest agent writes the access into the context of each lane IDE.
//!
//! Each engine command has a timeout, because the start runs before the monitor of the run and the removal after it.
//! So an engine that stops answering is a refusal, and it does not hold the run to the timeout of the test.

use std::fs;
use std::io;
use std::path::Path;
use std::time::Duration;

use avl_wire::remote_container::RemoteAccess;
use avl_wire::remote_container::docker::{
    ADDRESS_FORMAT, BUILD_CONTEXT, KEYS_BUDGET, KEYS_POLL, access, build_arguments, create_arguments, first_address, image_tag,
    keys_arguments, keys_of,
};
use avl_wire::{image, pins};

use super::channel::log;
use super::own_display::{FALLBACK_DIRS, find_program, is_program};
use super::package::sha256_hex;
use crate::reply::{AgentRefusal, AgentRefusalExt};
use crate::step::{Runner, Step, StepError, SystemRunner};

#[cfg(test)]
mod tests;

/// The variable that asks for the remote container of the run, with the value `1`. A TeamCity build passes it with
/// `--test_env`.
pub(crate) const VARIABLE: &str = "AIR_LANE_REMOTE_PROJECT";
/// The refusal code of a remote container that the run asks for and does not get.
pub(crate) const CODE: &str = "lane_run_remote_project";
/// What the name of each remote container of `lane-run` starts with. The cleanup step of a TeamCity build removes the
/// containers of this prefix, so a change here needs the same change in the build.
pub(crate) const NAME_PREFIX: &str = "air-lane-remote-";
/// The CLI of the engine.
const DOCKER: &str = "docker";
/// The directory of the run directory that holds the build context of the image.
const IMAGE_DIR: &str = "remote-image";
/// How many lines of the log of a container that made no keys go to the log of the run.
const LOG_TAIL: &str = "50";
/// How long an engine command that reads one object, or that changes its name, may run.
const QUERY_TIMEOUT: Duration = Duration::from_mins(1);
/// How long the pull of the image may run. The image is the base image with an SSH server.
const PULL_TIMEOUT: Duration = Duration::from_mins(10);
/// How long the build of the image may run: the pull of the base image and the install of two packages.
const BUILD_TIMEOUT: Duration = Duration::from_mins(20);
/// How long the create or the start of the container may run.
const START_TIMEOUT: Duration = Duration::from_mins(2);
/// How long the removal of a container or of an image may run.
const REMOVE_TIMEOUT: Duration = Duration::from_mins(2);
/// The Go template of `version --format` that prints the version of the engine, and fails without an engine.
const ENGINE_VERSION_FORMAT: &str = "{{.Server.Version}}";

/// Whether the run asks for a remote container: [`VARIABLE`] is `1`. Unset, empty or `0`, the run has none. Another
/// value is refused by name.
pub(crate) fn asked(variable: &dyn Fn(&str) -> Option<String>) -> Result<bool, AgentRefusal> {
    match variable(VARIABLE).as_deref().map(str::trim) {
        None | Some("" | "0") => Ok(false),
        Some("1") => Ok(true),
        Some(other) => Err(AgentRefusal::refused(
            CODE,
            format!("${VARIABLE} is {other:?}, and it takes only 1 or 0"),
        )),
    }
}

/// The name of the remote container of the run directory `root`: [`NAME_PREFIX`] and eight hex digits of the digest
/// of the path. A test target has one run directory on a host, so each run of the target has the same name.
pub(crate) fn container_name(root: &Path) -> String {
    let digest = sha256_hex(root.as_os_str().as_encoded_bytes());
    format!("{NAME_PREFIX}{}", &digest[..8])
}

/// The Docker CLI of the host: the first `docker` on `path`, the PATH of the host, then in [`FALLBACK_DIRS`].
pub(crate) fn docker_program(path: Option<&str>, is_program: &dyn Fn(&Path) -> bool) -> Result<String, AgentRefusal> {
    find_program(DOCKER, path, is_program)
        .map(|program| program.to_string_lossy().into_owned())
        .ok_or_else(|| {
            AgentRefusal::refused(
                CODE,
                format!(
                    "${VARIABLE} asks for a remote container, and {DOCKER} is not on the PATH nor in {}; the remote container \
                     runs on the Docker engine of the host",
                    FALLBACK_DIRS.join(", ")
                ),
            )
        })
}

/// A running remote container of `lane-run`.
pub(crate) struct Container {
    /// The Docker CLI that made it.
    docker: String,
    name: String,
    access: RemoteAccess,
}

/// The step of the engine command `arguments`, which may run for `timeout`.
fn engine<S: Into<String>>(docker: &str, timeout: Duration, arguments: impl IntoIterator<Item = S>) -> Step {
    Step::new(std::iter::once(docker.to_owned()).chain(arguments.into_iter().map(Into::into))).within(timeout)
}

fn failure(message: String) -> AgentRefusal {
    AgentRefusal::failure(CODE, message)
}

/// Runs a step whose failure status is an answer: the output of a step that succeeded, and `None` for a step that
/// ended with a failure status. A step that did not run, or that did not end in its time, is the refusal.
fn answered(runner: &mut dyn Runner, step: &Step) -> Result<Option<String>, AgentRefusal> {
    match runner.run(step) {
        Ok(output) => Ok(Some(output)),
        Err(StepError::Status { .. }) => Ok(None),
        Err(error @ (StepError::Empty | StepError::Start { .. } | StepError::Wait { .. } | StepError::Timeout { .. })) => {
            Err(failure(format!("the engine of the remote container did not answer: {error}")))
        }
    }
}

/// Runs a step that must succeed. The refusal says `what` failed and names the command. What the engine said is in
/// the log of the run, above the refusal.
fn checked(runner: &mut dyn Runner, step: &Step, what: &str) -> Result<String, AgentRefusal> {
    runner.run(step).map_err(|error| failure(format!("{what}: {error}")))
}

/// Makes the image of the remote container available on the engine, and answers its tag and how it came.
///
/// A pull that fails, and a pulled image whose revision label is not the tag digest, are a line of the log and a
/// build. The image that does not say the digest leaves the engine, so no later run finds it.
fn ensure_image(docker: &str, root: &Path, runner: &mut dyn Runner) -> Result<(String, &'static str), AgentRefusal> {
    let base_image = pins::docker_base_image();
    let tag = image_tag(image::WORKER_REPOSITORY, base_image);
    if answered(runner, &engine(docker, QUERY_TIMEOUT, ["image", "inspect", &tag]).silent())?.is_some() {
        return Ok((tag, "which the engine had"));
    }
    let reference = image::registry_reference(image::REGISTRY_DEFAULT, &tag);
    log(&format!("pulling the image of the remote container {reference}"));
    if answered(runner, &engine(docker, PULL_TIMEOUT, ["pull", &reference]))?.is_some() {
        let format = image::revision_format();
        let revision = answered(
            runner,
            &engine(docker, QUERY_TIMEOUT, ["image", "inspect", "--format", &format, &reference]).capture(),
        )?
        .unwrap_or_default();
        if revision.trim() == image::tag_digest(&tag) {
            checked(
                runner,
                &engine(docker, QUERY_TIMEOUT, ["tag", &reference, &tag]).capture(),
                "cannot tag the pulled image of the remote container",
            )?;
            return Ok((tag, "pulled from the registry"));
        }
        log(&format!(
            "the pulled image {reference} says revision {:?} and the tag digest is {}; removing it and building the \
             image instead",
            revision.trim(),
            image::tag_digest(&tag)
        ));
        answered(runner, &engine(docker, REMOVE_TIMEOUT, ["image", "rm", &reference]).silent())?;
    } else {
        log(&format!("the pull of {reference} failed; building the image instead"));
    }
    let context = root.join(IMAGE_DIR);
    write_build_context(&context)?;
    let mut arguments = vec!["build".to_owned(), "--tag".to_owned(), tag.clone()];
    arguments.extend(build_arguments(&tag, base_image));
    arguments.push(context.to_string_lossy().into_owned());
    checked(
        runner,
        &engine(docker, BUILD_TIMEOUT, arguments),
        "the build of the image of the remote container failed",
    )?;
    Ok((tag, "built on this host"))
}

/// Writes the files of the build context of the image into the new directory `context`.
fn write_build_context(context: &Path) -> Result<(), AgentRefusal> {
    let written = match fs::remove_dir_all(context) {
        Err(error) if error.kind() != io::ErrorKind::NotFound => Err(error),
        _ => fs::create_dir_all(context),
    }
    .and_then(|()| {
        BUILD_CONTEXT
            .iter()
            .try_for_each(|(name, text)| fs::write(context.join(name), text))
    });
    written.map_err(|error| failure(format!("cannot write the build context {}: {error}", context.display())))
}

/// Starts the remote container of the run directory `root` with the Docker CLI `docker`, and answers it with the note
/// of the run stream.
///
/// The first command asks the engine for its version. A host with the CLI and without a running engine is refused
/// there, and not later as a failed build of the image.
/// A container of the same name is the one that an earlier run of the directory left, and it goes first. A container
/// that does not start, makes no keys or has no address is removed before the refusal.
pub(crate) fn start(docker: &str, root: &Path, runner: &mut dyn Runner) -> Result<(Container, String), AgentRefusal> {
    let version = checked(
        runner,
        &engine(docker, QUERY_TIMEOUT, ["version", "--format", ENGINE_VERSION_FORMAT]).capture(),
        "the Docker engine of the host does not answer, and the remote container runs on it",
    )?;
    log(&format!(
        "the remote container runs on the Docker engine {} of the host",
        version.trim()
    ));
    let (tag, came) = ensure_image(docker, root, runner)?;
    let name = container_name(root);
    if answered(runner, &engine(docker, QUERY_TIMEOUT, ["container", "inspect", &name]).silent())?.is_some() {
        log(&format!("removing the remote container {name} that an earlier run left"));
        remove(docker, &name, runner).map_err(|error| failure(format!("cannot remove the remote container {name}: {error}")))?;
    }
    checked(
        runner,
        &engine(docker, START_TIMEOUT, create_arguments(&name, &tag)).capture(),
        "cannot create the remote container",
    )?;
    match reach(docker, &name, runner) {
        Ok(access) => {
            let note = format!(
                "the run has the remote container {name} at {}, from the image {tag}, {came}",
                access.container().address
            );
            Ok((
                Container {
                    docker: docker.to_owned(),
                    name,
                    access,
                },
                note,
            ))
        }
        Err(refusal) => {
            if let Err(error) = remove(docker, &name, runner) {
                log(&format!("cannot remove the remote container {name}: {error}"));
            }
            Err(refusal)
        }
    }
}

/// Starts the created container `name`, and answers how the machine of the IDE reaches it.
fn reach(docker: &str, name: &str, runner: &mut dyn Runner) -> Result<RemoteAccess, AgentRefusal> {
    checked(
        runner,
        &engine(docker, START_TIMEOUT, ["start", name]).capture(),
        "cannot start the remote container",
    )?;
    let keys = await_keys(docker, name, runner)?;
    let answer = checked(
        runner,
        &engine(
            docker,
            QUERY_TIMEOUT,
            ["inspect", "--type", "container", "--format", ADDRESS_FORMAT, name],
        )
        .capture(),
        "cannot read the address of the remote container",
    )?;
    let address =
        first_address(&answer).ok_or_else(|| failure(format!("the engine names no network address of the remote container {name}")))?;
    Ok(access(name, address, keys))
}

/// The keys of the container `name`. The entrypoint makes them at the start of the container, so a read right after
/// the start can come before them. The read repeats each [`KEYS_POLL`] for [`KEYS_BUDGET`]. A container that made
/// none shows the end of its log in the log of the run, because the refusal removes it.
fn await_keys(docker: &str, name: &str, runner: &mut dyn Runner) -> Result<(String, String), AgentRefusal> {
    let read = engine(docker, QUERY_TIMEOUT, keys_arguments(name)).capture();
    let mut waited = Duration::ZERO;
    loop {
        if let Some(keys) = answered(runner, &read)?.as_deref().and_then(keys_of) {
            return Ok(keys);
        }
        if waited >= KEYS_BUDGET {
            answered(runner, &engine(docker, QUERY_TIMEOUT, ["logs", "--tail", LOG_TAIL, name]))?;
            return Err(failure(format!(
                "the remote container {name} made no SSH keys within {} s; the end of its log is above",
                KEYS_BUDGET.as_secs()
            )));
        }
        runner.pause(KEYS_POLL);
        waited += KEYS_POLL;
    }
}

/// Removes the container `name`, running or not.
fn remove(docker: &str, name: &str, runner: &mut dyn Runner) -> Result<(), StepError> {
    runner
        .run(&engine(docker, REMOVE_TIMEOUT, ["rm", "--force", "--volumes", name]).capture())
        .map(drop)
}

/// The remote container that a run owns. A drop removes it.
pub(crate) struct Owned(Container);

impl Owned {
    /// How the machine of the IDE reaches the container.
    pub(crate) const fn access(&self) -> &RemoteAccess {
        &self.0.access
    }
}

impl Drop for Owned {
    fn drop(&mut self) {
        let Container { docker, name, .. } = &self.0;
        match remove(docker, name, &mut SystemRunner) {
            Ok(()) => log(&format!("removed the remote container {name}")),
            Err(error) => log(&format!("cannot remove the remote container {name}: {error}")),
        }
    }
}

/// Gives a run that asks for it ([`asked`]) a remote container of its own, for the run directory `root`, and answers
/// it with the note of the run stream. `path` is the PATH of the host, and `linux` says whether the host is Linux.
///
/// Only a Linux host has one: the lane IDE reaches the container at its address on the network of the engine, and a
/// host of another system does not route to that network. Such a host is refused, and so is a host without the
/// Docker CLI.
pub(crate) fn take(root: &Path, path: Option<&str>, linux: bool) -> Result<(Owned, String), AgentRefusal> {
    refuse_other_host(linux)?;
    let docker = docker_program(path, &is_program)?;
    let (container, note) = start(&docker, root, &mut SystemRunner)?;
    Ok((Owned(container), note))
}

/// Refuses a host that is not Linux.
pub(crate) fn refuse_other_host(linux: bool) -> Result<(), AgentRefusal> {
    if !linux {
        return Err(AgentRefusal::refused(
            CODE,
            format!(
                "${VARIABLE} asks for a remote container, and lane-run starts one on a Linux host only: the lane IDE \
                 reaches the container on the network of the engine, and this host does not route to it; use \
                 `vm.cmd run --remote-project` here"
            ),
        ));
    }
    Ok(())
}
