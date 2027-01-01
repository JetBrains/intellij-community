//! The HTTP API of the notary service. Each function sends the requests of one step, and no function waits or retries.
//!
//! The failure type and the timeouts repeat the ones of `bins/codesign-client`. A shared crate would change that binary,
//! which is an input of every cached `SignNativeFiles` action.

use std::fs::File;
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, anyhow};
use serde::Deserialize;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use ureq::Body;
use ureq::http::{Response, StatusCode};
use ureq::tls::TlsConfig;

use crate::api_key::ApiKey;
use crate::storage::UploadLocation;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(30);
const WRITE_TIMEOUT: Duration = Duration::from_mins(2);
/// The storage answers an upload after it checked the digest of the whole file.
const READ_TIMEOUT: Duration = Duration::from_mins(5);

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

impl Failure {
    pub(crate) fn into_error(self) -> anyhow::Error {
        match self {
            Self::Transient(error) | Self::Permanent(error) => error,
        }
    }
}

type Call<T> = Result<T, Failure>;

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq)]
pub(crate) enum Status {
    Accepted,
    #[serde(rename = "In Progress")]
    InProgress,
    Invalid,
    Rejected,
}

/// Whether the text is an identifier of a submission. The identifier becomes a part of a URL.
pub(crate) fn is_submission_id(id: &str) -> bool {
    !id.is_empty() && id.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'-')
}

/// A submission that waits for its upload.
pub(crate) struct NewSubmission {
    pub(crate) id: String,
    pub(crate) location: UploadLocation,
}

/// The answer to every request of the API.
#[derive(Deserialize)]
struct Answer<T> {
    data: T,
}

#[derive(Deserialize)]
struct NewSubmissionData {
    id: String,
    attributes: UploadLocation,
}

#[derive(Deserialize)]
struct Attributes<T> {
    attributes: T,
}

pub(crate) struct Service {
    agent: ureq::Agent,
    url: String,
    storage_url: Option<String>,
    api_key: ApiKey,
}

