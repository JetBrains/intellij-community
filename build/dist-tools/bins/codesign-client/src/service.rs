//! The HTTP API of the signing service. Each function sends one request, and no function waits or retries.

use std::fs::{self, File};
use std::io::{Read, Write as _};
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context as _, anyhow};
use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;
use serde::Deserialize;
use serde::de::DeserializeOwned;
use ureq::Body;
use ureq::http::{Response, StatusCode};
use ureq::tls::TlsConfig;

use crate::signing::UploadRequest;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(30);
const WRITE_TIMEOUT: Duration = Duration::from_mins(2);
/// The service answers an upload after it stored the file, so the first read of an answer takes the longest.
const READ_TIMEOUT: Duration = Duration::from_mins(5);

/// The extension with the GPG key. The service makes a detached GPG signature at an address of its own.
const GPG_KEY_IDENTITY: &str = "gpg-key-identity";

/// The longest text of an unknown error body that an error states.
const MAX_ERROR_TEXT: usize = 300;

/// The failure of one request.
#[derive(Debug)]
pub(crate) enum Failure {
    /// The network failed, or the service answered 429 or 5xx. The same request can succeed later.
    Transient(anyhow::Error),
    /// The same request fails again.
    Permanent(anyhow::Error),
}

type Call<T> = Result<T, Failure>;

/// The account of the signing service. It has no `Debug`, so the token reaches no text.
pub(crate) struct Account {
    pub(crate) name: String,
    pub(crate) token: String,
}

/// The state of a signing task, which the service writes as a number.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq)]
#[serde(try_from = "i64")]
pub(crate) enum TaskState {
    /// The states 0, created, and 1, queued.
    Pending,
    Finished,
    Failed,
}

impl TryFrom<i64> for TaskState {
    type Error = String;

    fn try_from(state: i64) -> Result<Self, String> {
        match state {
            0 | 1 => Ok(Self::Pending),
            2 => Ok(Self::Finished),
            3 => Ok(Self::Failed),
            _ => Err(format!("unknown task state {state}")),
        }
    }
}

#[derive(Debug, Deserialize)]
pub(crate) struct Task {
    pub(crate) id: String,
    pub(crate) state: TaskState,
    #[serde(default)]
    pub(crate) agent_response_message: String,
}

pub(crate) struct Service {
    agent: ureq::Agent,
    url: String,
    account: Account,
    /// The access token of [`Service::login`]. It expires, so a long wait needs a second one.
    access_token: String,
}

impl Service {
    pub(crate) fn new(url: &str, account: Account) -> Self {
        let tls = TlsConfig::builder()
            .unversioned_rustls_crypto_provider(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
            .build();
        let config = ureq::Agent::config_builder()
            .tls_config(tls)
            .http_status_as_error(false)
            .user_agent("intellij-dist-tools-codesign-client")
            .timeout_resolve(Some(CONNECT_TIMEOUT))
            .timeout_connect(Some(CONNECT_TIMEOUT))
            .timeout_per_write(Some(WRITE_TIMEOUT))
            .timeout_per_read(Some(READ_TIMEOUT))
            .build();
        Self {
            agent: config.new_agent(),
            url: url.to_owned(),
            account,
            access_token: String::new(),
        }
    }

    /// Gets a new access token for the next requests.
    pub(crate) fn login(&mut self) -> Call<()> {
        #[derive(Deserialize)]
        struct AccessToken {
            token: String,
        }
        let credentials = BASE64_STANDARD.encode(format!("{}:{}", self.account.name, self.account.token));
        let response = self
            .agent
            .get(format!("{}/auth", self.url))
            .header("Authorization", format!("Basic {credentials}"))
            .call()
            .map_err(|error| request_failure("cannot log in", &error))?;
        self.access_token = read_json::<AccessToken>("cannot log in", response)?.token;
        Ok(())
    }

    /// Uploads the file as a new signing task. The body is a file, so the request states its `Content-Length`: without
    /// one, the service allocates the buffer of a whole upload part, also for a small file.
    ///
    /// The service drops the task when `max_wait` ends.
    pub(crate) fn put_task(&self, request: &UploadRequest, max_wait: Duration) -> Call<Task> {
        const ACTION: &str = "cannot upload the file";
        let file = File::open(&request.file)
            .context("cannot read the file to sign")
            .map_err(Failure::Permanent)?;
        // Rounded up, because the service reads 0 as no limit.
        let max_wait_seconds = max_wait.as_millis().div_ceil(1000).to_string();
        let is_gpg = request.extensions.iter().any(|(name, _)| name == GPG_KEY_IDENTITY);
        let path = if is_gpg { "api/v1/gpg/put-task" } else { "api/v1/put-task" };
        let mut upload = self
            .agent
            .post(format!("{}/{path}", self.url))
            .header("Authorization", self.bearer())
            .content_type(&request.content_type)
            .query("name", &request.name)
            .query("max_wait_seconds", max_wait_seconds);
        for (name, value) in &request.extensions {
            upload = upload.query(name, value);
        }
        let response = upload.send(&file).map_err(|error| request_failure(ACTION, &error))?;
        let task: Task = read_json(ACTION, response)?;
        // The identifier becomes a part of a URL.
        if task.id.is_empty()
            || !task
                .id
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || byte == b'-' || byte == b'_')
        {
            return Err(Failure::Permanent(anyhow!(
                "{ACTION}: the service returned the task identifier {:?}",
                task.id
            )));
        }
        Ok(task)
    }

