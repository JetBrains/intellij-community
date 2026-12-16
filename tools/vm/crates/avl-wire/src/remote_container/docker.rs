//! The remote container on a Docker engine: its image, the arguments of each engine command, and what each answer
//! means.
//!
//! Two programs start a remote container. The controller starts the one of a worker for `run --remote-project`, and
//! `lane-run` starts its own on a host without a controller. Each runs the commands with its own runner, so this
//! module runs nothing. It holds what the two must agree on:
//!
//! - **the image**: `docker/remote.Dockerfile` and its entrypoint `air-remote`, embedded, and the tag, a digest of
//!   them and of the base pin ([`image_tag`]). So both programs pull and build the same image.
//! - **the container**: the create arguments ([`create_arguments`]). No share, no volume and no published port.
//! - **the access**: the files of the keys that the entrypoint makes ([`keys_arguments`], [`keys_of`]), the address
//!   on the network of the engine ([`ADDRESS_FORMAT`], [`first_address`]), and the [`RemoteAccess`] of both.
//!
//! Each `*_arguments` function answers the words after the name of the engine program.

use std::net::IpAddr;
use std::time::Duration;

use super::RemoteAccess;
use crate::image::{BASE_BUILD_ARG, REVISION_BUILD_ARG, tag_digest, tag_for};

#[cfg(test)]
mod tests;

/// The image definition of the remote container, embedded. Four levels up from this source file
/// (`remote_container`, `src`, `avl-wire`, `crates`) is the workspace root; Bazel names the file in `compile_data`.
pub const DOCKERFILE: &str = include_str!("../../../../docker/remote.Dockerfile");

/// The entrypoint of the remote container, embedded: the script that makes the SSH keys of a container at its first
/// start and then runs the SSH server.
pub const ENTRYPOINT: &str = include_str!("../../../../docker/air-remote");

/// The files of the build context of the image, each as its name and its text.
pub const BUILD_CONTEXT: [(&str, &str); 2] = [("Dockerfile", DOCKERFILE), ("air-remote", ENTRYPOINT)];

/// What the name of a remote container adds to the name of its worker, and the repository of its image to the
/// repository of the worker image.
pub const SUFFIX: &str = "-remote";

/// The account of the remote container that the SSH server accepts, which `remote.Dockerfile` creates.
pub const USER: &str = "agent";

/// The copy of the public host key of the SSH server of the remote container. The entrypoint makes it last, so a
/// container that has it has every key.
pub const HOST_KEY: &str = "/etc/air-remote/host_key.pub";

/// The private key of the client, which the SSH server of the remote container accepts for [`USER`]. Only root of
/// the container reads it.
pub const CLIENT_KEY: &str = "/etc/air-remote/client_key";

/// The first line of a private key file of OpenSSH.
const CLIENT_KEY_HEADER: &str = "-----BEGIN OPENSSH PRIVATE KEY-----";

/// How long a program waits for the keys of a remote container after its start. The entrypoint makes them within a
/// second.
pub const KEYS_BUDGET: Duration = Duration::from_secs(30);

/// The pause between two reads of the keys.
pub const KEYS_POLL: Duration = Duration::from_millis(250);

/// The Go template of `inspect --format` that prints the address of a container on each network of the engine, each
/// followed by a space.
pub const ADDRESS_FORMAT: &str = "{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}";

/// The image of every remote container: `<worker repository>-remote:<12 hex digits>`, for the repository of the
/// worker image and the pinned base image.
pub fn image_tag(worker_repository: &str, base_image: &str) -> String {
    tag_for(&format!("{worker_repository}{SUFFIX}"), DOCKERFILE, ENTRYPOINT, base_image, &[])
}

/// The `--build-arg` pairs that every build of the image `tag` passes: the base pin and the tag digest.
pub fn build_arguments(tag: &str, base_image: &str) -> Vec<String> {
    vec![
        "--build-arg".to_owned(),
        format!("{BASE_BUILD_ARG}={base_image}"),
        "--build-arg".to_owned(),
        format!("{REVISION_BUILD_ARG}={}", tag_digest(tag)),
    ]
}

/// The arguments of the `create` of the remote container `name` from the image `tag`.
///
/// No share and no volume: the remote container must not see a file of the machine of the IDE. No published port:
/// the machine of the IDE reaches the SSH server on the network of the engine. `--init` makes the init process of
/// Docker pid 1, so a stop is one SIGTERM that it forwards to the SSH server.
pub fn create_arguments(name: &str, tag: &str) -> Vec<String> {
    ["create", "--name", name, "--hostname", name, "--init", tag]
        .map(str::to_owned)
        .to_vec()
}

/// The arguments of the `exec` that prints the public host key file and then the private key file of the client of
/// the remote container `name`, as root. [`keys_of`] reads what it prints.
pub fn keys_arguments(name: &str) -> Vec<String> {
    ["exec", name, "/bin/cat", HOST_KEY, CLIENT_KEY].map(str::to_owned).to_vec()
}

/// The first network address in the answer of the engine to [`ADDRESS_FORMAT`]. A network without an address answers
/// an empty word.
pub fn first_address(answer: &str) -> Option<IpAddr> {
    answer.split_whitespace().find_map(|word| word.parse().ok())
}

/// The keys in the text of the public host key file followed by the private key file of the client: the host key as
/// `<type> <base64>`, and the text of the private key file. `None` for a text that does not hold both.
pub fn keys_of(files: &str) -> Option<(String, String)> {
    let (host_key, client_key) = files.split_once('\n')?;
    client_key
        .starts_with(CLIENT_KEY_HEADER)
        .then(|| Some((host_key_of(host_key)?, client_key.to_owned())))?
}

/// The key of a public key file, `<type> <base64>`, without its comment.
fn host_key_of(file: &str) -> Option<String> {
    let mut fields = file.split_whitespace();
    Some(format!("{} {}", fields.next()?, fields.next()?))
}

/// How the machine of the IDE reaches the running remote container `name`: its address on the network of the
/// engine, and the keys that [`keys_of`] read.
pub fn access(name: &str, address: IpAddr, (host_key, client_key): (String, String)) -> RemoteAccess {
    RemoteAccess {
        user: USER.to_owned(),
        host: address.to_string(),
        host_name: name.to_owned(),
        host_key,
        client_key,
    }
}
