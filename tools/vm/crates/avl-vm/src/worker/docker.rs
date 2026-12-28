//! The Docker backend: the `docker` CLI against containers the controller creates and owns by name.
//!
//! A Docker worker is the Linux guest, in a container. The guest agent, the parity layout, the guest paths and the
//! relay over the exec channel (decision 2026-11-08-the-controller-reaches-the-guest-through-the-exec-channel) are those of a VM worker. On the
//! Apple `container` engine, [`ContainerChannel`](crate::worker::channel::ContainerChannel) takes the place of the relay.
//! What differs is how the worker is made and reached:
//!
//! - **the image** is built from `community/tools/vm/docker/Dockerfile` and its entrypoint `air-display`, both embedded here.
//!   The tag is a digest of what the image is built from ([`tag_for`]), so a change to the Dockerfile, the
//!   entrypoint, the base pin or [`GUEST_PACKAGES`] builds a new image, and no stale image can answer for a new
//!   tree. The image installs the packages and the pinned Node, and its entrypoint starts the display, so the boot
//!   only installs the agent and runs `validate-guest` ([`validate_argv`]). Before a build, the controller pulls the
//!   tag from `AIR_VM_DOCKER_REGISTRY` (decision 2026-09-29-the-worker-image-is-pulled-by-its-content-tag): the tag names the same bytes wherever the image was built, and the
//!   image's `org.opencontainers.image.revision` label carries the tag digest, so a pulled image that does not say
//!   the digest is dropped and built instead. The Apple `container` engine pulls the tag from the file mirror
//!   `AIR_VM_IMAGE_MIRROR` instead, as an OCI archive (the decision
//!   decision 2026-11-18-the-docker-backend-runs-on-the-host-engine-or-apple-container), and checks the same label.
//! - **the container** is made by `docker create` with the shares as read-only bind mounts and `WorkerData` in a
//!   named volume. The shares are arguments of the create, as they are arguments of `tart run` on Tart, so a
//!   share-set change makes the container again. The create arguments are recorded ([`CreateRecord`]), and a record
//!   that differs from the current arguments is how that change is seen. The volume survives a recreate, so the
//!   runfiles trees, the download cache and the guest agent stay.
//! - **liveness** is `docker inspect`. There is no process of the controller's to identify, as there is none on
//!   Parallels: the container is the engine's, found by name.
//!
//! Smaller than the Tart backend on purpose: there is no seal, no provenance and no process identity, because a
//! container is made from an image this controller built from files in this checkout.
//!
//! # A bind mount serves fresh bytes within a second
//!
//! Measured on 2026-09-29 under OrbStack (Docker Engine 29.4, linux/arm64): a bind mount appears in the container
//! as `virtiofs ro,relatime`. After the host replaces a file by a rename, which is what Bazel does to its outputs,
//! `cat` in the container returns the new bytes at once, `stat` answers the old size for about a second, and `open`
//! never fails with ENOENT.
//!
//! Measured on 2026-10-09 on Apple `container` 1.5.0 (one VM per container, virtiofs, kernel 6.18): a path the guest
//! looked up in the second before the rename keeps a dead node, so `open` fails with ENOENT and `stat` answers the old
//! size. The dead node expired in under 60 ms.
//!
//! So on every engine the share refresh is a short settle, not a remount (see `Manager::refresh_shares`).
//!
//! # Two dialects
//!
//! On the Apple `container` engine ([`AppleContainer`]) the backend runs the Apple CLI, which has the shape of the
//! Docker CLI with other spellings ([`Dialect`]): `stop -t`, `delete`, `volume delete`, `logs -n`, `image pull`,
//! `image tag`, `image delete`, and an `inspect` that answers JSON only. Each command of this module renders its argv
//! and parses its answer in the dialect of the engine. The lifecycle above it stays one.

use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use avl_base::config::{CONTAINER_LABEL, CONTAINER_MACOS_MAJOR, MacosHost, Secret, docker_buildx_label, docker_cli_label};
use avl_base::fs::private_temporary;
use avl_base::{Config, Exit, GuestArch, OrRefuse, Refusal, Reporter, SCHEMA_VERSION, Scope};
use avl_host_sys::fs::real_path;
use avl_host_sys::guest::share_mount_path;
use avl_host_sys::lock::LockManager;
use avl_host_sys::share::{SHARE_MODE, SharedFolder, shares};
use avl_host_sys::{Captured, Ctx, ProbeExit, ProbeOutput, ProcError, Runner, SpawnOptions, probe_unanswered};
use avl_wire::image::{BASE_BUILD_ARG, REVISION_BUILD_ARG, REVISION_LABEL, registry_reference, revision_format, tag_digest, tag_for};
use serde::{Deserialize, Serialize};
use tokio::sync::OnceCell;

use crate::worker::channel::container;
use crate::worker::container::{AppleContainer, BUILDER_MEMORY, container_missing, is_not_found};
use crate::worker::hypervisor::{host_argv, unsupported};
use crate::worker::pin::{PinnedTool, PinnedTools};
use crate::worker::secure::{read_json_record, write_json_line};

/// The timeout of `docker version`, the gate that asks the engine. An engine that answers does so at once, and one
/// that does not answer within it is `docker_missing`, which a caller retries against.
const DOCKER_VERSION_TIMEOUT: Duration = Duration::from_mins(1);

/// The timeout of a query or a metadata change of the engine: `inspect`, `image inspect`, `logs --tail` and `tag`.
/// The engine answers each at once.
const DOCKER_QUERY_TIMEOUT: Duration = Duration::from_mins(1);

/// The timeout of `docker create`. The engine makes the container and its volume from an image it holds.
const DOCKER_CREATE_TIMEOUT: Duration = Duration::from_mins(2);

/// The timeout of `docker start`. The engine starts the entrypoint, and the boot poll then waits for the display
/// under the boot budget.
const DOCKER_START_TIMEOUT: Duration = Duration::from_mins(2);

/// The timeout of `docker stop --time 10`, which kills the container ten seconds after its SIGTERM.
const DOCKER_STOP_TIMEOUT: Duration = Duration::from_mins(1);

/// The timeout of a `docker rm` or a `docker image rm`. The engine removes the writable layer of a container, or the
/// layers of an image.
const DOCKER_REMOVE_TIMEOUT: Duration = Duration::from_mins(5);

/// The timeout of `docker volume rm`. The volume holds the guest-local state of the worker: the runfiles trees and
/// the caches.
const DOCKER_VOLUME_REMOVE_TIMEOUT: Duration = Duration::from_mins(10);

/// The timeout of `docker build`. The first build installs the guest packages over the base image and takes minutes.
const DOCKER_BUILD_TIMEOUT: Duration = Duration::from_hours(1);

/// The timeout of `docker pull` of the published image, which downloads its layers from the registry.
const DOCKER_PULL_TIMEOUT: Duration = Duration::from_mins(30);

/// The timeout of the publish. It builds the image for each published platform, the other one under emulation, and
/// pushes them. The upload of the image archive to the file mirror has the same timeout.
const DOCKER_PUBLISH_TIMEOUT: Duration = Duration::from_hours(2);

/// The timeout of the Apple `image load` and `image save` of the image archive, about 265 MB. The save took 2 s on
/// 2026-10-09.
const IMAGE_ARCHIVE_TIMEOUT: Duration = Duration::from_mins(10);

#[cfg(test)]
#[cfg(unix)]
mod pin_tests;
pub(crate) mod remote;
#[cfg(test)]
mod tests;

/// The oldest Docker CLI with the `--format` spellings the backend uses. The pinned CLI of `docker.MODULE.bazel` is
/// newer, and a test keeps it so. The floor is not a gate: a `DOCKER_BIN` override is the operator's choice. The pin
/// tests that read it are Unix only.
#[cfg(all(test, unix))]
pub(crate) const MINIMUM_DOCKER_CLI_VERSION: &str = "29.0.0";

/// The oldest `docker-buildx` plugin the image build and the publish use. The pinned plugin of `docker.MODULE.bazel` is
/// newer, and a test keeps it so. The pin tests that read it are Unix only.
#[cfg(all(test, unix))]
pub(crate) const MINIMUM_BUILDX_VERSION: &str = "0.17.0";

/// The image definition, embedded. Four levels up from this source file (`worker`, `src`, `avl-vm`, `crates`) is the
/// workspace root; Bazel names the file in `compile_data`.
pub(crate) const DOCKERFILE: &str = include_str!("../../../../docker/Dockerfile");

/// The image's entrypoint, embedded beside the Dockerfile and copied into the build context.
pub(crate) const ENTRYPOINT: &str = include_str!("../../../../docker/air-display");

