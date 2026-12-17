//! The remote container of a Docker worker: the machine of the project and of the agent of `run --remote-project`.
//!
//! The remote container runs beside the container of the worker, on the same engine, and it shares no file and no
//! port with it. It runs an SSH server only, and the lane IDE of the worker reaches it through Eel over SSH. So a
//! direct read of a file of the project, and a direct call of a port of the IDE, fail in a scenario.
//!
//! - **the image** is built from `community/tools/vm/docker/remote.Dockerfile`, embedded here. The tag is a digest of
//!   that file and of the base pin, as the tag of the worker image is. The controller only builds the image: no
//!   registry and no file mirror holds it.
//! - **the container** has the name of its worker with the suffix [`REMOTE_SUFFIX`]. The first run with
//!   `--remote-project` makes it, and its create arguments are recorded ([`CreateRecord`]) in
//!   [`Config::docker_remote_record_path`](avl_base::Config::docker_remote_record_path). The record is the evidence
//!   that the worker has a remote container: [`Docker::stop`] and the removals of the worker read it, so the remote
//!   container stops and goes with its worker, and a worker without a record costs no engine call.
//!
//! The Docker dialect only. The Apple `container` engine gives each container a VM of its own, and nothing measured
//! the network between two of them yet.

use std::net::IpAddr;
use std::time::Duration;

use avl_base::{Exit, Refusal, SCHEMA_VERSION};
use avl_host_sys::{Captured, Ctx, SpawnOptions};

use super::{
    BASE_BUILD_ARG, ContainerState, CreateRecord, DOCKER_CREATE_TIMEOUT, DOCKER_REMOVE_TIMEOUT, DOCKER_START_TIMEOUT, DOCKER_STOP_TIMEOUT,
    Docker, REVISION_BUILD_ARG, container_unusable, image_tag_for, remove_if_present, tag_digest,
};
use crate::worker::secure::{read_json_record, write_json_line};

#[cfg(test)]
mod tests;

/// The image definition of the remote container, embedded. Five levels up from this source file (`docker`, `worker`,
/// `src`, `avl-vm`, `crates`) is the workspace root; Bazel names the file in `compile_data`.
pub(crate) const REMOTE_DOCKERFILE: &str = include_str!("../../../../../docker/remote.Dockerfile");

/// What the name of a remote container adds to the name of its worker, and the repository of its image to the
/// repository of the worker image.
pub(crate) const REMOTE_SUFFIX: &str = "-remote";

/// The account of the remote container that the SSH server accepts, which `remote.Dockerfile` creates.
pub(crate) const REMOTE_USER: &str = "agent";

/// The file of the remote container that holds the public keys the SSH server accepts for [`REMOTE_USER`].
const AUTHORIZED_KEYS: &str = "/home/agent/.ssh/authorized_keys";

/// The public host key of the SSH server of the remote container. The package of the server makes it at the build
/// of the image.
const HOST_KEY: &str = "/etc/ssh/ssh_host_ed25519_key.pub";

/// The timeout of a `docker exec` in the remote container. Each one reads or writes one small file.
const REMOTE_EXEC_TIMEOUT: Duration = Duration::from_mins(1);

impl Docker {
    /// The name of the remote container of `worker`.
    pub(crate) fn remote_name(worker: &str) -> String {
        format!("{worker}{REMOTE_SUFFIX}")
    }

    /// The image every remote container of this checkout runs: `<AIR_VM_DOCKER_IMAGE>-remote:<12 hex digits>`.
    pub(crate) fn remote_image_tag(&self) -> String {
        image_tag_for(
            &format!("{}{REMOTE_SUFFIX}", self.settings.docker_image),
            REMOTE_DOCKERFILE,
            "",
            &self.settings.docker_base_image,
            &[],
        )
    }

    /// `docker build` of the image of the remote container, with the pinned base and the tag digest as build
    /// arguments.
    pub(crate) fn remote_build_argv(&self, tag: &str, context: &std::path::Path) -> Vec<String> {
        let mut argv = self.command(&["build", "--tag", tag]);
        argv.extend([
            "--build-arg".to_owned(),
            format!("{BASE_BUILD_ARG}={}", self.settings.docker_base_image),
            "--build-arg".to_owned(),
            format!("{REVISION_BUILD_ARG}={}", tag_digest(tag)),
        ]);
        argv.push(context.to_string_lossy().into_owned());
        argv
    }

