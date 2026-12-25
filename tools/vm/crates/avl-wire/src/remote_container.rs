//! The remote container of a run: the machine of the project and of the agent of a run with a remote project.
//!
//! Two documents name it:
//!
//! - [`RemoteAccess`] is how the machine of the IDE reaches the remote container. The program that starts the remote
//!   container makes it, and the guest agent gets it. A controller sends it in the run request.
//! - [`RemoteContainer`] is the file [`FILE`] in the context of a lane IDE. The guest agent writes it from the access
//!   when it makes the context of an IDE of a run with a remote container. So a context has the file only when its
//!   IDE has its project in a remote container. The bridge of the lane IDE reads it as its `AirRemoteContainer`.
//!
//! A run with a remote container has every file of the project and of the agent in the remote container, below the
//! home of the account ([`RemoteAccess::home`]): the project of each lane IDE ([`RemoteAccess::project_root`]), and
//! what an agent process needs. The machine of the IDE holds a copy of the fake agent only, which a session of the
//! Scratch workspace runs there. The lane IDE names a path of the remote container as a path of the SSH Eel of the
//! platform ([`RemoteContainer::ide_path`]).

use std::fmt;

use serde::{Deserialize, Serialize};

pub mod docker;

#[cfg(test)]
mod tests;

/// The file below the config directory of the IDE that holds the [`RemoteContainer`] of the run, as one JSON document.
/// The guest agent is its only writer. The Kotlin bridge test `AirRemoteContainerContractTest` holds this name,
/// [`EEL_PATH_PREFIX`], [`PROJECTS_DIR`] and [`LAUNCHER_DIR`] to the names of the bridge, so a rename on one side fails
/// the fast lane.
pub const FILE: &str = "air-ui-test/remote-container.json";

/// What starts a path of the SSH Eel of the platform: the address `<user>@<address>` and the absolute path of the
/// remote machine follow it. The platform makes this prefix from `/$ssh.ij-` and the mark `u$` of a path with an
/// account.
pub const EEL_PATH_PREFIX: &str = "/$ssh.ij-u$";

/// The directory below the home of the account of the remote container that holds the projects of the lane IDEs.
pub const PROJECTS_DIR: &str = "air-lane-project";

/// The directory below the home of the account of the remote container that holds the launchers of the agent CLIs. The
/// `.profile` of the account puts it on the `PATH` of a login shell when it exists. The guest agent writes the launchers
/// of the CLI runtimes there, and the bridge writes the fake CLI of a scenario there.
pub const LAUNCHER_DIR: &str = ".local/bin";

/// The case label of the plan of a run with a remote container ([`crate::daemon::PlanStarted::case_label`]). A build
/// server knows a test by its name, and a run with a remote container runs the scenarios of a run without one. So the
/// name of each of its cases ends with this label, and a mute or the history of one kind of run never covers the other.
pub const CASE_LABEL: &str = "remote project";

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

    /// The home directory of the account in the remote container, an absolute path of the remote container. The image
    /// of the remote container makes the account with the home that its name gives.
    pub fn home(&self) -> String {
        format!("/home/{}", self.user)
    }

    /// The directory of the remote container that holds the project of the lane IDE of `launch_key`. Each context has
    /// a directory of its own, as each context of the machine of the IDE has its own project directory.
    pub fn project_root(&self, launch_key: &str) -> String {
        format!("{}/{PROJECTS_DIR}/{launch_key}", self.home())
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
    /// The absolute path `path` of the remote container as the lane IDE names it: a path of the SSH Eel of the
    /// platform. The bridge makes the same path as `AirRemoteContainer.path`.
    pub fn ide_path(&self, path: &str) -> String {
        format!("{EEL_PATH_PREFIX}{}{path}", self.address)
    }

    /// The text of [`FILE`]: the document on one line.
    pub fn file_text(&self) -> String {
        format!(
            "{{\"address\":{},\"hostName\":{}}}\n",
            serde_json::Value::String(self.address.clone()),
            serde_json::Value::String(self.host_name.clone())
        )
    }
}