/// The packages a worker needs beyond the base image. The image installs them at build time.
///
/// `openssh-client` is the `ssh` program of `run --remote-project`: the lane IDE starts it to reach the remote
/// container through Eel over SSH, and the controller makes the key of the worker with its `ssh-keygen`.
///
/// `x11-utils` is not decoration: the window manager script of `LinuxIdeDistribution.linuxCommandLine` shells out to
/// `xprop` to decide whether a window manager is registered. Without `xprop`, it starts no window manager.
///
/// **No Node here, and no `npm`.** The lane's tests need both, and the base does not supply them in a usable form.
/// Ubuntu 26.04 has `nodejs` 22 (the `apt-cache policy` candidate on 2026-09-29). That is below `NODE_MAJOR`, and a
/// current `@openai/codex` refuses an older major. So the Dockerfile installs a checksum-pinned Node archive from
/// nodejs.org, which carries `npm` with it.
///
/// The second group is what the IDE's *own* native libraries link against, which a server image does not carry:
/// the JBR ships the `.so` files, not their dependencies. Measured with `ldd` on a Linux worker (2026-08-19):
/// `libEGL.so.1` is the one Skiko needs, and the other five are what `libcef.so` and `libjcef.so` need. Their
/// absence is quiet in the worst way. `Failed to preload Skiko` is one SEVERE line in `idea.log`, and the lane keeps
/// running. So add to this list rather than letting a guest discover it.
///
/// `t64` suffixes are the 64-bit-`time_t` rename of Ubuntu 24.04, and Ubuntu 26.04 keeps them. On 2026-09-29,
/// `apt-cache policy` resolved every name here in an arm64 container of the Docker base (26.04). A base-image bump
/// is a reason to re-check every name here.
pub(crate) const GUEST_PACKAGES: &[&str] = &[
    "xvfb",
    "fluxbox",
    "x11-utils",
    // Skiko, which the IDE preloads for Compose rendering.
    "libegl1",
    // The JBR's own GTK lookup, which otherwise prints "Looking for GTK3 library... Not found." on every launch.
    "libgtk-3-0t64",
    // JCEF.
    "libxdamage1",
    "libxfixes3",
    "libasound2t64",
    "libatk1.0-0t64",
    "libatk-bridge2.0-0t64",
    "libatspi2.0-0t64",
    // `libcef.so` and `libjcef.so` link NSS: `libnss3.so`, `libnssutil3.so`, `libsmime3.so` and `libnspr4.so`, all
    // of which this one package carries. `validate-guest` refused a worker without it on 2026-09-29.
    "libnss3",
    // The merge-conflict and worktree scenarios spawn `git` from the lane IDE. The base does not ship it, and five
    // `ui` scenarios failed without it on 2026-09-30.
    "git",
    "openssh-client",
    // No video encoder: `air-trace-record` encodes the per-scenario video itself.
];

/// What the guest agent's `validate-guest` verb is told: the display alone.
///
/// It is not the package list: the validator reads what the guest *has*, and one handed the list would need a
/// soname-to-package mapping to use it. The verb sweeps no shared object. The lane daemon runs `ldd` over the shared
/// objects of its distribution at its own boot, because the boot of a worker does not know the distribution of a run.
pub(crate) fn validate_argv(settings: &Config) -> Vec<String> {
    vec![settings.guest_display.clone()]
}

/// The build argument that carries [`GUEST_PACKAGES`]. The Dockerfile must read it, and a unit test holds it to that.
pub(crate) const PACKAGES_BUILD_ARG: &str = "AIR_GUEST_PACKAGES";

/// The platforms a publish builds the tag for, as one image index: an arm64 host and an x86_64 host. The local build
/// is for the engine's own platform only; the publish builds both, so a pull on either kind of host finds its half
/// under the one content tag.
pub(crate) const PUBLISHED_PLATFORMS: [&str; 2] = ["linux/arm64", "linux/amd64"];

/// Whether an engine platform, as `docker version` spells `{{.Server.Os}}/{{.Server.Arch}}`, runs `arch`
/// containers natively. An engine may spell the same architecture the OCI way (`arm64`, `amd64`) or the `uname -m`
/// way (`aarch64`, `x86_64`); both are accepted. Any other platform is emulated or not Linux, and the guest agent
/// and the recorder the controller stages are built for `arch`.
fn runs_natively(arch: GuestArch, platform: &str) -> bool {
    platform
        .strip_prefix("linux/")
        .is_some_and(|engine| engine == arch.oci_arch() || engine == arch.as_str())
}

/// What `docker inspect` says about a worker's container.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum ContainerState {
    /// No container of that name.
    Absent,
    /// Made by `docker create` and never started.
    Created,
    Running,
    /// Stopped, with the exit code of its entrypoint: 0 after a `docker stop`, 1 when `air-display` gave up.
    Exited(i32),
    /// Not running, without an exit code: the Apple `container` word for a container that was created and never
    /// started, and for one that exited. The Docker dialect never gives it.
    Stopped,
    /// Every other word of the engine (`paused`, `restarting`, `removing`, `dead`, and Apple's `stopping` and
    /// `unknown`), kept as the engine said it.
    Other(String),
}

impl ContainerState {
    /// `docker inspect --type container --format {{.State.Status}}/{{.State.ExitCode}}`, parsed. A status this
    /// controller does not act on keeps its word. An answer that is not a lowercase status word, a `/` and an exit
    /// code is no state, and gives `None`: an empty answer, a cut answer, or a word without a code.
    fn parse(answer: &str) -> Option<Self> {
        let (status, code) = answer.trim().split_once('/')?;
        let code = code.parse::<i32>().ok()?;
        if status.is_empty() || !status.bytes().all(|byte| byte.is_ascii_lowercase()) {
            return None;
        }
        Some(match status {
            "created" => Self::Created,
            "running" => Self::Running,
            "exited" => Self::Exited(code),
            _ => Self::Other(status.to_owned()),
        })
    }

    /// `container inspect <name>` of the Apple dialect, parsed: `[0].status.state` of the JSON array. An empty array
    /// is no container. An answer that is no such array, or a state that is not a lowercase word, gives `None`.
    pub(crate) fn parse_apple(answer: &str) -> Option<Self> {
        let parsed: serde_json::Value = serde_json::from_str(answer.trim()).ok()?;
        let entries = parsed.as_array()?;
        let Some(first) = entries.first() else {
            return Some(Self::Absent);
        };
        let status = first.get("status")?;
        let word = status.get("state").unwrap_or(status).as_str()?;
        if word.is_empty() || !word.bytes().all(|byte| byte.is_ascii_lowercase()) {
            return None;
        }
        Some(match word {
            "running" => Self::Running,
            "stopped" => Self::Stopped,
            _ => Self::Other(word.to_owned()),
        })
    }

    /// The word `status` prints for the state.
    pub(crate) fn as_str(&self) -> &str {
        match self {
            Self::Absent => "absent",
            Self::Created => "created",
            Self::Running => "running",
            Self::Exited(_) => "exited",
            Self::Stopped => "stopped",
            Self::Other(word) => word,
        }
    }
}

/// The id of a container in the answer of the Apple `container inspect <name>`: `[0].id`, which is the name the
/// create gave it.
pub(crate) fn apple_container_id(answer: &str) -> Option<String> {
    let parsed: serde_json::Value = serde_json::from_str(answer.trim()).ok()?;
    let id = parsed.as_array()?.first()?.get("id")?.as_str()?;
    (!id.is_empty()).then(|| id.to_owned())
}

/// The revision label in the answer of the Apple `container image inspect <reference>`: the first
/// `[0].variants[].config.config.Labels` that holds [`REVISION_LABEL`], or the empty string, as an image without
/// the label answers in the Docker dialect.
pub(crate) fn apple_image_revision(answer: &str) -> String {
    let parsed: serde_json::Value = serde_json::from_str(answer.trim()).unwrap_or_default();
    parsed
        .as_array()
        .and_then(|images| images.first())
        .and_then(|image| image.get("variants"))
        .and_then(serde_json::Value::as_array)
        .into_iter()
        .flatten()
        .find_map(|variant| variant.pointer("/config/config/Labels")?.get(REVISION_LABEL)?.as_str())
        .unwrap_or_default()
        .to_owned()
}

/// The CLI dialect of the engine of a Docker pool.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Dialect {
    /// The Docker CLI, on the host engine.
    Docker,
    /// The Apple `container` CLI.
    AppleContainer,
}

/// The `docker create` argv a worker's container was made with, and the id the engine gave that container:
/// `<worker>/docker-create.json`.
///
/// The Docker twin of the suspended-state record: the next start compares it with the argv it would create, and a
/// difference means the container declares other shares or another image. The id binds the record to one
/// container. A container of the same name made by hand, or by another controller, has another id, so the record
/// cannot vouch for it. A record written before the id was recorded parses with an empty id and vouches for
/// nothing.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CreateRecord {
    pub schema_version: u32,
    pub worker: String,
    pub argv: Vec<String>,
    #[serde(default)]
    pub container_id: String,
}

/// Where the pool's image came from.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub(crate) enum ImageSource {
    /// Pulled from the registry by its tag, and its revision label said the tag digest.
    Pulled,
    /// Built by this controller from the embedded Dockerfile.
    Built,
}

/// The pool-wide record of the image `ensure_image` last made available: `<runtime root>/docker-image.json`.
///
/// `status` reads it to say `pulled` or `local`, which the engine cannot tell apart: after a pull the remote
/// reference is tagged with the local name, and after a build with a push the local image is tagged with the
/// remote one, so both names exist in both cases. A record about another tag says nothing about this one.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ImageRecord {
    pub schema_version: u32,
    pub tag: String,
    pub source: ImageSource,
}

/// The Docker backend, one of the three a [`Machine`](crate::worker::hypervisor::Machine) is.
///
/// The runner the manager hands over carries `DOCKER_CONFIG` when the backend runs the pinned CLI. So every `docker`
/// command of the backend and of the guest channel finds the pinned `docker-buildx` plugin
/// ([`Docker::install_cli_plugins`]). On the Apple `container` engine the executable is the Apple CLI, and the
/// variable does not apply.
pub(crate) struct Docker {
    settings: Arc<Config>,
    runner: Runner,
    reporter: Reporter,
    /// Resolves the pinned CLI and its plugin when [`Config::docker`] is `None`, with the other pinned tools of the
    /// pool.
    pinned: Arc<PinnedTools>,
    /// The executable every Docker command runs: [`Config::docker`], or the pinned CLI once the gate resolved it. On
    /// the Apple `container` engine it is the real path of [`Config::container`] or of the pinned Apple CLI.
    executable: OnceCell<PathBuf>,
    /// The Apple `container` engine, when [`Config::runs_container_engine`]. `None` for the engine of the host
    /// environment.
    apple: Option<AppleContainer>,
    /// Set once the pinned `docker-buildx` plugin is named in [`Config::docker_config_dir`].
    cli_plugins: OnceCell<()>,
}

impl Docker {
    pub(crate) fn new(
        settings: Arc<Config>,
        runner: Runner,
        reporter: Reporter,
        locks: Arc<LockManager>,
        pinned: Arc<PinnedTools>,
    ) -> Self {
        let executable = OnceCell::new_with(settings.docker.clone());
        let apple = settings
            .runs_container_engine()
            .then(|| AppleContainer::new(Arc::clone(&settings), runner.clone(), reporter.clone(), locks));
        Self {
            settings,
            runner,
            reporter,
            pinned,
            executable,
            apple,
            cli_plugins: OnceCell::new(),
        }
    }

