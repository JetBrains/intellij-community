//! The remote container of a worker: the machine of the project and of the agent of a run with `--remote-project`.
//!
//! The controller starts the remote container beside the worker, and leaves the document [`RemoteContainer`] in the
//! worker as the file [`FILE`]. A reader in the worker takes the address from that file: the bridge of the lane IDE
//! reads it as its `AirRemoteContainer`. A run without `--remote-project` removes the file, so a worker has the file
//! only while its last run started its remote container.

use serde::{Deserialize, Serialize};

#[cfg(test)]
mod tests;

/// The file of the worker that holds the [`RemoteContainer`] of its last run, as one JSON document. It is in `/etc`,
/// so its path needs no home directory: the lane IDE has the home of its context, not the home of the account.
pub const FILE: &str = "/etc/air-remote-container.json";

/// The file under the IDE config directory that the Air bridge writes while the driven project lives in the remote
/// container, and deletes when the driven project moves back to the local one.
pub const DRIVEN_PROJECT_MARKER_FILE: &str = "air-ui-test/remote-driven-project.json";

/// How a worker reaches its remote container. The lane IDE opens a path of the container through Eel over SSH.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteContainer {
    /// The SSH address of the container as the worker reaches it, `<user>@<address>`.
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
