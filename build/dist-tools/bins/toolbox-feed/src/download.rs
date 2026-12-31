//! The download of the feed generator, for a caller that has no Bazel repository with it.

use std::fs::{self, File};
use std::io;
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context as _, anyhow, ensure};
use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;
use ureq::tls::TlsConfig;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(30);
const READ_TIMEOUT: Duration = Duration::from_mins(2);
const ATTEMPTS: u32 = 3;
const RETRY_DELAY: Duration = Duration::from_secs(5);

/// The failure of one attempt. Another attempt can succeed when `retry` is set.
struct Failure {
    error: anyhow::Error,
    retry: bool,
}

impl Failure {
    fn transient(error: impl Into<anyhow::Error>) -> Self {
        Self {
            error: error.into(),
            retry: true,
        }
    }
}

/// Downloads `url` to `file`. No error states the credentials.
pub(crate) fn download(url: &str, credentials: &Path, file: &Path) -> anyhow::Result<()> {
    download_with_delay(url, credentials, file, RETRY_DELAY)
}

fn download_with_delay(url: &str, credentials: &Path, file: &Path, delay: Duration) -> anyhow::Result<()> {
    let authorization = authorization(credentials)?;
    let agent = agent();
    let mut attempt = 1;
    loop {
        match request(&agent, url, &authorization, file) {
            Ok(()) => return Ok(()),
            Err(failure) if failure.retry && attempt < ATTEMPTS => {
                std::thread::sleep(delay);
                attempt += 1;
            }
            Err(failure) => return Err(failure.error).with_context(|| format!("cannot download {url}")),
        }
    }
}

/// The value of the `Authorization` header from a file with the user name and the password on two lines.
fn authorization(credentials: &Path) -> anyhow::Result<String> {
    let content = fs::read_to_string(credentials).with_context(|| format!("cannot read {}", credentials.display()))?;
    let lines: Vec<&str> = content.lines().collect();
    let [user, password] = lines[..] else {
        return Err(anyhow!(
            "expected the user name and the password on two lines in {}",
            credentials.display()
        ));
    };
    ensure!(
        !user.is_empty() && !password.is_empty(),
        "the user name or the password is empty in {}",
        credentials.display()
    );
    Ok(format!("Basic {}", BASE64_STANDARD.encode(format!("{user}:{password}"))))
}

/// The cache redirector answers with a redirect to a signed URL of another host. The agent follows it and does not send
/// the credentials to that host.
fn agent() -> ureq::Agent {
    let tls = TlsConfig::builder()
        .unversioned_rustls_crypto_provider(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
        .build();
    ureq::Agent::config_builder()
        .tls_config(tls)
        .http_status_as_error(false)
        .user_agent("intellij-dist-tools-toolbox-feed")
        .timeout_resolve(Some(CONNECT_TIMEOUT))
        .timeout_connect(Some(CONNECT_TIMEOUT))
        .timeout_per_read(Some(READ_TIMEOUT))
        .build()
        .new_agent()
}

fn request(agent: &ureq::Agent, url: &str, authorization: &str, file: &Path) -> Result<(), Failure> {
    let mut response = agent
        .get(url)
        .header("Authorization", authorization)
        .call()
        .map_err(Failure::transient)?;
    let status = response.status();
    if !status.is_success() {
        return Err(Failure {
            error: anyhow!("status {status}"),
            retry: status.is_server_error() || status.as_u16() == 429,
        });
    }
    let mut output = File::create(file).map_err(Failure::transient)?;
    io::copy(&mut response.body_mut().as_reader(), &mut output).map_err(Failure::transient)?;
    Ok(())
}

#[cfg(test)]
mod tests;