    /// The Apple `container` engine, or `None` on the host engine.
    pub(crate) const fn apple(&self) -> Option<&AppleContainer> {
        self.apple.as_ref()
    }

    /// The dialect of every command of this backend.
    pub(crate) const fn dialect(&self) -> Dialect {
        if self.apple.is_some() {
            Dialect::AppleContainer
        } else {
            Dialect::Docker
        }
    }

    /// The `docker` executable as the head of a host argv, or the empty string before the gate resolved the pinned
    /// CLI: an argv with an empty head is refused rather than spawned.
    ///
    /// Only for host commands that already passed [`Docker::require_available`]. A guest command line resolves the
    /// head itself ([`Machine::guest_argv`](crate::worker::hypervisor::Machine::guest_argv)). The create record leaves
    /// the head out, so a record written before the gate compares the same.
    pub(crate) fn program(&self) -> String {
        self.executable.get().map_or_default(|path| path.to_string_lossy().into_owned())
    }

    /// The `docker` executable as the head of an argv, resolved now when no gate resolved it yet. Memoized, as on
    /// Tart. It refuses `docker_missing` when neither `DOCKER_BIN` nor Bazel names a CLI.
    pub(crate) async fn resolved_program(&self, ctx: &Ctx) -> Result<String, Refusal> {
        Ok(self.resolve_executable(ctx).await?.to_string_lossy().into_owned())
    }

    /// Writes the pinned CLI's real path into the executable cell when [`Config::docker`] named none: the Tart shape
    /// (`Tart::resolve_executable`). The first resolution in a checkout fetches the archive, about 19 MB.
    ///
    /// On the Apple `container` engine the cell holds the real path of the Apple CLI, from `CONTAINER_BIN` or from the
    /// pin, because the CLI finds its plugins and its server from that path. The nameserver is derived with it, so
    /// every argv that names it has it ([`AppleContainer::resolve_nameserver`]).
    async fn resolve_executable(&self, ctx: &Ctx) -> Result<&Path, Refusal> {
        if let Some(apple) = &self.apple {
            let program = self.resolve_apple_executable(ctx, apple).await?;
            apple.resolve_nameserver(ctx).await?;
            return Ok(program);
        }
        self.executable
            .get_or_try_init(|| async {
                let label = docker_cli_label(self.settings.guest_arch);
                let Some(resolved) = self.pinned.path(ctx, PinnedTool::DockerCli).await? else {
                    return Err(docker_missing(format!(
                        "DOCKER_BIN names no Docker CLI and this command has no Bazel to resolve {label}"
                    )));
                };
                real_path(&resolved).map_err(|error| {
                    docker_missing(format!(
                        "the pinned Docker CLI is not on disk at {}: {error}. Fetch it with `./bazel.cmd cquery {label}`.",
                        resolved.display()
                    ))
                })
            })
            .await
            .map(PathBuf::as_path)
    }

    /// The real path of the CLI that `CONTAINER_BIN` names, run as it is, or the CLI of the pin, which runs from a copy
    /// under the runtime root when the pin is on another volume ([`AppleContainer::runnable_pinned_cli`]).
    async fn resolve_apple_executable(&self, ctx: &Ctx, apple: &AppleContainer) -> Result<&Path, Refusal> {
        self.executable
            .get_or_try_init(|| async {
                let (resolved, pinned) = match &self.settings.container {
                    Some(named) => (named.clone(), false),
                    None => (
                        self.pinned.path(ctx, PinnedTool::Container).await?.ok_or_else(|| {
                            container_missing(format!(
                                "CONTAINER_BIN names no Apple container CLI and this command has no Bazel to resolve \
                                 {CONTAINER_LABEL}"
                            ))
                        })?,
                        true,
                    ),
                };
                let real = real_path(&resolved).map_err(|error| {
                    container_missing(format!(
                        "the Apple container CLI is not on disk at {}: {error}; {}",
                        resolved.display(),
                        crate::worker::container::install_remedy(&self.settings)
                    ))
                })?;
                if pinned {
                    apple.runnable_pinned_cli(ctx, &real).await
                } else {
                    Ok(real)
                }
            })
            .await
            .map(PathBuf::as_path)
    }

    fn command(&self, arguments: &[&str]) -> Vec<String> {
        host_argv(self.program(), arguments)
    }

    fn note(&self, worker: Option<&str>, message: String) {
        self.reporter.note(message, worker.map(Scope::worker).as_ref());
    }

    // --- what the machine asks of the backend ------------------------------------------------------------

    /// Refuses unless an engine answers and runs containers of the guest's architecture natively.
    ///
    /// The worker name is ignored, as on Tart: a slot is a name the controller may use, and the first operation on a
    /// free slot creates its container.
    ///
    /// The CLI is resolved first, and only then does `docker version` ask the engine. A missing binary and an engine
    /// that does not answer are both `docker_missing` at [`Exit::UNAVAILABLE`], which is what a caller retries against:
    /// OrbStack that is not started yet is the common case.
    ///
    /// On the Apple `container` engine the gate is [`AppleContainer::ensure_running`]: the server of the login session,
    /// started when it is down, and refused when it belongs to another install of another major version. A host that
    /// cannot run the engine is refused before the CLI is resolved ([`AppleContainer::require_supported_host`]).
    pub(crate) async fn require_available(&self, ctx: &Ctx, _worker: &str) -> Result<(), Refusal> {
        if let Some(apple) = &self.apple {
            apple.require_supported_host()?;
        }
        let program = self.resolve_executable(ctx).await?;
        if let Some(apple) = &self.apple {
            return apple.ensure_running(ctx, program).await;
        }
        self.install_cli_plugins(ctx).await?;
        let argv = self.command(&["version", "--format", "{{.Server.Os}}/{{.Server.Arch}}"]);
        let captured = match self.runner.capture(ctx, &argv, &SpawnOptions::within(DOCKER_VERSION_TIMEOUT)).await {
            Ok(captured) => captured,
            Err(ProcError::SpawnFailed(refusal)) => {
                return Err(docker_missing(format!(
                    "cannot run {}: {}; {}",
                    self.program(),
                    refusal.message,
                    self.install_remedy()
                )));
            }
            Err(ProcError::TimedOut { timeout, .. }) => {
                return Err(docker_missing(format!(
                    "{} version did not answer within {} s; {}",
                    self.program(),
                    timeout.as_secs(),
                    self.engine_remedy()
                )));
            }
            Err(other) => return Err(other.into()),
        };
        // A CLI that cannot run is a missing CLI here. A CLI that a signal ended, or that printed no
        // `<os>/<arch>`, gave no answer, and an empty answer is no other architecture.
        if captured.probe_exit() == ProbeExit::Killed {
            return Err(probe_unanswered(&argv, &captured, ProbeOutput::Quoted));
        }
        if captured.exit_code != 0 {
            return Err(docker_missing(format!(
                "{} version exited with {}: {}; {}",
                self.program(),
                captured.exit_code,
                captured.stderr.trim(),
                self.engine_remedy()
            )));
        }
        let platform = captured.stdout.trim();
        if !platform
            .split_once('/')
            .is_some_and(|(os, arch)| !os.is_empty() && !arch.is_empty())
        {
            return Err(probe_unanswered(&argv, &captured, ProbeOutput::Quoted));
        }
        let arch = self.settings.guest_arch;
        if runs_natively(arch, platform) {
            return Ok(());
        }
        Err(unsupported(format!(
            "the Docker engine runs {platform:?} containers; a Docker worker runs this host's own architecture, \
             linux/{}, because the guest agent and the trace recorder are built for it",
            arch.oci_arch()
        )))
    }

    /// Whether the engine runs and answers, asked without a start of the engine: the question of a command that must
    /// not start one, such as `pool stop`, `pool gc` or a lease release.
    ///
    /// The engine of the host environment passes the whole gate, so the host commands that follow have their head. The
    /// Apple `container` engine answers from `system status`, and a server that is down is not started.
    pub(crate) async fn reach_engine(&self, ctx: &Ctx) -> Result<bool, Refusal> {
        if let Some(apple) = &self.apple {
            let program = self.resolve_executable(ctx).await?;
            return apple.is_running(ctx, program).await;
        }
        self.require_available(ctx, "").await?;
        Ok(true)
    }

    /// Stops and deletes the builder VM of the Apple `container` engine, when its server runs: the part of `pool
    /// recycle all` that this engine has. A server that is down is not started, and the host engine does nothing.
    pub(crate) async fn delete_builder(&self, ctx: &Ctx) -> Result<(), Refusal> {
        let Some(apple) = &self.apple else {
            return Ok(());
        };
        if !self.reach_engine(ctx).await? {
            return Ok(());
        }
        let program = self.resolve_executable(ctx).await?;
        apple.delete_builder(ctx, program).await
    }

    /// Whether the worker's container is down, asked through [`Docker::reach_engine`] and never with a change to the
    /// engine: the question of a lease release.
    ///
    /// The engine is reached first because a standalone `lease release` is the first command of its process, so no
    /// gate has resolved the CLI that `docker inspect` needs. An Apple `container` server that does not run holds no
    /// running container, so its worker is down without an `inspect`. A CLI that cannot be resolved is
    /// `docker_missing`.
    pub(crate) async fn stopped(&self, ctx: &Ctx, worker: &str) -> Result<bool, Refusal> {
        Ok(!self.reach_engine(ctx).await? || !self.running(ctx, worker).await?)
    }