impl Service {
    /// `storage_url` replaces the URL of the storage of Apple in a test.
    pub(crate) fn new(url: &str, storage_url: Option<String>, api_key: ApiKey) -> Self {
        let tls = TlsConfig::builder()
            .unversioned_rustls_crypto_provider(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
            .build();
        let config = ureq::Agent::config_builder()
            .tls_config(tls)
            .http_status_as_error(false)
            .user_agent("intellij-dist-tools-notary-client")
            .timeout_resolve(Some(CONNECT_TIMEOUT))
            .timeout_connect(Some(CONNECT_TIMEOUT))
            .timeout_per_write(Some(WRITE_TIMEOUT))
            .timeout_per_read(Some(READ_TIMEOUT))
            .build();
        Self {
            agent: config.new_agent(),
            url: format!("{url}/notary/v2/submissions"),
            storage_url,
            api_key,
        }
    }

    /// Creates a submission for a file with the digest `sha256`.
    pub(crate) fn submit(&self, name: &str, sha256: &str) -> Call<NewSubmission> {
        const ACTION: &str = "cannot create the submission";
        let body = json!({"submissionName": name, "sha256": sha256, "notifications": []}).to_string();
        let response = self
            .agent
            .post(&self.url)
            .header("Authorization", self.bearer()?)
            .content_type("application/json")
            .send(&body)
            .map_err(|error| request_failure(ACTION, &error))?;
        let answer: Answer<NewSubmissionData> = read_json(ACTION, response)?;
        let id = answer.data.id;
        if !is_submission_id(&id) {
            return Err(Failure::Permanent(anyhow!(
                "{ACTION}: the notary service returned the submission identifier {id:?}"
            )));
        }
        Ok(NewSubmission {
            id,
            location: answer.data.attributes,
        })
    }

    /// Uploads the file in one request. The body is a file, so the request states its `Content-Length`. The storage
    /// refuses content that differs from `sha256`.
    pub(crate) fn upload(&self, location: &UploadLocation, file: &Path, sha256: &str) -> Call<()> {
        const ACTION: &str = "cannot upload the file";
        let content = File::open(file)
            .context("cannot read the file to notarize")
            .map_err(Failure::Permanent)?;
        let request = location
            .upload_request(self.storage_url.as_deref(), sha256, unix_time()?)
            .context(ACTION)
            .map_err(Failure::Permanent)?;
        let mut upload = self.agent.put(&request.url);
        for (name, value) in &request.headers {
            upload = upload.header(*name, value);
        }
        let mut response = upload.send(&content).map_err(|error| request_failure(ACTION, &error))?;
        let status = response.status();
        if status == StatusCode::OK {
            return Ok(());
        }
        // The storage answers with XML. The whole answer can repeat the signed request, so only its code is stated.
        let text = response.body_mut().read_to_string().unwrap_or_default();
        Err(status_failure(ACTION, status, xml_code(&text)))
    }

    pub(crate) fn status(&self, id: &str) -> Call<Status> {
        #[derive(Deserialize)]
        struct State {
            status: Status,
        }
        let answer: Answer<Attributes<State>> = self.get("cannot read the submission status", id)?;
        Ok(answer.data.attributes.status)
    }

    /// The log of a submission that ended.
    pub(crate) fn log(&self, id: &str) -> Call<Value> {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Link {
            developer_log_url: String,
        }
        const ACTION: &str = "cannot download the log";
        let link: Answer<Attributes<Link>> = self.get("cannot get the link of the log", &format!("{id}/logs"))?;
        // The link itself permits the download, so the request has no access token, and no error states the link.
        let response = self
            .agent
            .get(&link.data.attributes.developer_log_url)
            .call()
            .map_err(|error| match error {
                ureq::Error::BadUri(_) => Failure::Permanent(anyhow!("{ACTION}: the notary service returned a link that is no URL")),
                error => request_failure(ACTION, &error),
            })?;
        if response.status() != StatusCode::OK {
            return Err(status_failure(ACTION, response.status(), ""));
        }
        read_json(ACTION, response)
    }

    fn get<T: DeserializeOwned>(&self, action: &str, path: &str) -> Call<T> {
        let request = self
            .agent
            .get(format!("{}/{path}", self.url))
            .header("Authorization", self.bearer()?);
        read_json(action, request.call().map_err(|error| request_failure(action, &error))?)
    }

    /// A new access token for each request, because one lives shorter than the wait.
    fn bearer(&self) -> Call<String> {
        let token = self.api_key.token(unix_time()?).map_err(Failure::Permanent)?;
        Ok(format!("Bearer {token}"))
    }
}

fn unix_time() -> Call<Duration> {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .context("the system clock is before 1970")
        .map_err(Failure::Permanent)
}

fn read_json<T: DeserializeOwned>(action: &str, mut response: Response<Body>) -> Call<T> {
    let status = response.status();
    let text = response.body_mut().read_to_string();
    if !status.is_success() {
        return Err(status_failure(action, status, &error_text(&text.unwrap_or_default())));
    }
    let text = text.map_err(|error| request_failure(action, &error))?;
    // The error of the parser can quote the text, and the text can hold the credentials of the upload or a signed link.
    let Ok(answer) = serde_json::from_str(&text) else {
        return Err(Failure::Permanent(anyhow!(
            "{action}: the notary service returned an unexpected answer"
        )));
    };
    Ok(answer)
}

/// The details of the errors of the API, or the start of an answer that is no JSON, such as a page of a proxy.
fn error_text(body: &str) -> String {
    #[derive(Deserialize)]
    struct ErrorAnswer {
        errors: Vec<ApiError>,
    }
    #[derive(Deserialize)]
    struct ApiError {
        #[serde(default)]
        code: String,
        #[serde(default)]
        detail: String,
    }
    match serde_json::from_str::<ErrorAnswer>(body) {
        Ok(answer) => {
            let errors = answer.errors.iter().map(|error| format!("{} {}", error.code, error.detail));
            errors.collect::<Vec<_>>().join("; ")
        }
        Err(_) => body.trim().chars().take(MAX_ERROR_TEXT).collect(),
    }
}

/// The text of the first `Code` element of an error of the storage, or an empty text.
fn xml_code(body: &str) -> &str {
    body.split_once("<Code>")
        .and_then(|(_, rest)| rest.split_once("</Code>"))
        .map_or("", |(code, _)| code)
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
