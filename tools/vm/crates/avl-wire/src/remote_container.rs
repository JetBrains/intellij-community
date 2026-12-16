//! The remote container of a run: the machine of the project and of the agent of a run with a remote project.
//!
//! Two documents name it:
//!
//! - [`RemoteAccess`] is how the machine of the IDE reaches the remote container. The program that starts the remote
//!   container makes it, and the guest agent gets it. A controller sends it in the run request.
//! - [`RemoteContainer`] is the file [`FILE`] in the context of a lane IDE. The guest agent writes it from the access
//!   before a run with a remote container, and removes it before every other run. So a context has the file only
//!   while its last run had a remote container. The bridge of the lane IDE reads it as its `AirRemoteContainer`.

use std::fmt;

use serde::{Deserialize, Serialize};

pub mod docker;

#[cfg(test)]
mod tests;

/// The file below the config directory of the IDE that holds the [`RemoteContainer`] of the run, as one JSON document.
/// The guest agent is its only writer. The Kotlin bridge test `AirRemoteContainerContractTest` holds this name and
/// [`DRIVEN_PROJECT_MARKER_FILE`] to the names of the bridge, so a rename on one side fails the fast lane.
pub const FILE: &str = "air-ui-test/remote-container.json";

/// The file under the IDE config directory that the Air bridge writes while the driven project lives in the remote
/// container, and deletes when the driven project moves back to the local one.
pub const DRIVEN_PROJECT_MARKER_FILE: &str = "air-ui-test/remote-driven-project.json";

/// How the machine of the IDE reaches the remote container of a run through SSH.
///
/// `client_key` is a secret of the run. [`fmt::Debug`] leaves it out, so no log line of a run request holds it.
#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteAccess {
    /// The account of the remote container that its SSH server accepts.
    pub user: String,
    /// The network address of the remote container, as the machine of the IDE reaches it.
    pub host: String,
    /// The host name of the remote container. A scenario reads it from the container to prove that it reached it.
    pub host_name: String,
    /// The public host key of the SSH server of the remote container, `<type> <base64>`.
    pub host_key: String,
    /// The private key that the SSH server accepts for `user`, as the text of an OpenSSH key file.
    pub client_key: String,
}

impl RemoteAccess {
    /// The document of [`FILE`] for this access.
    pub fn container(&self) -> RemoteContainer {
        RemoteContainer {
            address: format!("{}@{}", self.user, self.host),
            host_name: self.host_name.clone(),
        }
    }
}

impl fmt::Debug for RemoteAccess {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("RemoteAccess")
            .field("user", &self.user)
            .field("host", &self.host)
            .field("host_name", &self.host_name)
            .field("host_key", &self.host_key)
            .field("client_key", &"<secret>")
            .finish()
    }
}

/// How the lane IDE reaches the remote container of its run. It opens a path of the container through Eel over SSH.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteContainer {
    /// The SSH address of the container as the machine of the IDE reaches it, `<user>@<address>`.
    pub address: String,
    /// The host name of the container. A scenario reads it from the container to prove that it reached it.
    pub host_name: String,
}

impl RemoteContainer {
    /// The text of [`FILE`]: the document on one line.
    pub fn file_text(&self) -> String {
        format!(
            "{{\"address\":{},\"hostName\":{}}}\n",
            serde_json::Value::String(self.address.clone()),
            serde_json::Value::String(self.host_name.clone())
        )
    }
}