    /// Names the pinned `docker-buildx` plugin to the pinned CLI, once, on every engine. A CLI that `DOCKER_BIN` names
    /// is the operator's, with its own plugins, and nothing is done for it.
    ///
    /// `<runtime root>/docker-config/config.json` gets `"cliPluginsExtraDirs": ["<directory of docker-buildx>"]`, and
    /// the manager's runner carries `DOCKER_CONFIG=<runtime root>/docker-config`. The key is merged into the file: every
    /// other key stays, such as the `auths` of a `docker login`. A file that is not a JSON object is replaced, and a
    /// note says so.
    ///
    /// The static macOS CLI ships no plugin, and the image build needs BuildKit (`COPY --chmod`), so `docker build`
    /// and the publish need the plugin. The directory is the one Bazel downloaded the plugin to, where the file is
    /// named `docker-buildx`, as the CLI requires.
    ///
    /// The pinned CLI then reads this directory and not `~/.docker/config.json`. So a publish (`AIR_VM_DOCKER_PUSH`)
    /// needs a login into this directory first: `DOCKER_CONFIG=<runtime root>/docker-config docker login <registry>`.
    async fn install_cli_plugins(&self, ctx: &Ctx) -> Result<(), Refusal> {
        if self.settings.docker.is_some() {
            return Ok(());
        }
        self.cli_plugins
            .get_or_try_init(|| async {
                let label = docker_buildx_label(self.settings.guest_arch);
                let Some(plugin) = self.pinned.path(ctx, PinnedTool::DockerBuildx).await? else {
                    return Err(docker_missing(format!(
                        "this command has no Bazel to resolve {label}, the pinned docker-buildx plugin of the pinned \
                         Docker CLI; name another CLI in DOCKER_BIN"
                    )));
                };
                if !plugin.is_file() {
                    return Err(docker_missing(format!(
                        "the pinned docker-buildx plugin is not on disk at {}. Fetch it with `./bazel.cmd cquery \
                         {label}`.",
                        plugin.display()
                    )));
                }
                let directory = plugin.parent().unwrap_or(Path::new("")).to_owned();
                let config = self.settings.docker_config_dir();
                std::fs::create_dir_all(&config).or_refuse("state_write_failed", Exit::FAILURE, || {
                    format!("cannot create the Docker configuration directory {}", config.display())
                })?;
                let path = config.join("config.json");
                let existing = std::fs::read(&path).ok();
                let (merged, replaced) = with_cli_plugin_directory(existing.as_deref(), &directory);
                if replaced {
                    self.note(
                        None,
                        format!(
                            "{} is not a JSON object; replacing it with one that names the pinned docker-buildx",
                            path.display()
                        ),
                    );
                }
                write_json_line(&path, &merged, "the Docker CLI configuration")
            })
            .await
            .map(drop)
    }

    /// What `docker_missing` tells the operator to do when the CLI does not run. The pinned CLI names its label, as
    /// `tart_missing` does. A Linux or a Windows host has no pinned CLI, so there the remedy is an installation.
    fn install_remedy(&self) -> String {
        if self.apple.is_some() {
            return crate::worker::container::install_remedy(&self.settings);
        }
        if self.settings.docker.is_none() {
            let label = docker_cli_label(self.settings.guest_arch);
            return format!(
                "the pinned CLI is {label}; fetch it with `./bazel.cmd cquery {label}`, or name another CLI in \
                 DOCKER_BIN"
            );
        }
        format!(
            "install a Docker engine (OrbStack, Docker Desktop, or Docker Engine on Linux) or name its CLI in DOCKER_BIN{}",
            self.unset_engine_remedy()
        )
    }

    /// Whether the worker's container runs. A container that does not exist is not running, and is no error.
    ///
    /// Read from the status word and not from `.State.Running`: the engine says `true` there for a paused
    /// container, which answers no `docker exec`. A paused container is not running for this controller.
    pub(crate) async fn running(&self, ctx: &Ctx, worker: &str) -> Result<bool, Refusal> {
        Ok(self.state(ctx, worker).await? == ContainerState::Running)
    }

    /// The full id of the worker's container, or `None` when the engine has no container of that name.
    ///
    /// The Apple dialect reads `[0].id` of the JSON, which is the name the create gave the container.
    pub(crate) async fn container_id(&self, ctx: &Ctx, worker: &str) -> Result<Option<String>, Refusal> {
        const FORMAT: &str = "{{.Id}}";
        let Some(captured) = self.inspect(ctx, worker, FORMAT).await? else {
            return Ok(None);
        };
        match self.dialect() {
            Dialect::Docker => Ok(Some(captured.stdout.trim().to_owned())),
            Dialect::AppleContainer => apple_container_id(&captured.stdout)
                .map(Some)
                .ok_or_else(|| probe_unanswered(&self.inspect_argv(worker, FORMAT), &captured, ProbeOutput::Quoted)),
        }
    }

    /// What the engine says about the worker's container: [`ContainerState::Absent`] when the engine has no container
    /// of that name, which [`Docker::inspect`] tells. An answer that is not a `<status>/<exit code>` is the refusal
    /// `probe_unanswered`, never a state.
    ///
    /// Every `inspect` of a worker says `--type container`. Without it the engine answers for any object of that
    /// name, and an image, a volume or a network called like the worker would read as a container.
    pub(crate) async fn state(&self, ctx: &Ctx, worker: &str) -> Result<ContainerState, Refusal> {
        const FORMAT: &str = "{{.State.Status}}/{{.State.ExitCode}}";
        let Some(captured) = self.inspect(ctx, worker, FORMAT).await? else {
            return Ok(ContainerState::Absent);
        };
        let parsed = match self.dialect() {
            Dialect::Docker => ContainerState::parse(&captured.stdout),
            Dialect::AppleContainer => ContainerState::parse_apple(&captured.stdout),
        };
        parsed.ok_or_else(|| probe_unanswered(&self.inspect_argv(worker, FORMAT), &captured, ProbeOutput::Quoted))
    }

    /// `docker inspect --type container --format <format>` of the worker's container: the capture of an answer, or
    /// `None` when the engine has no container of that name. [`Docker::require_available`] already proved that the
    /// engine answers.
    ///
    /// The engine tells a missing name with its own nonzero exit ([`ProbeExit::Negative`]). An exit 0 with nothing
    /// printed, a CLI that cannot run, and a CLI that a signal ended are the refusal `probe_unanswered`. A timeout is
    /// the refusal of the runner.
    async fn inspect(&self, ctx: &Ctx, worker: &str, format: &str) -> Result<Option<Captured>, Refusal> {
        let argv = self.inspect_argv(worker, format);
        let captured = self.runner.capture(ctx, &argv, &SpawnOptions::within(DOCKER_QUERY_TIMEOUT)).await?;
        match captured.probe_exit() {
            ProbeExit::Answered if !captured.stdout.trim().is_empty() => Ok(Some(captured)),
            ProbeExit::Negative => Ok(None),
            ProbeExit::Answered | ProbeExit::CannotRun | ProbeExit::Killed => Err(probe_unanswered(&argv, &captured, ProbeOutput::Quoted)),
        }
    }

    /// The Apple dialect has no `--type` and no `--format`: `container inspect` names containers only, and answers
    /// JSON, which the caller parses.
    fn inspect_argv(&self, worker: &str, format: &str) -> Vec<String> {
        match self.dialect() {
            Dialect::Docker => self.command(&["inspect", "--type", "container", "--format", format, worker]),
            Dialect::AppleContainer => self.command(&["inspect", worker]),
        }
    }

    // --- the image ---------------------------------------------------------------------------------------

    /// The image every worker of this checkout runs: `<AIR_VM_DOCKER_IMAGE>:<12 hex digits>`.
    pub(crate) fn image_tag(&self) -> String {
        tag_for(
            &self.settings.docker_image,
            DOCKERFILE,
            ENTRYPOINT,
            &self.settings.docker_base_image,
            GUEST_PACKAGES,
        )
    }

    /// `docker build` of the image tag for the engine's own platform, with the pinned base, the package list and
    /// the tag digest as build arguments.
    ///
    /// The Apple dialect builds in the builder VM, and a build without `-c`, `-m` and `--dns` makes that VM again with
    /// 2 CPUs, 2 GiB and no nameserver. So every build names all three ([`Docker::apple_builder_arguments`]), and
    /// `--progress plain`, because a quiet build hung twice on 2026-10-09.
    pub(crate) fn build_argv(&self, tag: &str, context: &Path) -> Vec<String> {
        let mut argv = match self.dialect() {
            Dialect::Docker => self.command(&["build", "--tag", tag]),
            Dialect::AppleContainer => {
                let mut argv = self.command(&["build"]);
                argv.extend(self.apple_builder_arguments());
                argv.extend(["-t".to_owned(), tag.to_owned()]);
                argv
            }
        };
        argv.extend(self.build_arguments(tag));
        argv.push(context.to_string_lossy().into_owned());
        argv
    }

    /// The builder arguments of every Apple build: the plain progress, the CPUs of a worker, [`BUILDER_MEMORY`] and the
    /// nameserver.
    fn apple_builder_arguments(&self) -> Vec<String> {
        let nameserver = self.apple.as_ref().map_or("", AppleContainer::nameserver);
        [
            "--progress",
            "plain",
            "-c",
            &self.settings.vm_cpu.to_string(),
            "-m",
            BUILDER_MEMORY,
            "--dns",
            nameserver,
        ]
        .map(str::to_owned)
        .to_vec()
    }

    /// `docker buildx build --push` of the registry reference for every platform of [`PUBLISHED_PLATFORMS`], from
    /// the same context and build arguments as the local build. BuildKit shares the layers of the engine's own
    /// platform with the local build, and builds the other platform under the engine's emulation. No provenance
    /// attestation: it adds an `unknown/unknown` manifest per platform to the index, which older clients list as a
    /// platform, and the tag digest is the provenance this controller reads.
    ///
    /// The Docker dialect only: the Apple dialect publishes the image archive to the file mirror
    /// ([`Docker::save_argv`], [`Docker::upload_argv`]).
    pub(crate) fn publish_argv(&self, tag: &str, remote: &str, context: &Path) -> Vec<String> {
        self.publish_argv_of(remote, self.build_arguments(tag), context)
    }

