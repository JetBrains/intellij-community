//! The remote container of a Docker worker: the machine of the project and of the agent of `run --remote-project`.
//!
//! The remote container runs beside the container of the worker, on the same engine, and it shares no file and no
//! port with it. It runs an SSH server only, and the lane IDE of the worker reaches it through Eel over SSH. So a
//! direct read of a file of the project, and a direct call of a port of the IDE, fail in a scenario.
//!
//! `avl_wire::remote_container::docker` holds what this controller shares with `lane-run`, which starts a remote
//! container of its own on a host without a controller: the image definition and its tag, the arguments of the
//! engine commands, and the reading of their answers. This module runs the commands for a worker.
//!
//! - **the image** is built from `community/tools/vm/docker/remote.Dockerfile` and its entrypoint `air-remote`. The
//!   tag is a digest of them and of the base pin, as the tag of the worker image is. The image takes the path of the
//!   worker image: present, else pulled from `AIR_VM_DOCKER_REGISTRY` by its tag, else built. `AIR_VM_DOCKER_PUSH`
//!   builds it and publishes it.
//! - **the container** has the name of its worker with the suffix [`SUFFIX`]. The first run with
//!   `--remote-project` makes it, and its create arguments are recorded ([`CreateRecord`]) in
//!   [`Config::docker_remote_record_path`](avl_base::Config::docker_remote_record_path). The record is the evidence
//!   that the worker has a remote container: [`Docker::stop`] and the removals of the worker read it, so the remote
//!   container stops and goes with its worker, and a worker without a record costs no engine call.
//! - **the access** is what the machine of the IDE needs to log in ([`RemoteAccess`]): the address on the network of
//!   the engine, the public host key of the SSH server, and the private key of the client. The entrypoint makes both
//!   keys at the first start of the container, and [`Docker::remote_access`] reads them from it. So the image holds
//!   no key, and no program outside the container makes one.
//!
//! The Docker dialect only. The Apple `container` engine gives each container a VM of its own, and nothing measured
//! the network between two of them yet.

use std::net::IpAddr;
use std::time::Duration;

use avl_base::{Exit, Refusal, SCHEMA_VERSION, SystemClock};
use avl_host_sys::{Backoff, Ctx, Poll, SpawnOptions};
use avl_wire::remote_container::RemoteAccess;
use avl_wire::remote_container::docker::{
    ADDRESS_FORMAT, BUILD_CONTEXT, KEYS_BUDGET, KEYS_POLL, SUFFIX, access, build_arguments, create_arguments, first_address, image_tag,
    keys_arguments, keys_of,
};

use super::{
    ContainerState, CreateRecord, DOCKER_CREATE_TIMEOUT, DOCKER_REMOVE_TIMEOUT, DOCKER_START_TIMEOUT, DOCKER_STOP_TIMEOUT, Docker,
    container_unusable, remove_if_present,
};
use crate::worker::secure::{read_json_record, write_json_line};

#[cfg(test)]
mod tests;

/// The timeout of a `docker exec` in the remote container. It reads two small files.
const REMOTE_EXEC_TIMEOUT: Duration = Duration::from_mins(1);

impl Docker {
    /// The name of the remote container of `worker`.
    pub(crate) fn remote_name(worker: &str) -> String {
        format!("{worker}{SUFFIX}")
    }

    /// The image every remote container of this checkout runs: `<AIR_VM_DOCKER_IMAGE>-remote:<12 hex digits>`.
    pub(crate) fn remote_image_tag(&self) -> String {
        image_tag(&self.settings.docker_image, &self.settings.docker_base_image)
    }

    /// The `--build-arg` pairs every build of the image of the remote container passes: the base pin and the tag
    /// digest.
    fn remote_build_arguments(&self, tag: &str) -> Vec<String> {
        build_arguments(tag, &self.settings.docker_base_image)
    }

    /// `docker build` of the image of the remote container, with the pinned base and the tag digest as build
    /// arguments.
    pub(crate) fn remote_build_argv(&self, tag: &str, context: &std::path::Path) -> Vec<String> {
        let mut argv = self.command(&["build", "--tag", tag]);
        argv.extend(self.remote_build_arguments(tag));
        argv.push(context.to_string_lossy().into_owned());
        argv
    }