    pub(crate) fn get_task(&mut self, id: &str) -> Call<Task> {
        self.get("cannot read the task state", &format!("api/v1/get-task/{id}"))
    }

    /// Downloads the signed file of the task to `target`. An error leaves no complete file there, and the caller removes
    /// the rest.
    pub(crate) fn download(&mut self, id: &str, target: &Path) -> Call<()> {
        #[derive(Deserialize)]
        struct ArtifactLink {
            url: String,
        }
        const ACTION: &str = "cannot download the signed file";
        let link: ArtifactLink = self.get("cannot get the link of the signed file", &format!("api/v1/get-artifact-url/{id}"))?;
        // The link itself permits the download, so the request has no access token, and no error states the link.
        let mut response = self.agent.get(&link.url).call().map_err(|error| match error {
            ureq::Error::BadUri(_) => Failure::Permanent(anyhow!("{ACTION}: the service returned a link that is no URL")),
            error => request_failure(ACTION, &error),
        })?;
        if response.status() != StatusCode::OK {
            // The storage can repeat the signature of the link in its answer.
            return Err(status_failure(ACTION, response.status(), ""));
        }
        copy_body(&mut response.body_mut().as_reader(), target, ACTION)
    }

    /// Sends a GET request with the access token. After a 401, it gets a new token and repeats the request once.
    fn get<T: DeserializeOwned>(&mut self, action: &str, path: &str) -> Call<T> {
        let url = format!("{}/{path}", self.url);
        let mut response = self.send_get(action, &url)?;
        if response.status() == StatusCode::UNAUTHORIZED {
            self.login()?;
            response = self.send_get(action, &url)?;
        }
        read_json(action, response)
    }

    fn send_get(&self, action: &str, url: &str) -> Call<Response<Body>> {
        let request = self.agent.get(url).header("Authorization", self.bearer());
        request.call().map_err(|error| request_failure(action, &error))
    }

    fn bearer(&self) -> String {
        format!("Bearer {}", self.access_token)
    }
}

/// Copies the body to the file. It tells a failure of the network from a failure of the disk, which `io::copy` does not.
fn copy_body(body: &mut impl Read, target: &Path, action: &str) -> Call<()> {
    let disk = |error| Failure::Permanent(anyhow::Error::from(error).context(format!("cannot write {}", target.display())));
    if let Some(directory) = target.parent() {
        fs::create_dir_all(directory).map_err(disk)?;
    }
    let mut file = File::create(target).map_err(disk)?;
    let mut buffer = vec![0; 64 * 1024];
    loop {
        let count = body
            .read(&mut buffer)
            .with_context(|| action.to_owned())
            .map_err(Failure::Transient)?;
        if count == 0 {
            return Ok(());
        }
        file.write_all(&buffer[..count]).map_err(disk)?;
    }
}

fn read_json<T: DeserializeOwned>(action: &str, mut response: Response<Body>) -> Call<T> {
    let status = response.status();
    let text = response.body_mut().read_to_string();
    if status != StatusCode::OK {
        return Err(status_failure(action, status, &error_text(&text.unwrap_or_default())));
    }
    let text = text.map_err(|error| request_failure(action, &error))?;
    // The error of the parser can quote the text, and the text can hold an access token or a link.
    let Ok(answer) = serde_json::from_str(&text) else {
        return Err(Failure::Permanent(anyhow!("{action}: the service returned an unexpected answer")));
    };
    Ok(answer)
}

/// The text of the `error` field, or the start of an answer that is no JSON, such as a page of a proxy.
fn error_text(body: &str) -> String {
    #[derive(Deserialize)]
    struct ErrorAnswer {
        error: String,
    }
    match serde_json::from_str::<ErrorAnswer>(body) {
        Ok(answer) => answer.error,
        Err(_) => body.trim().chars().take(MAX_ERROR_TEXT).collect(),
    }
}

fn status_failure(action: &str, status: StatusCode, text: &str) -> Failure {
    let separator = if text.is_empty() { "" } else { ": " };
    let error = anyhow!("{action}: status {status}{separator}{text}");
    if status == StatusCode::TOO_MANY_REQUESTS || status.is_server_error() {
        Failure::Transient(error)
    } else {
        Failure::Permanent(error)
    }
}

fn request_failure(action: &str, failure: &ureq::Error) -> Failure {
    let error = anyhow!("{action}: {failure}");
    match failure {
        ureq::Error::Io(_)
        | ureq::Error::Timeout(_)
        | ureq::Error::HostNotFound
        | ureq::Error::ConnectionFailed
        | ureq::Error::ConnectProxyFailed(_)
        | ureq::Error::Protocol(_) => Failure::Transient(error),
        _ => Failure::Permanent(error),
    }
}

#[cfg(test)]
mod tests;