    /// [`Docker::publish_argv`] of an image with the `--build-arg` pairs `build_arguments`.
    fn publish_argv_of(&self, remote: &str, build_arguments: Vec<String>, context: &Path) -> Vec<String> {
        let platforms = PUBLISHED_PLATFORMS.join(",");
        let mut argv = self.command(&[
            "buildx",
            "build",
            "--platform",
            &platforms,
            "--provenance=false",
            "--push",
            "--tag",
            remote,
        ]);
        argv.extend(build_arguments);
        argv.push(context.to_string_lossy().into_owned());
        argv
    }

    /// The `--build-arg` pairs every build of the tag passes: the base pin, the package list and the tag digest.
    fn build_arguments(&self, tag: &str) -> Vec<String> {
        vec![
            "--build-arg".to_owned(),
            format!("{BASE_BUILD_ARG}={}", self.settings.docker_base_image),
            "--build-arg".to_owned(),
            format!("{PACKAGES_BUILD_ARG}={}", GUEST_PACKAGES.join(" ")),
            "--build-arg".to_owned(),
            format!("{REVISION_BUILD_ARG}={}", tag_digest(tag)),
        ]
    }

    /// The registry reference of the image tag `<repository>:<digest>`, `<registry>/<repository>:<digest>`, or `None`
    /// when the registry is off. The digest is the whole pin: the same tag names the same bytes at the registry and
    /// on the engine.
    pub(crate) fn remote_reference(&self, tag: &str) -> Option<String> {
        self.settings
            .docker_registry
            .as_ref()
            .map(|registry| registry_reference(registry, tag))
    }

    /// `docker pull` of a registry reference. The Docker dialect only: the Apple dialect pulls from the file mirror.
    pub(crate) fn pull_argv(&self, remote: &str) -> Vec<String> {
        self.command(&["pull", remote])
    }

    /// The URL of the image archive of the tag on the file mirror, or `None` when the mirror is off:
    /// `<mirror>/<repository>/<digest>-linux-<arch>.tar`. The Apple dialect pulls it and publishes it.
    pub(crate) fn mirror_url(&self, tag: &str) -> Option<String> {
        self.settings
            .image_mirror
            .as_ref()
            .map(|mirror| format!("{mirror}/{}/{}", self.settings.docker_image, self.archive_name(tag)))
    }

    /// The file name of the image archive of the tag, the last part of [`Docker::mirror_url`].
    fn archive_name(&self, tag: &str) -> String {
        format!("{}-linux-{}.tar", tag_digest(tag), self.settings.guest_arch.oci_arch())
    }

    /// The directory of one image digest under the runtime root: the build context, and the image archive of a pull.
    fn digest_directory(&self, tag: &str) -> PathBuf {
        self.settings.runtime_root.join("docker-context").join(tag_digest(tag))
    }

    /// The download of the image archive with the host `curl`. `--fail` makes an HTTP error an exit of `curl`, and the
    /// error text goes to the pull log.
    pub(crate) fn download_argv(&self, url: &str, archive: &Path) -> Vec<String> {
        let archive = archive.to_string_lossy();
        [
            self.settings.host_curl.as_str(),
            "--fail",
            "--silent",
            "--show-error",
            "--location",
            "--output",
            &archive,
            url,
        ]
        .map(str::to_owned)
        .to_vec()
    }

    /// `image load` of a downloaded image archive. The image gets the reference name it was saved under, the tag.
    pub(crate) fn load_argv(&self, archive: &Path) -> Vec<String> {
        self.command(&["image", "load", "-i", &archive.to_string_lossy()])
    }

    /// `image save` of the tag for the platform of the host, into an OCI archive.
    pub(crate) fn save_argv(&self, tag: &str, archive: &Path) -> Vec<String> {
        self.command(&[
            "image",
            "save",
            "--platform",
            &format!("linux/{}", self.settings.guest_arch.oci_arch()),
            "-o",
            &archive.to_string_lossy(),
            tag,
        ])
    }

    /// The upload of the image archive with the host `curl`, an HTTP PUT. The authorization header is in a private
    /// file, so the token is never in an argv.
    pub(crate) fn upload_argv(&self, archive: &Path, header: &Path, url: &str) -> Vec<String> {
        let archive = archive.to_string_lossy();
        let header = format!("@{}", header.display());
        [
            self.settings.host_curl.as_str(),
            "--fail",
            "--silent",
            "--show-error",
            "--upload-file",
            &archive,
            "--header",
            &header,
            url,
        ]
        .map(str::to_owned)
        .to_vec()
    }

    /// The token of an upload to the file mirror. A publish on the Apple `container` engine without it is refused
    /// `image_mirror_token_missing`, before the build.
    fn mirror_token(&self) -> Result<&Secret, Refusal> {
        self.settings.image_mirror_token.as_ref().ok_or_else(|| {
            Refusal::new(
                "image_mirror_token_missing",
                Exit::USAGE,
                "AIR_VM_DOCKER_PUSH asks for a publish, and the Apple container engine uploads the image archive to \
                 AIR_VM_IMAGE_MIRROR with the bearer token AIR_VM_IMAGE_MIRROR_TOKEN, which is not set",
            )
        })
    }

    /// `docker image inspect` that prints the revision label of an image, and nothing else. The Apple dialect answers
    /// the whole JSON, and [`Docker::revision_of`] reads the label from it.
    pub(crate) fn revision_argv(&self, reference: &str) -> Vec<String> {
        match self.dialect() {
            Dialect::Docker => self.command(&["image", "inspect", "--format", &revision_format(), reference]),
            Dialect::AppleContainer => self.command(&["image", "inspect", reference]),
        }
    }

    /// The revision label in the answer of [`Docker::revision_argv`].
    fn revision_of(&self, answer: &str) -> String {
        match self.dialect() {
            Dialect::Docker => answer.trim().to_owned(),
            Dialect::AppleContainer => apple_image_revision(answer),
        }
    }

    /// The record of where the pool's image came from, or `None` for every kind of wrong: absent, unparseable,
    /// another schema.
    pub(crate) fn read_image_record(&self) -> Option<ImageRecord> {
        let record: ImageRecord = read_json_record(&self.settings.docker_image_record_path()).ok().flatten()?;
        (record.schema_version == SCHEMA_VERSION).then_some(record)
    }

    fn write_image_record(&self, tag: &str, source: ImageSource) -> Result<(), Refusal> {
        write_json_line(
            &self.settings.docker_image_record_path(),
            &ImageRecord {
                schema_version: SCHEMA_VERSION,
                tag: tag.to_owned(),
                source,
            },
            "the image record",
        )
    }

    /// Tells whether the engine has the image `tag`.
    ///
    /// `docker image inspect` exits 0 for a known image and 1 for an unknown one. Every exit of the CLI itself that is
    /// not 0 counts as absent ([`ProbeExit::Negative`]), because the next `docker build` then names the real problem
    /// in its log. A missing binary is still a refusal, as for every other Docker command, and a CLI that cannot run
    /// or that a signal ended is the refusal `probe_unanswered`: it did not say that the image is absent.
    pub(crate) async fn image_present(&self, ctx: &Ctx, tag: &str) -> Result<bool, Refusal> {
        let argv = self.command(&["image", "inspect", tag]);
        let inspected = self.runner.capture(ctx, &argv, &SpawnOptions::within(DOCKER_QUERY_TIMEOUT)).await?;
        match inspected.probe_exit() {
            ProbeExit::Answered => Ok(true),
            ProbeExit::Negative => Ok(false),
            ProbeExit::CannotRun | ProbeExit::Killed => Err(probe_unanswered(&argv, &inspected, ProbeOutput::Quoted)),
        }
    }

    /// Makes the image tag available on the engine and answers it: present, else pulled, else built.
    ///
    /// A pull is tried whenever a registry is configured, and a pull that fails, or hands over an image whose
    /// revision label is not the tag digest, is a note and a build, not a refusal: an unreachable registry must not
    /// stop a start that can build. The first build installs the guest packages over the base and takes minutes;
    /// after that `image inspect` answers and nothing is pulled or built. Every log is kept on failure, because a
    /// failure is when someone reads it.
    ///
    /// With `AIR_VM_DOCKER_PUSH` the operator wants the registry to hold what this checkout builds, so the
    /// controller builds whether or not the engine has the tag, never pulls, and publishes the tag for every
    /// platform of [`PUBLISHED_PLATFORMS`] after the build.
    ///
    /// The Apple dialect pulls the image archive from the file mirror, and publishes the archive of the platform of
    /// the host there. Its publish needs the mirror token, and a missing token is refused before the build. After a
    /// build and its publish it stops the builder VM ([`AppleContainer::stop_builder`]). A stop that fails is a note,
    /// because the image is ready.
    pub(crate) async fn ensure_image(&self, ctx: &Ctx) -> Result<String, Refusal> {
        let tag = self.image_tag();
        if self.settings.docker_push && self.dialect() == Dialect::AppleContainer {
            self.mirror_token()?;
        }
        if !self.settings.docker_push {
            if self.image_present(ctx, &tag).await? {
                return Ok(tag);
            }
            if self.pull(ctx, &tag).await? {
                self.write_image_record(&tag, ImageSource::Pulled)?;
                return Ok(tag);
            }
        }
        let context = self.write_build_context(&tag)?;
        let log = self.settings.docker_build_log_path();
        remove_if_present(&log)?;
        self.note(
            None,
            format!(
                "building the Docker image {tag}; the first build installs the guest packages and takes minutes \
                 (log: {})",
                log.display()
            ),
        );
        self.build_into_log(ctx, &self.build_argv(&tag, &context), &log).await?;
        self.write_image_record(&tag, ImageSource::Built)?;
        if self.settings.docker_push {
            self.publish(ctx, &tag, &context).await?;
        }
        if let Some(apple) = &self.apple {
            let program = self.resolve_executable(ctx).await?;
            if let Err(refusal) = apple.stop_builder(ctx, program).await {
                self.note(None, format!("cannot stop the builder after the build: {}", refusal.message));
            }
        }
        Ok(tag)
    }