    /// Makes the image of the remote container available on the engine and answers its tag: present, else pulled,
    /// else built, as [`Docker::ensure_image`] does for the worker image. A pull that fails, or an image whose
    /// revision label is not the tag digest, is a note and a build.
    ///
    /// With `AIR_VM_DOCKER_PUSH` the controller builds the image whether or not the engine has the tag, never pulls,
    /// and publishes the tag for every published platform after the build.
    ///
    /// The caller holds the pool-wide image lock, as for [`Docker::ensure_image`], because the build context and the
    /// logs are pool-wide.
    pub(crate) async fn ensure_remote_image(&self, ctx: &Ctx) -> Result<String, Refusal> {
        let tag = self.remote_image_tag();
        let registry = self.remote_reference(&tag);
        if !self.settings.docker_push {
            if self.image_present(ctx, &tag).await? {
                return Ok(tag);
            }
            if let Some(reference) = &registry
                && self
                    .pull_from_registry(ctx, &tag, reference, &self.settings.docker_remote_pull_log_path())
                    .await?
            {
                return Ok(tag);
            }
        }
        let context = self.fresh_build_context(&tag, &BUILD_CONTEXT)?;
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
        if self.settings.docker_push
            && let Some(reference) = &registry
        {
            let argv = self.publish_argv_of(reference, self.remote_build_arguments(&tag), &context);
            self.publish_to_registry(ctx, reference, &argv, &self.settings.docker_remote_push_log_path())
                .await?;
        }
        Ok(tag)
    }

    /// The whole `docker create` argv for the remote container of `worker`.
    ///
    /// No share and no volume: the remote container must not see a file of the worker. No published port: the worker
    /// reaches the SSH server on the network of the engine. `--init` makes the init process of Docker pid 1, so
    /// `docker stop` is one SIGTERM that it forwards to the SSH server.
    pub(crate) fn remote_create_argv(&self, worker: &str) -> Vec<String> {
        let mut argv = self.command(&[]);
        argv.extend(create_arguments(&Self::remote_name(worker), &self.remote_image_tag()));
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
        let name = Self::remote_name(worker);
        let answer = self
            .inspect(ctx, &name, ADDRESS_FORMAT)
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

    /// How the machine of the IDE reaches the running remote container of `worker`: its address, its public host
    /// key and the private key of its client.
    ///
    /// The engine gives a container a new address at each start, so a caller reads the access after
    /// [`Docker::ensure_remote_container`] and never keeps it.
    pub(crate) async fn remote_access(&self, ctx: &Ctx, worker: &str) -> Result<RemoteAccess, Refusal> {
        let keys = self.remote_keys(ctx, worker, KEYS_BUDGET, KEYS_POLL).await?;
        let address = self.remote_address(ctx, worker).await?;
        Ok(access(&Self::remote_name(worker), address, keys))
    }

    /// The public host key, as `<type> <base64>`, and the private key of the client of the remote container of
    /// `worker`. One `docker exec` reads both as root.
    ///
    /// The entrypoint makes the keys at the first start of the container, so a read right after that start can come
    /// before them. The read repeats each `poll` until `budget` ends, and the refusal then names the log of the
    /// container.
    async fn remote_keys(&self, ctx: &Ctx, worker: &str, budget: Duration, poll: Duration) -> Result<(String, String), Refusal> {
        let name = Self::remote_name(worker);
        let mut argv = self.command(&[]);
        argv.extend(keys_arguments(&name));
        let mut wait = Poll::start(&SystemClock, budget, Backoff::fixed(poll));
        loop {
            let read = self.runner.capture(ctx, &argv, &SpawnOptions::within(REMOTE_EXEC_TIMEOUT)).await?;
            if read.exit_code == 0
                && let Some(keys) = keys_of(&read.stdout)
            {
                return Ok(keys);
            }
            if !wait.pause(ctx).await {
                let said = match read.stderr.trim() {
                    "" => String::new(),
                    said => format!("; the last read said: {said}"),
                };
                return Err(Refusal::new(
                    "remote_container_unreachable",
                    Exit::FAILURE,
                    format!(
                        "the remote container {name} made no SSH keys within {} s{said}; `{} logs {name}` shows its start",
                        budget.as_secs(),
                        self.program()
                    ),
                ));
            }
        }
    }
}