    /// Makes the image of the remote container available on the engine and answers its tag: present, else built.
    ///
    /// The caller holds the pool-wide image lock, as for [`Docker::ensure_image`], because the build context and the
    /// build log are pool-wide.
    pub(crate) async fn ensure_remote_image(&self, ctx: &Ctx) -> Result<String, Refusal> {
        let tag = self.remote_image_tag();
        if self.image_present(ctx, &tag).await? {
            return Ok(tag);
        }
        let context = self.fresh_build_context(&tag, &[("Dockerfile", REMOTE_DOCKERFILE)])?;
        let log = self.settings.docker_remote_build_log_path();
        remove_if_present(&log)?;
        self.note(
            None,
            format!(
                "building the image of the remote container {tag}; the first build installs the SSH server (log: {})",
                log.display()
            ),
        );
        self.build_into_log(ctx, &self.remote_build_argv(&tag, &context), &log).await?;
        Ok(tag)
    }

    /// The whole `docker create` argv for the remote container of `worker`.
    ///
    /// No share and no volume: the remote container must not see a file of the worker. No published port: the worker
    /// reaches the SSH server on the network of the engine. `--init` makes the init process of Docker pid 1, so
    /// `docker stop` is one SIGTERM that it forwards to the SSH server.
    pub(crate) fn remote_create_argv(&self, worker: &str) -> Vec<String> {
        let name = Self::remote_name(worker);
        let mut argv = self.command(&["create", "--name", &name, "--hostname", &name, "--init"]);
        argv.push(self.remote_image_tag());
        argv
    }

    /// What the remote container of `worker` was created with, or `None` for every kind of wrong, as
    /// [`Docker::read_create_record`] answers for the worker.
    fn read_remote_record(&self, worker: &str) -> Option<CreateRecord> {
        let record: CreateRecord = read_json_record(&self.settings.docker_remote_record_path(worker)).ok().flatten()?;
        (record.schema_version == SCHEMA_VERSION && record.worker == Self::remote_name(worker) && !record.argv.is_empty()).then_some(record)
    }

    /// Whether the worker has a remote container, as far as this controller made one: its record exists. A record
    /// that does not parse still counts, because a container may stand behind it.
    pub(crate) fn has_remote(&self, worker: &str) -> bool {
        self.settings.docker_remote_record_path(worker).exists()
    }

    /// Whether the remote container of that name is the one this controller created with the current argv, as
    /// [`Docker::container_is_current`] answers for the worker.
    async fn remote_is_current(&self, ctx: &Ctx, worker: &str) -> Result<bool, Refusal> {
        let Some(record) = self.read_remote_record(worker) else {
            return Ok(false);
        };
        if record.container_id.is_empty() || record.argv.get(1..) != self.remote_create_argv(worker).get(1..) {
            return Ok(false);
        }
        let name = Self::remote_name(worker);
        Ok(self.container_id(ctx, &name).await?.as_deref() == Some(record.container_id.as_str()))
    }

    /// Brings the remote container of `worker` up: made when absent, made again when it is not current, started when
    /// it does not run. The image must be on the engine ([`Docker::ensure_remote_image`]).
    ///
    /// A remote container that is not current is removed with `--force`. The caller holds the lease of the worker,
    /// and only a run of that worker uses its remote container.
    pub(crate) async fn ensure_remote_container(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        let name = Self::remote_name(worker);
        let state = self.state(ctx, &name).await?;
        let keep = match &state {
            ContainerState::Absent => false,
            ContainerState::Other(word) => return Err(container_unusable(&name, word)),
            ContainerState::Created | ContainerState::Exited(_) | ContainerState::Stopped | ContainerState::Running => {
                self.remote_is_current(ctx, worker).await?
            }
        };
        if !keep {
            if state != ContainerState::Absent {
                self.note(
                    Some(worker),
                    format!("the remote container {name} does not declare the current image; creating it again"),
                );
                self.checked(ctx, &[self.remove_verb(), "--force", &name], DOCKER_REMOVE_TIMEOUT)
                    .await?;
            }
            self.create_remote(ctx, worker).await?;
        }
        if !keep || state != ContainerState::Running {
            self.checked(ctx, &["start", &name], DOCKER_START_TIMEOUT).await?;
            self.note(Some(worker), format!("started the remote container {name}"));
        }
        Ok(())
    }

    /// Creates the remote container of `worker` and records the argv it was created with.
    async fn create_remote(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        let name = Self::remote_name(worker);
        let argv = self.remote_create_argv(worker);
        self.note(
            Some(worker),
            format!("creating the remote container {name} from {}", self.remote_image_tag()),
        );
        let created = self
            .runner
            .checked(ctx, &argv, &SpawnOptions::within(DOCKER_CREATE_TIMEOUT))
            .await?;
        let container_id = created.stdout.trim().to_owned();
        if container_id.is_empty() {
            return Err(Refusal::new(
                "subprocess_failed",
                Exit::FAILURE,
                format!(
                    "{} create {name} printed no container id, so its record could not name the container",
                    self.program()
                ),
            ));
        }
        write_json_line(
            &self.settings.docker_remote_record_path(worker),
            &CreateRecord {
                schema_version: SCHEMA_VERSION,
                worker: name.clone(),
                argv,
                container_id,
            },
            &format!("the create record of {name}"),
        )
    }