    /// Runs the image build `argv` with its output in `log`. A build that exits is `docker_build_failed`, and the
    /// refusal names the log.
    async fn build_into_log(&self, ctx: &Ctx, argv: &[String], log: &Path) -> Result<(), Refusal> {
        self.runner
            .checked_to_file(ctx, argv, log, &log_options(DOCKER_BUILD_TIMEOUT))
            .await
            .map_err(|error| match error {
                ProcError::Exited { refusal, .. } => Refusal::new(
                    "docker_build_failed",
                    refusal.exit,
                    format!("{}; the build log is {}", refusal.message, log.display()),
                ),
                other => other.into(),
            })?;
        Ok(())
    }

    /// Pulls the tag in the dialect of the engine: from the registry in the Docker dialect, from the file mirror in
    /// the Apple one. Answers whether the engine now has the tag. A source that is off pulls nothing.
    async fn pull(&self, ctx: &Ctx, tag: &str) -> Result<bool, Refusal> {
        match self.dialect() {
            Dialect::Docker => match self.remote_reference(tag) {
                Some(remote) => {
                    self.pull_from_registry(ctx, tag, &remote, &self.settings.docker_pull_log_path())
                        .await
                }
                None => Ok(false),
            },
            Dialect::AppleContainer => match self.mirror_url(tag) {
                Some(url) => self.pull_from_mirror(ctx, tag, &url).await,
                None => Ok(false),
            },
        }
    }

    /// Pulls `remote` with its output in `log`, checks its revision label against the tag digest, and tags it with
    /// the local name. Answers whether the engine now has the local tag.
    ///
    /// `false` is a pull that failed, or an image that does not say the digest, and both leave a note: the failed
    /// pull names its log, and the mismatch (`docker_image_mismatch`) names both digests and is removed from the
    /// engine, so no later `image inspect` finds it. A refusal is a host problem, a missing CLI or an interrupt.
    async fn pull_from_registry(&self, ctx: &Ctx, tag: &str, remote: &str, log: &Path) -> Result<bool, Refusal> {
        remove_if_present(log)?;
        self.note(None, format!("pulling the Docker image {remote} (log: {})", log.display()));
        if !self.fetch_into_log(ctx, &self.pull_argv(remote), log).await? {
            return Ok(false);
        }
        if !self.revision_matches(ctx, tag, remote, remote).await? {
            return Ok(false);
        }
        self.checked(ctx, &["tag", remote, tag], DOCKER_QUERY_TIMEOUT).await?;
        Ok(true)
    }

    /// Runs the pull or the download `argv` with its output in the pull `log`, and answers whether it succeeded. A
    /// fetch that exited with an error is a note that names the log, and the caller builds the image instead.
    async fn fetch_into_log(&self, ctx: &Ctx, argv: &[String], log: &Path) -> Result<bool, Refusal> {
        match self.runner.checked_to_file(ctx, argv, log, &log_options(DOCKER_PULL_TIMEOUT)).await {
            Ok(_) => Ok(true),
            Err(ProcError::Exited { refusal, .. }) => {
                self.note(
                    None,
                    format!("{}; building the image instead; the pull log is {}", refusal.message, log.display()),
                );
                Ok(false)
            }
            Err(other) => Err(other.into()),
        }
    }

    /// Downloads the image archive of the tag from `url` with the host `curl`, loads it with `image load`, and checks
    /// the revision label of the loaded tag against the tag digest. Answers whether the engine now has the tag.
    ///
    /// The archive goes into the directory of the digest under the runtime root, and is removed after a load. A
    /// download that fails is a note and a build, as a failed registry pull is. A tag that nobody published yet is
    /// the ordinary case: the mirror answers 404. The pull log keeps what `curl` said. A load that fails, an archive
    /// that holds no image of the tag, and a label that is not the digest are a note and a build too.
    async fn pull_from_mirror(&self, ctx: &Ctx, tag: &str, url: &str) -> Result<bool, Refusal> {
        let log = self.settings.docker_pull_log_path();
        remove_if_present(&log)?;
        let directory = self.digest_directory(tag);
        std::fs::create_dir_all(&directory).or_refuse("state_write_failed", Exit::FAILURE, || {
            format!("cannot create the image directory {}", directory.display())
        })?;
        let archive = directory.join(self.archive_name(tag));
        remove_if_present(&archive)?;
        self.note(None, format!("downloading the Docker image archive {url} (log: {})", log.display()));
        if !self.fetch_into_log(ctx, &self.download_argv(url, &archive), &log).await? {
            return Ok(false);
        }
        let loaded = self
            .runner
            .checked(ctx, &self.load_argv(&archive), &SpawnOptions::within(IMAGE_ARCHIVE_TIMEOUT))
            .await;
        remove_if_present(&archive)?;
        match loaded {
            Ok(_) => {}
            Err(ProcError::Exited { refusal, .. }) => {
                self.note(None, format!("{}; building the image instead", refusal.message));
                return Ok(false);
            }
            Err(other) => return Err(other.into()),
        }
        if !self.image_present(ctx, tag).await? {
            self.note(
                None,
                format!("docker_image_mismatch: the archive {url} loaded no image {tag}; building the image instead"),
            );
            return Ok(false);
        }
        self.revision_matches(ctx, tag, tag, &format!("{tag} from {url}")).await
    }

    /// Whether the revision label of `reference` is the digest of the tag. An image whose label is another one leaves
    /// the note `docker_image_mismatch`, which names both digests, and is removed from the engine, so no later
    /// `image inspect` finds it. `source` names the image in the note.
    async fn revision_matches(&self, ctx: &Ctx, tag: &str, reference: &str, source: &str) -> Result<bool, Refusal> {
        let revision = self
            .runner
            .checked(ctx, &self.revision_argv(reference), &SpawnOptions::within(DOCKER_QUERY_TIMEOUT))
            .await?;
        let digest = tag_digest(tag);
        let said = self.revision_of(&revision.stdout);
        if said == digest {
            return Ok(true);
        }
        self.note(
            None,
            format!(
                "docker_image_mismatch: the pulled image {source} says revision {said:?} and the tag digest is \
                 {digest}; removing it and building the image instead"
            ),
        );
        let remove = match self.dialect() {
            Dialect::Docker => ["image", "rm", reference],
            Dialect::AppleContainer => ["image", "delete", reference],
        };
        self.checked(ctx, &remove, DOCKER_REMOVE_TIMEOUT).await?;
        Ok(false)
    }

    /// Publishes the tag in the dialect of the engine: to the registry in the Docker dialect, to the file mirror in the
    /// Apple one. A source that is off publishes nothing; the settings refuse a push to a source that is off.
    async fn publish(&self, ctx: &Ctx, tag: &str, context: &Path) -> Result<(), Refusal> {
        match self.dialect() {
            Dialect::Docker => match self.remote_reference(tag) {
                Some(remote) => {
                    let argv = self.publish_argv(tag, &remote, context);
                    self.publish_to_registry(ctx, &remote, &argv, &self.settings.docker_push_log_path())
                        .await
                }
                None => Ok(()),
            },
            Dialect::AppleContainer => match self.mirror_url(tag) {
                Some(url) => self.publish_to_mirror(ctx, tag, &url, context).await,
                None => Ok(()),
            },
        }
    }

    /// Runs the publish `argv`, which builds an image for every published platform and pushes the index as `remote`,
    /// with its output in `log`. A failure is `docker_push_failed`: the operator asked for the publish, so a publish
    /// that did not happen is not a build that succeeded.
    async fn publish_to_registry(&self, ctx: &Ctx, remote: &str, argv: &[String], log: &Path) -> Result<(), Refusal> {
        remove_if_present(log)?;
        self.note(
            None,
            format!(
                "publishing the Docker image {remote} for {}; the other platform builds under emulation and takes \
                 minutes (log: {})",
                PUBLISHED_PLATFORMS.join(" and "),
                log.display()
            ),
        );
        self.runner
            .checked_to_file(ctx, argv, log, &log_options(DOCKER_PUBLISH_TIMEOUT))
            .await
            .map_err(|error| push_failed(error, log))
            .map(drop)
    }

    /// Saves the tag for the platform of the host into an OCI archive in the build context, and uploads it to `url`
    /// with an HTTP PUT. The archive is removed after the upload. A failure is `docker_push_failed`.
    ///
    /// The engine saves one platform, so a host publishes its own platform only. The authorization header is in a
    /// private file beside the archive, removed after the upload, so the token is never in an argv.
    async fn publish_to_mirror(&self, ctx: &Ctx, tag: &str, url: &str, context: &Path) -> Result<(), Refusal> {
        let token = self.mirror_token()?;
        let log = self.settings.docker_push_log_path();
        remove_if_present(&log)?;
        let archive = context.join(self.archive_name(tag));
        remove_if_present(&archive)?;
        self.note(
            None,
            format!(
                "publishing the Docker image {tag} to {url} for linux/{} only, the platform of this host (log: {})",
                self.settings.guest_arch.oci_arch(),
                log.display()
            ),
        );
        self.runner
            .checked(ctx, &self.save_argv(tag, &archive), &SpawnOptions::within(IMAGE_ARCHIVE_TIMEOUT))
            .await
            .map_err(|error| push_failed(error, &log))?;
        let uploaded = self.upload(ctx, &archive, url, token, &log).await;
        let removed = remove_if_present(&archive);
        uploaded.and(removed)
    }

