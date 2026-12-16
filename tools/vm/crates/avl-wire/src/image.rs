//! The tag of a Docker image of the UI lanes, and what its build and its registry agree on.
//!
//! The tag of an image is a digest of what the image is built from. So a change of an input gives a new tag, and the
//! same tag names the same bytes on an engine and at the registry. Each program that takes an image computes the tag
//! here: the controller for the worker image and for the image of the remote container, and `lane-run` for the image
//! of the remote container.

use sha2::{Digest, Sha256};

#[cfg(test)]
mod tests;

/// The build argument that carries the pinned base image into the Dockerfile.
pub const BASE_BUILD_ARG: &str = "AIR_BASE_IMAGE";

/// The build argument that carries the tag digest into [`REVISION_LABEL`].
pub const REVISION_BUILD_ARG: &str = "AIR_IMAGE_REVISION";

/// The label of an image that says the tag digest it was built for. A pulled image is used only when it says the
/// digest of the tag.
pub const REVISION_LABEL: &str = "org.opencontainers.image.revision";

/// The registry path that an image is pulled from and pushed to by default. Anonymous pull works there, so a lane
/// host needs no login. A push needs one.
pub const REGISTRY_DEFAULT: &str = "registry.jetbrains.team/p/ij/containers-public";

/// The repository of the worker image by default.
pub const WORKER_REPOSITORY: &str = "air-ui-worker";

/// The image tag for a repository and the inputs of the image, as a pure function so a test can vary one input.
///
/// The digest covers every byte the image is built from: the Dockerfile, the entrypoint, the pinned base and the
/// package list. The list is sorted, so a reordered list gives the same tag. A NUL separates the inputs, so text
/// moved from one input to the next gives another digest. Twelve hex digits, as Docker
/// shortens an image id.
pub fn tag_for(repository: &str, dockerfile: &str, entrypoint: &str, base_image: &str, packages: &[&str]) -> String {
    let mut sorted = packages.to_vec();
    sorted.sort_unstable();
    let mut hash = Sha256::new();
    for part in [dockerfile, entrypoint, base_image] {
        hash.update(part.as_bytes());
        hash.update([0]);
    }
    hash.update(sorted.join(" ").as_bytes());
    let digest = hex::encode(hash.finalize());
    format!("{repository}:{}", &digest[..12])
}

/// The digest half of an image tag: what follows the last `:`.
pub fn tag_digest(tag: &str) -> &str {
    tag.rsplit(':').next().unwrap_or(tag)
}

/// The registry reference of the image tag `<repository>:<digest>` at `registry`: `<registry>/<repository>:<digest>`.
/// The digest is the whole pin: the same tag names the same bytes at the registry and on the engine.
pub fn registry_reference(registry: &str, tag: &str) -> String {
    format!("{registry}/{tag}")
}

/// The Go template of `image inspect --format` that prints [`REVISION_LABEL`] of an image.
pub fn revision_format() -> String {
    format!("{{{{index .Config.Labels {REVISION_LABEL:?}}}}}")
}