    /// The name of the remote container of `worker`, when the worker has one ([`Docker::has_remote`]).
    fn recorded_remote(&self, worker: &str) -> Option<String> {
        self.has_remote(worker).then(|| Self::remote_name(worker))
    }

    /// Stops the remote container of `worker` when the worker has one and it runs. A worker without a remote
    /// container costs no engine call.
    pub(super) async fn stop_remote(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        match self.recorded_remote(worker) {
            Some(name) if self.state(ctx, &name).await? == ContainerState::Running => {
                self.checked(ctx, &["stop", self.stop_time_flag(), "10", &name], DOCKER_STOP_TIMEOUT)
                    .await
            }
            _ => Ok(()),
        }
    }

    /// Removes the remote container of `worker`, running or not, and its create record, when the worker has one. A
    /// worker without a remote container costs no engine call.
    pub(super) async fn remove_remote(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        let Some(name) = self.recorded_remote(worker) else {
            return Ok(());
        };
        if self.state(ctx, &name).await? != ContainerState::Absent {
            self.checked(ctx, &[self.remove_verb(), "--force", &name], DOCKER_REMOVE_TIMEOUT)
                .await?;
        }
        remove_if_present(&self.settings.docker_remote_record_path(worker))
    }

    /// The address of the remote container of `worker` on the network of the engine, which the worker reaches.
    ///
    /// The engine gives a container a new address at each start, so a caller reads it after the start and never
    /// keeps it.
    pub(crate) async fn remote_address(&self, ctx: &Ctx, worker: &str) -> Result<IpAddr, Refusal> {
        const FORMAT: &str = "{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}";
        let name = Self::remote_name(worker);
        let answer = self
            .inspect(ctx, &name, FORMAT)
            .await?
            .map(|captured| captured.stdout)
            .unwrap_or_default();
        first_address(&answer).ok_or_else(|| {
            Refusal::new(
                "remote_container_unreachable",
                Exit::FAILURE,
                format!("the engine names no network address of the remote container {name}; `docker inspect {name}` shows its networks"),
            )
        })
    }

    /// Makes `public_key` the one key that the SSH server of the remote container of `worker` accepts.
    pub(crate) async fn authorize_remote_key(&self, ctx: &Ctx, worker: &str, public_key: &str) -> Result<(), Refusal> {
        let script = format!("umask 077 && cat > {AUTHORIZED_KEYS} && chown {REMOTE_USER}:{REMOTE_USER} {AUTHORIZED_KEYS}");
        let mut content = public_key.trim().as_bytes().to_vec();
        content.push(b'\n');
        self.remote_exec(ctx, worker, &["/bin/sh", "-c", &script], Some(content))
            .await
            .map(drop)
    }

    /// The public host key of the SSH server of the remote container of `worker`, as `<type> <base64>`.
    pub(crate) async fn remote_host_key(&self, ctx: &Ctx, worker: &str) -> Result<String, Refusal> {
        let captured = self.remote_exec(ctx, worker, &["/bin/cat", HOST_KEY], None).await?;
        host_key_of(&captured.stdout).ok_or_else(|| {
            Refusal::new(
                "remote_container_unreachable",
                Exit::FAILURE,
                format!("the remote container {} has no host key in {HOST_KEY}", Self::remote_name(worker)),
            )
        })
    }

    /// Runs `argv` as root in the remote container of `worker`, with `stdin` when there is one, and fails unless it
    /// exited 0.
    async fn remote_exec(&self, ctx: &Ctx, worker: &str, argv: &[&str], stdin: Option<Vec<u8>>) -> Result<Captured, Refusal> {
        let name = Self::remote_name(worker);
        let mut arguments = vec!["exec"];
        if stdin.is_some() {
            arguments.push("-i");
        }
        arguments.push(&name);
        arguments.extend_from_slice(argv);
        let options = SpawnOptions {
            stdin,
            ..SpawnOptions::within(REMOTE_EXEC_TIMEOUT)
        };
        Ok(self.runner.checked(ctx, &self.command(&arguments), &options).await?)
    }
}

/// The first network address in the answer of the engine: the addresses of the networks of a container, each
/// followed by a space. A network without an address answers an empty word.
fn first_address(answer: &str) -> Option<IpAddr> {
    answer.split_whitespace().find_map(|word| word.parse().ok())
}

/// The key of a public key file, `<type> <base64>`, without its comment.
fn host_key_of(file: &str) -> Option<String> {
    let mut fields = file.split_whitespace();
    Some(format!("{} {}", fields.next()?, fields.next()?))
}