    /// The HTTP PUT of the archive to `url`, with `Authorization: Bearer <token>` read by `curl` from a private file.
    async fn upload(&self, ctx: &Ctx, archive: &Path, url: &str, token: &Secret, log: &Path) -> Result<(), Refusal> {
        let directory = archive.parent().unwrap_or_else(|| Path::new("."));
        let failed = || format!("cannot write the authorization header file in {}", directory.display());
        let mut header = private_temporary(directory, "mirror-authorization").or_refuse("state_write_failed", Exit::FAILURE, failed)?;
        writeln!(header, "Authorization: Bearer {}", token.expose())
            .and_then(|()| header.flush())
            .or_refuse("state_write_failed", Exit::FAILURE, failed)?;
        let uploaded = self
            .runner
            .checked_to_file(
                ctx,
                &self.upload_argv(archive, header.path(), url),
                log,
                &log_options(DOCKER_PUBLISH_TIMEOUT),
            )
            .await;
        // The drop removes the header file.
        drop(header);
        uploaded.map_err(|error| push_failed(error, log)).map(drop)
    }

    /// Writes the Dockerfile and the entrypoint into a fresh build context under the runtime root, one directory per
    /// image digest. Fresh, so a context left by an interrupted build cannot add a file the digest does not cover.
    fn write_build_context(&self, tag: &str) -> Result<PathBuf, Refusal> {
        // The Dockerfile sets the mode of the entrypoint with `COPY --chmod`, so the file here needs none. A Windows
        // host has no mode to give it.
        self.fresh_build_context(tag, &[("Dockerfile", DOCKERFILE), ("air-display", ENTRYPOINT)])
    }

    /// Writes `files`, each a name and its text, into a fresh build context of the image digest of `tag` under the
    /// runtime root, and answers the context.
    fn fresh_build_context(&self, tag: &str, files: &[(&str, &str)]) -> Result<PathBuf, Refusal> {
        let context = self.digest_directory(tag);
        let failed = || format!("cannot write the Docker build context {}", context.display());
        match std::fs::remove_dir_all(&context) {
            Ok(()) => {}
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => return Err(state_write_failed(format!("{}: {error}", failed()))),
        }
        std::fs::create_dir_all(&context).or_refuse("state_write_failed", Exit::FAILURE, failed)?;
        for (name, text) in files {
            std::fs::write(context.join(name), text).or_refuse("state_write_failed", Exit::FAILURE, failed)?;
        }
        Ok(context)
    }

    // --- the container -----------------------------------------------------------------------------------

    /// The `--mount` pairs that bind the read-only shares at the guest paths the parity script expects.
    ///
    /// The third renderer of [`SharedFolder`], beside Tart's `--dir=` and Parallels' `--shf-host-add`. Pure, as on
    /// Tart: the shares are arguments of a container that does not exist yet. `--mount` and not `-v`, because the
    /// `-v` grammar splits at `:`, and a Windows host path starts with `C:`. The `--mount` grammar is one CSV
    /// record of `key=value` fields, so a host path with a `,`, a `"` or a `=` could change the record; it is
    /// refused, and an empty path, which would mean the host paths were never resolved, is refused with it.
    pub(crate) fn share_arguments(shares: &[SharedFolder], settings: &Config) -> Result<Vec<String>, Refusal> {
        let mut arguments = Vec::with_capacity(shares.len() * 2);
        for share in shares {
            let Some(path) = share
                .path
                .to_str()
                .filter(|path| !path.is_empty() && !path.contains([',', '"', '=']))
            else {
                return Err(Refusal::new(
                    "unsafe_share_path",
                    Exit::DATA_ERR,
                    format!(
                        "Docker cannot bind the {} share for {:?}: its --mount grammar is one CSV record, so the \
                         host path must be non-empty and free of ',', '\"' and '='",
                        share.name,
                        share.path.display().to_string()
                    ),
                ));
            };
            let read_only = if share.mode == SHARE_MODE { ",readonly" } else { "" };
            arguments.push("--mount".to_owned());
            arguments.push(format!(
                "type=bind,source={path},target={}{read_only}",
                share_mount_path(settings, &share.name)
            ));
        }
        Ok(arguments)
    }

    /// The named volume that holds a worker's `WorkerData`.
    pub(crate) fn volume_name(worker: &str) -> String {
        format!("air-{worker}-data")
    }

    /// The whole `docker create` argv for one worker.
    ///
    /// `--init` makes Docker's init process pid 1, so `docker stop` is one SIGTERM that it forwards to `air-display`.
    /// `--shm-size 2g` because the IDE's JCEF needs more `/dev/shm` than the engine default of 64 MB; OrbStack
    /// already gives more, and other engines do not. No `--memory`: one container shares the engine VM, and a limit
    /// here would be a second memory budget nothing measures yet. The display is passed so the entrypoint starts
    /// the X server on the display the IDE is told to use.
    ///
    /// The Apple dialect has no `--hostname`, because the hostname is the container name. Each container is a VM of its
    /// own, so it takes `-m` ([`Config::vm_memory_mib`]) and `-c` ([`Config::vm_cpu`]), and the network of
    /// [`AppleContainer::network_arguments`]. It also declares the socket and the inbox of
    /// [`ContainerChannel`](crate::worker::channel::ContainerChannel).
    pub(crate) fn create_argv(&self, worker: &str) -> Result<Vec<String>, Refusal> {
        let settings = &self.settings;
        let mut argv = match &self.apple {
            None => self.command(&["create", "--name", worker, "--hostname", worker, "--init"]),
            Some(_) => self.command(&[
                "create",
                "--name",
                worker,
                "--init",
                "-m",
                &format!("{}M", settings.vm_memory_mib),
                "-c",
                &settings.vm_cpu.to_string(),
            ]),
        };
        if let Some(apple) = &self.apple {
            argv.extend(apple.network_arguments());
        }
        argv.extend(["--shm-size", "2g", "--ulimit", "nofile=65536:65536"].map(str::to_owned));
        argv.extend(Self::share_arguments(&shares(settings)?, settings)?);
        if self.apple.is_some() {
            argv.extend(container::create_arguments(settings, worker)?);
        }
        argv.extend([
            "--mount".to_owned(),
            format!("type=volume,source={},target={}", Self::volume_name(worker), settings.vm_data),
            "-e".to_owned(),
            format!("AIR_VM_DISPLAY={}", settings.guest_display),
        ]);
        if let Some(screen) = &settings.vm_screen {
            argv.extend(["-e".to_owned(), format!("AIR_VM_SCREEN={screen}")]);
        }
        argv.push(self.image_tag());
        Ok(argv)
    }

    /// What a worker's container was created with, or `None` for every kind of wrong: absent, unparseable, another
    /// worker's, another schema. The caller's question is "may I keep this container", and no damaged record may
    /// answer yes.
    pub(crate) fn read_create_record(&self, worker: &str) -> Option<CreateRecord> {
        let record: CreateRecord = read_json_record(&self.settings.docker_create_record_path(worker)).ok().flatten()?;
        (record.schema_version == SCHEMA_VERSION && record.worker == worker && !record.argv.is_empty()).then_some(record)
    }

    /// Whether the worker's record declares the argv a create would use now: the same shares, the same image tag,
    /// the same display.
    ///
    /// The program is left out of the comparison. `DOCKER_BIN` names the CLI, and `docker` and `/usr/local/bin/docker`
    /// make the same container, so a respelling must not make it again. This reads the record only; it does not ask
    /// the engine which container the record is about ([`Docker::container_is_current`] does).
    pub(crate) fn create_record_is_current(&self, worker: &str) -> Result<bool, Refusal> {
        let current = self.create_argv(worker)?;
        Ok(self
            .read_create_record(worker)
            .is_some_and(|record| record.argv.get(1..) == current.get(1..)))
    }

    /// Whether the container of that name is the one this controller created with the current argv: the record is
    /// current, and the engine's id for the name is the recorded id. The question a start asks before it keeps a
    /// container.
    pub(crate) async fn container_is_current(&self, ctx: &Ctx, worker: &str) -> Result<bool, Refusal> {
        let Some(record) = self.read_create_record(worker) else {
            return Ok(false);
        };
        if record.container_id.is_empty() || !self.create_record_is_current(worker)? {
            return Ok(false);
        }
        Ok(self.container_id(ctx, worker).await?.as_deref() == Some(record.container_id.as_str()))
    }

    /// Makes the network of the workers when it is absent, before a create or a start names it. Only the Apple
    /// `container` engine has one ([`AppleContainer::ensure_network`]).
    pub(crate) async fn ensure_network(&self, ctx: &Ctx) -> Result<(), Refusal> {
        let Some(apple) = &self.apple else {
            return Ok(());
        };
        let program = self.resolve_executable(ctx).await?;
        apple.ensure_network(ctx, program).await
    }

    /// Creates the worker's container and records the argv it was created with.
    pub(crate) async fn create(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        let argv = self.create_argv(worker)?;
        if self.apple.is_some() {
            container::prepare_host(&self.settings, worker)?;
        }
        self.note(Some(worker), format!("creating the container {worker} from {}", self.image_tag()));
        let created = self
            .runner
            .checked(ctx, &argv, &SpawnOptions::within(DOCKER_CREATE_TIMEOUT))
            .await?;
        // `docker create` prints the id of the container it made, and nothing else, on stdout.
        let container_id = created.stdout.trim().to_owned();
        if container_id.is_empty() {
            return Err(Refusal::new(
                "subprocess_failed",
                Exit::FAILURE,
                format!(
                    "{} create {worker} printed no container id, so its record could not name the container",
                    self.program()
                ),
            ));
        }
        write_json_line(
            &self.settings.docker_create_record_path(worker),
            &CreateRecord {
                schema_version: SCHEMA_VERSION,
                worker: worker.to_owned(),
                argv,
                container_id,
            },
            &format!("the create record of {worker}"),
        )
    }

    pub(crate) async fn start(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        if self.apple.is_some() {
            container::ensure_proxy_socket(&self.settings, worker)?;
        }
        self.checked(ctx, &["start", worker], DOCKER_START_TIMEOUT).await
    }

    /// `docker stop --time 10`: a SIGTERM to the entrypoint, then a SIGKILL after ten seconds. `stop -t 10` in the
    /// Apple dialect. The remote container of the worker stops with it ([`Docker::stop_remote`]).
    pub(crate) async fn stop(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        self.checked(ctx, &["stop", self.stop_time_flag(), "10", worker], DOCKER_STOP_TIMEOUT)
            .await?;
        self.stop_remote(ctx, worker).await
    }

