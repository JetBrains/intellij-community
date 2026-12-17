//! The remote container of a Docker worker for `run --remote-project`: its image, its start, and how the machine of
//! the IDE reaches it. `crate::worker::docker::remote` holds the commands of the engine.
//!
//! The controller starts the remote container and reads its access ([`RemoteAccess`]) at each run, because the engine
//! gives the remote container a new address at each start. The access goes to the lane daemon of the worker in the
//! run request. The guest agent writes the SSH files of the access into the context of each IDE it launches, logs
//! into the remote container, and then names the remote container in the file `remote_container::FILE` of that
//! context. So the controller writes no file into the worker, and the home of the worker account holds no SSH file.
//! The guest agent also puts the project of that IDE and the fake agent into the remote container, so the controller
//! copies nothing into it.
//!
//! A run without `--remote-project` sends no access. The guest agent then makes the context of an IDE again when that
//! context names a remote container, so the IDE of such a run has its project on the machine of the IDE.

use avl_base::Refusal;
use avl_host_sys::Ctx;
use avl_wire::remote_container::RemoteAccess;

use super::{Lease, Manager};
use crate::worker::docker::Docker;
use crate::worker::hypervisor::unsupported;

#[cfg(test)]
mod tests;

impl Manager {
    /// Brings the remote container of the leased worker up and answers how the worker reaches it.
    ///
    /// The caller holds the lease of the worker and its run marker, so no second run changes the remote container
    /// meanwhile. Only a Docker worker on the engine of the host has a remote container: every other backend, and the
    /// Apple `container` engine, refuse with `unsupported_backend_operation`.
    pub(crate) async fn ensure_remote_container(&self, ctx: &Ctx, lease: &Lease) -> Result<RemoteAccess, Refusal> {
        let worker = lease.worker.as_str();
        let Some(docker) = self.machine.docker().filter(|docker| docker.apple().is_none()) else {
            return Err(unsupported(format!(
                "--remote-project needs a Docker worker on the Docker engine of the host, and the backend {} of this \
                 run has no remote container; run it with --backend docker and a Docker engine",
                self.settings.backend
            )));
        };
        self.ensure_docker_remote_image(ctx, docker).await?;
        docker.ensure_remote_container(ctx, worker).await?;
        match docker.remote_access(ctx, worker).await {
            // A cancelled wait for the keys ends as a spent one does, and only the context tells the two apart.
            Err(_) if ctx.is_cancelled() => {
                Err(self.interrupted_by(|cause| format!("{cause} interrupted the start of the remote container of {worker}")))
            }
            access => access,
        }
    }

    /// The image of the remote containers, pulled or built under the pool-wide image lock, as
    /// [`Manager::ensure_docker_image`] makes the worker image: the build context and the logs are pool-wide.
    async fn ensure_docker_remote_image(&self, ctx: &Ctx, docker: &Docker) -> Result<String, Refusal> {
        let logs = format!(
            "the build log of the image of the remote containers is {}",
            self.settings.docker_remote_build_log_path().display()
        );
        let _held = self.hold_docker_image_lock(ctx, &logs).await?;
        docker.ensure_remote_image(ctx).await
    }
}