    /// The flag of `stop` that takes the seconds before the SIGKILL: `--time` in the Docker dialect, `-t` in the
    /// Apple one.
    const fn stop_time_flag(&self) -> &'static str {
        match self.dialect() {
            Dialect::Docker => "--time",
            Dialect::AppleContainer => "-t",
        }
    }

    /// The verb that removes a container: `rm` in the Docker dialect, `delete` in the Apple one.
    const fn remove_verb(&self) -> &'static str {
        match self.dialect() {
            Dialect::Docker => "rm",
            Dialect::AppleContainer => "delete",
        }
    }

    /// Removes the worker's container, running or not, and its create record. The volume stays. The remote container
    /// of the worker goes with it ([`Docker::remove_remote`]).
    pub(crate) async fn remove(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        self.checked(ctx, &[self.remove_verb(), "--force", worker], DOCKER_REMOVE_TIMEOUT)
            .await?;
        remove_if_present(&self.settings.docker_create_record_path(worker))?;
        self.remove_remote(ctx, worker).await
    }

    /// Removes the worker's container only when it does not run, and its create record. The volume stays.
    ///
    /// `docker rm` without `--force` is refused by the engine for a running container. That makes the engine the last
    /// check, after the caller's own: a container that a start brought up after the caller read its state is not
    /// killed.
    ///
    /// The remote container of the worker goes with it ([`Docker::remove_remote`]). Its removal uses `--force`,
    /// because only a run of the worker uses it, and the worker does not run.
    pub(crate) async fn remove_stopped(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        self.checked(ctx, &[self.remove_verb(), worker], DOCKER_REMOVE_TIMEOUT).await?;
        remove_if_present(&self.settings.docker_create_record_path(worker))?;
        self.remove_remote(ctx, worker).await
    }

    /// Removes the worker's volume, which is everything the worker had staged. A missing volume is no error.
    ///
    /// The Apple `volume delete` has no `--force` and exits 1 for a missing volume, as for any other failure. So the
    /// Apple dialect asks `volume inspect` first, and a volume it does not find is done.
    pub(crate) async fn remove_volume(&self, ctx: &Ctx, worker: &str) -> Result<(), Refusal> {
        let volume = Self::volume_name(worker);
        let argv = match self.dialect() {
            Dialect::Docker => self.command(&["volume", "rm", "--force", &volume]),
            Dialect::AppleContainer => {
                let inspect = self.command(&["volume", "inspect", &volume]);
                let inspected = self
                    .runner
                    .capture(ctx, &inspect, &SpawnOptions::within(DOCKER_QUERY_TIMEOUT))
                    .await?;
                if inspected.exit_code != 0 && is_not_found(&inspected) {
                    return Ok(());
                }
                self.command(&["volume", "delete", &volume])
            }
        };
        let captured = self
            .runner
            .capture(ctx, &argv, &SpawnOptions::within(DOCKER_VOLUME_REMOVE_TIMEOUT))
            .await?;
        if captured.exit_code == 0 {
            return Ok(());
        }
        Err(Refusal::new(
            "subprocess_failed",
            Exit::FAILURE,
            format!("{} exited with {}: {}", argv.join(" "), captured.exit_code, captured.stderr.trim()),
        ))
    }

    /// The last lines the container's entrypoint printed, for a refusal about a container that exited. Empty when
    /// the engine does not answer: the refusal is still the refusal.
    ///
    /// The withholding contract of `Guest::checked` keeps guest output out of a refusal, because a guest process can
    /// echo the UI-test bridge token. The container log is exempt from that contract. `docker logs` holds only what
    /// pid 1 and its children write: `docker-init`, `air-display`, Xvfb and fluxbox. The engine never sends the output
    /// of a `docker exec` there, so the IDE, the daemon and every guest step stay out of it. The whole tail is quoted,
    /// and not only the `air-display:` lines, because the Xvfb error is the line that says why the display failed.
    ///
    /// The Apple dialect is `logs -n 40`. Its log holds only the current run: a `start` clears it, so a caller reads
    /// the tail before any restart.
    pub(crate) async fn log_tail(&self, ctx: &Ctx, worker: &str) -> String {
        let argv = match self.dialect() {
            Dialect::Docker => self.command(&["logs", "--tail", "40", worker]),
            Dialect::AppleContainer => self.command(&["logs", "-n", "40", worker]),
        };
        self.quoted_log(ctx, &argv).await
    }

    /// The last lines of the boot log of an Apple container, `logs --boot -n 40`: the kernel and `vminitd`, whose
    /// line `status: <n> managed process exit` is the only exit code the engine keeps. Empty in the Docker dialect,
    /// whose `inspect` says the exit code.
    pub(crate) async fn boot_log_tail(&self, ctx: &Ctx, worker: &str) -> String {
        match self.dialect() {
            Dialect::Docker => String::new(),
            Dialect::AppleContainer => self.quoted_log(ctx, &self.command(&["logs", "--boot", "-n", "40", worker])).await,
        }
    }

    async fn quoted_log(&self, ctx: &Ctx, argv: &[String]) -> String {
        self.runner
            .capture(ctx, argv, &SpawnOptions::within(DOCKER_QUERY_TIMEOUT))
            .await
            .map_or_default(|captured| format!("{}{}", captured.stdout, captured.stderr).trim().to_owned())
    }

    async fn checked(&self, ctx: &Ctx, arguments: &[&str], timeout: Duration) -> Result<(), Refusal> {
        self.runner
            .checked(ctx, &self.command(arguments), &SpawnOptions::within(timeout))
            .await?;
        Ok(())
    }

    /// What a refusal of `docker version` tells the operator to do: look at the Apple `container` server, start the
    /// engine that the environment names, or name one.
    ///
    /// A Mac that names no engine in `DOCKER_BIN` or `DOCKER_HOST` and runs no Apple `container` has no engine that
    /// this controller starts. Its remedy is [`named_engine_remedy`]. Only a macOS host leaves [`Config::docker`]
    /// empty.
    fn engine_remedy(&self) -> String {
        if self.apple.is_some() {
            return format!(
                "the Apple container server does not answer; its start log is {}",
                self.settings.container_system_log_path().display()
            );
        }
        if self.settings.docker.is_none() && self.settings.docker_host.is_none() {
            return format!("this Mac runs no Apple container; {}", named_engine_remedy());
        }
        format!("start the Docker engine{}", self.unset_engine_remedy())
    }

    /// The second way out on a Mac that can run Apple `container`: unset each variable that names another engine. It is
    /// empty on every other host.
    fn unset_engine_remedy(&self) -> String {
        if !self.settings.macos.is_some_and(MacosHost::runs_apple_container) {
            return String::new();
        }
        let variables = match (self.settings.docker.is_some(), self.settings.docker_host.is_some()) {
            (true, true) => "DOCKER_BIN and DOCKER_HOST",
            (true, false) => "DOCKER_BIN",
            (false, true) => "DOCKER_HOST",
            (false, false) => return String::new(),
        };
        format!(", or unset {variables} to run on Apple container")
    }
}

/// A Docker CLI configuration with `cliPluginsExtraDirs` set to `directory`, and every other key of `existing` kept.
/// Answers whether `existing` had to be replaced, because it was present and not a JSON object.
pub(crate) fn with_cli_plugin_directory(existing: Option<&[u8]>, directory: &Path) -> (serde_json::Value, bool) {
    let parsed = existing.map(serde_json::from_slice::<serde_json::Value>);
    let (mut object, replaced) = match parsed {
        None => (serde_json::Map::new(), false),
        Some(Ok(serde_json::Value::Object(object))) => (object, false),
        Some(_) => (serde_json::Map::new(), true),
    };
    object.insert("cliPluginsExtraDirs".to_owned(), serde_json::json!([directory]));
    (serde_json::Value::Object(object), replaced)
}

/// The spawn options of a command whose output is a log: the diagnostics join it, and it stays on failure.
pub(crate) const fn log_options(timeout: Duration) -> SpawnOptions {
    let mut options = SpawnOptions::within(timeout);
    options.merge_stderr_into_file = true;
    options.keep_destination_on_failure = true;
    options
}

/// The refusal for a container in a state the controller does not act on: `paused`, `restarting`, `removing` or
/// `dead`. The word is the engine's, so the operator reads what `docker ps` would say.
pub(crate) fn container_unusable(worker: &str, word: &str) -> Refusal {
    Refusal::new(
        "container_unusable",
        Exit::FAILURE,
        format!(
            "the container {worker} is {word}, and this controller neither uses nor stops a {word} container; \
             `docker unpause {worker}` resumes a paused one, and `pool recycle {worker}` makes any of them again"
        ),
    )
}

/// The refusal of a publish step that failed: `docker_push_failed`, which names the push log, for a step that exited.
fn push_failed(error: ProcError, log: &Path) -> Refusal {
    match error {
        ProcError::Exited { refusal, .. } => Refusal::new(
            "docker_push_failed",
            refusal.exit,
            format!("{}; the push log is {}", refusal.message, log.display()),
        ),
        other => other.into(),
    }
}

/// What a Mac without the Apple `container` engine does instead: it names a Docker engine, or the lane runs on a Mac
/// that runs Apple `container`.
pub(crate) fn named_engine_remedy() -> String {
    format!(
        "name a Docker engine with DOCKER_BIN or DOCKER_HOST, or run the lane on a Mac with macOS {CONTAINER_MACOS_MAJOR} \
         or newer on Apple silicon"
    )
}

fn docker_missing(message: String) -> Refusal {
    Refusal::new("docker_missing", Exit::UNAVAILABLE, message)
}

fn state_write_failed(message: String) -> Refusal {
    Refusal::new("state_write_failed", Exit::FAILURE, message)
}

pub(crate) fn remove_if_present(path: &Path) -> Result<(), Refusal> {
    match std::fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(state_write_failed(format!("cannot remove {}: {error}", path.display()))),
    }
}
