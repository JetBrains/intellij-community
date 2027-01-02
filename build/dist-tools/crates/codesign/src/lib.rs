// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Shared `codesign-client` execution: credentials parsing, transient error classification,
//! bounded exponential-backoff retries with jitter, single-file signing, and NSIS uninstaller signing.

use std::fs;
use std::io::ErrorKind;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, Result, bail};

pub const ACCOUNT_NAME: &str = "SERVICE_ACCOUNT_NAME";
pub const ACCOUNT_TOKEN: &str = "SERVICE_ACCOUNT_TOKEN";
pub const SERVICE_URL: &str = "SERVICE_URL";

pub const MAX_ATTEMPTS: usize = 6;
pub const RETRY_BASE_DELAYS: [Duration; MAX_ATTEMPTS - 1] = [
    Duration::from_secs(2),
    Duration::from_secs(5),
    Duration::from_secs(10),
    Duration::from_secs(20),
    Duration::from_secs(40),
];
pub const MAX_RETRY_JITTER_MS: u64 = 500;

/// The extension with the GPG key. With it, the service gives a detached signature in place of a signed file.
pub const GPG_KEY_IDENTITY: &str = "gpg-key-identity";

const TRANSIENT_PHRASES: &[&str] = &[
    "internal server error",
    "bad gateway",
    "service unavailable",
    "gateway timeout",
    "gateway time-out",
    "too many requests",
    "connection reset",
    "connection refused",
    "unexpected eof",
    "timed out",
    "tls handshake timeout",
    "i/o timeout",
    "client.timeout",
    "deadline exceeded",
    "broken pipe",
    "temporary failure in name resolution",
    "no such host",
    "server misbehaving",
    "eai_again",
    "client connection lost",
    "server sent goaway",
    "use of closed network connection",
    "network is unreachable",
    "host is unreachable",
    "no route to host",
    "forcibly closed",
];

const TRANSIENT_HTTP_CODES: &[&str] = &["429", "500", "502", "503", "504"];

const HTTP_STATUS_PREFIX_WORDS: &[&str] = &[
    "http",
    "status",
    "status_code",
    "statuscode",
    "code",
    "returned",
    "got",
    "received",
    "response",
    "error",
];

/// The account of the signing service, and the service URL when the credentials file states one.
pub struct Credentials {
    name: String,
    token: String,
    url: Option<String>,
}

/// The token never reaches a text.
impl std::fmt::Debug for Credentials {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("Credentials")
            .field("name", &self.name)
            .field("url", &self.url)
            .finish_non_exhaustive()
    }
}

impl Credentials {
    /// Reads the credentials file: one `key=value` per line, with the keys of `EnvSignProperties`.
    /// An error names the file and the key, never a value.
    pub fn read(path: &Path) -> Result<Self> {
        let text = match fs::read_to_string(path) {
            Ok(text) => text,
            Err(error) => {
                return Err(anyhow::Error::from(error).context(format!(
                    "cannot read the signing credentials {}, which must state {ACCOUNT_NAME} and {ACCOUNT_TOKEN}",
                    path.display()
                )));
            }
        };
        let (mut name, mut token, mut url) = (None, None, None);
        for line in text.lines().filter(|line| !line.trim().is_empty()) {
            let Some((key, value)) = line.split_once('=') else {
                bail!("the signing credentials {} hold a line that is not key=value", path.display());
            };
            let slot = match key.trim() {
                ACCOUNT_NAME => &mut name,
                ACCOUNT_TOKEN => &mut token,
                SERVICE_URL => &mut url,
                other => bail!("the signing credentials {} state the unknown key {other}", path.display()),
            };
            let value = value.trim();
            if !value.is_empty() {
                *slot = Some(value.to_owned());
            }
        }
        let missing: Vec<&str> = [(ACCOUNT_NAME, name.is_none()), (ACCOUNT_TOKEN, token.is_none())]
            .into_iter()
            .filter_map(|(key, absent)| absent.then_some(key))
            .collect();
        match (name, token) {
            (Some(name), Some(token)) => Ok(Self { name, token, url }),
            _ => bail!("the signing credentials {} do not state {}", path.display(), missing.join(" and ")),
        }
    }

    /// Returns the service account name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Returns the optional signing service URL.
    pub fn url(&self) -> Option<&str> {
        self.url.as_deref()
    }
}

/// Content type and extensions passed to `codesign-client`.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ClientOptions {
    pub content_type: String,
    pub extensions: Vec<(String, String)>,
}

impl ClientOptions {
    /// Parses a single `name=value` signing extension.
    pub fn parse_extension(raw: &str) -> Result<(String, String)> {
        let Some((name, value)) = raw.split_once('=') else {
            bail!("extension {raw:?} must have the form name=value");
        };
        if name.is_empty() || value.is_empty() {
            bail!("extension {raw:?} must have a non-empty name and value");
        }
        if name.contains(',') || value.contains(',') {
            bail!("extension {raw:?} holds a comma, which the signing client cannot pass");
        }
        Ok((name.to_owned(), value.to_owned()))
    }

    /// Reads the Windows signing section (`windows-content-type` and `windows-extension`) from a signing options file.
    pub fn read_windows(path: &Path) -> Result<Self> {
        let text = fs::read_to_string(path).with_context(|| format!("cannot read the signing options {}", path.display()))?;
        let mut content_type = None;
        let mut extensions = Vec::new();
        for (index, line) in text.lines().enumerate() {
            if line.is_empty() {
                continue;
            }
            let Some((key, value)) = line.split_once('=') else {
                continue;
            };
            match key {
                "windows-content-type" => {
                    if value.is_empty() {
                        bail!(
                            "the signing options {} line {}: windows-content-type has no value",
                            path.display(),
                            index + 1
                        );
                    }
                    content_type = Some(value.to_owned());
                }
                "windows-extension" => {
                    let parsed = Self::parse_extension(value)
                        .with_context(|| format!("the signing options {} line {}", path.display(), index + 1))?;
                    extensions.push(parsed);
                }
                _ => {}
            }
        }
        let content_type = content_type.with_context(|| format!("{} has no windows-content-type", path.display()))?;
        Ok(Self { content_type, extensions })
    }

    /// Formats `-denoted-content-type=...` and optional `-extensions=...` flags for `codesign-client`.
    pub fn to_arguments(&self) -> Vec<String> {
        let mut arguments = vec![format!("-denoted-content-type={}", self.content_type)];
        if !self.extensions.is_empty() {
            let joined = self
                .extensions
                .iter()
                .map(|(name, value)| format!("{name}={value}"))
                .collect::<Vec<_>>()
                .join(",");
            arguments.push(format!("-extensions={joined}"));
        }
        arguments
    }
}

/// Source of Windows signing options: either a `--sign-options` file or inline CLI options.
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum WindowsSignOptions<'a> {
    File(&'a Path),
    Inline(ClientOptions),
}

impl WindowsSignOptions<'_> {
    /// Resolves this options source into validated [`ClientOptions`].
    pub fn resolve(&self) -> Result<ClientOptions> {
        match self {
            Self::File(path) => ClientOptions::read_windows(path),
            Self::Inline(options) => {
                if options.content_type.is_empty() {
                    bail!("signing content type must not be empty");
                }
                for (name, value) in &options.extensions {
                    if name.is_empty() || value.is_empty() {
                        bail!("signing extension ({name:?}, {value:?}) must have a non-empty name and value");
                    }
                    if name.contains(',') || value.contains(',') {
                        bail!("signing extension ({name:?}, {value:?}) holds a comma, which the signing client cannot pass");
                    }
                }
                Ok(options.clone())
            }
        }
    }
}

/// Parameters for [`sign_file`] and [`sign_file_with_sleep`].
pub struct SignFileRequest<'a> {
    pub client: &'a Path,
    pub options: &'a ClientOptions,
    /// When `None`, `codesign-client` inherits the environment of the current process.
    pub credentials: Option<&'a Credentials>,
    /// Working directory for `codesign-client`; signed files are written under `<work_dir>/signed`.
    pub work_dir: &'a Path,
    /// Input file to sign.
    pub file: &'a Path,
}

/// Signs `request.file` with `codesign-client` and returns the path of the signed output file.
///
/// Transient server and transport errors are retried up to [`MAX_ATTEMPTS`] times with a clean
/// `-signed-files-dir` before each attempt.
pub fn sign_file(request: &SignFileRequest<'_>) -> Result<PathBuf> {
    sign_file_with_sleep(request, &std::thread::sleep)
}

/// Like [`sign_file`], with an injectable sleep function for deterministic tests.
pub fn sign_file_with_sleep(request: &SignFileRequest<'_>, sleep: &(impl Fn(Duration) + ?Sized)) -> Result<PathBuf> {
    let Some(name) = request.file.file_name() else {
        bail!("file path has no file name: {}", request.file.display());
    };
    let client = std::path::absolute(request.client).with_context(|| request.client.display().to_string())?;
    let file = std::path::absolute(request.file).with_context(|| request.file.display().to_string())?;
    let work_dir = std::path::absolute(request.work_dir).with_context(|| request.work_dir.display().to_string())?;
    fs::create_dir_all(&work_dir).with_context(|| format!("cannot create {}", work_dir.display()))?;
    let signed_dir = work_dir.join("signed");
    let option_arguments = request.options.to_arguments();

    let mut attempt = 1;
    loop {
        reset_directory(&signed_dir)?;
        let mut command = Command::new(&client);
        command
            .arg("-log-format=text")
            .arg(format!("-signed-files-dir={}", signed_dir.display()));
        if let Some(url) = request.credentials.and_then(Credentials::url) {
            command.arg(format!("-server-url={url}"));
        }
        // The client stops reading flags at the first file, so the file comes last.
        command.args(&option_arguments).arg(&file).current_dir(&work_dir);
        if let Some(credentials) = request.credentials {
            command.env(ACCOUNT_NAME, &credentials.name).env(ACCOUNT_TOKEN, &credentials.token);
        }
        let output = command
            .output()
            .with_context(|| format!("cannot run the signing client {}", request.client.display()))?;
        if output.status.success() {
            let signed = signed_dir.join(name);
            if !signed.is_file() {
                bail!("the signing client wrote no {}", signed.display());
            }
            return Ok(signed);
        }
        let combined_output = format!(
            "{}{}",
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
        if attempt < MAX_ATTEMPTS && is_transient_failure(&combined_output) {
            sleep(retry_delay(attempt - 1));
            attempt += 1;
            continue;
        }
        if attempt == 1 {
            bail!("the signing client exited with {}:\n{combined_output}", output.status);
        }
        bail!(
            "the signing client exited with {} after {attempt} attempts:\n{combined_output}",
            output.status
        );
    }
}

/// Parameters for [`sign_uninstaller`] and [`sign_uninstaller_with_sleep`].
pub struct SignUninstallerRequest<'a> {
    /// Temporary uninstaller path supplied by NSIS (`%1` in `!uninstfinalize`).
    pub target: &'a Path,
    /// Published copy destination for the signed uninstaller.
    pub copy_out: &'a Path,
    /// Working directory where the unsigned copy is staged as `Uninstall.exe` and signed.
    pub work_dir: &'a Path,
    /// Path to `codesign-client`.
    pub client: &'a Path,
    /// Signing content type and extensions.
    pub options: WindowsSignOptions<'a>,
    /// Optional credentials file; when `None`, `codesign-client` inherits the process environment.
    pub credentials: Option<&'a Path>,
}

/// Moves `request.target` to `<work_dir>/Uninstall.exe`, signs it via [`sign_file`], copies the signed
/// uninstaller to `request.copy_out`, and moves the signed file back to `request.target`.
///
/// Moving the target away before signing guarantees NSIS fails if signing does not complete.
pub fn sign_uninstaller(request: &SignUninstallerRequest<'_>) -> Result<()> {
    sign_uninstaller_with_sleep(request, &std::thread::sleep)
}

/// Like [`sign_uninstaller`], with an injectable sleep function for deterministic tests.
pub fn sign_uninstaller_with_sleep(request: &SignUninstallerRequest<'_>, sleep: &(impl Fn(Duration) + ?Sized)) -> Result<()> {
    let client_options = request.options.resolve()?;
    let credentials = request.credentials.map(Credentials::read).transpose()?;
    fs::create_dir_all(request.work_dir).with_context(|| format!("cannot create {}", request.work_dir.display()))?;

    let staged = request.work_dir.join("Uninstall.exe");
    move_replace(request.target, &staged)?;

    let signed = sign_file_with_sleep(
        &SignFileRequest {
            client: request.client,
            options: &client_options,
            credentials: credentials.as_ref(),
            work_dir: request.work_dir,
            file: &staged,
        },
        sleep,
    )?;

    copy_replace(&signed, request.copy_out)?;
    let _ = fs::remove_file(&staged);
    move_replace(&signed, request.target)?;
    Ok(())
}

/// Deletes any previous contents of `path` and recreates it as an empty directory.
pub fn reset_directory(path: &Path) -> Result<()> {
    match fs::remove_dir_all(path) {
        Ok(()) => {}
        Err(error) if error.kind() == ErrorKind::NotFound => {}
        Err(error) => {
            return Err(anyhow::Error::from(error).context(format!("cannot clean {}", path.display())));
        }
    }
    fs::create_dir_all(path).with_context(|| format!("cannot create {}", path.display()))
}

/// Computes the backoff delay before retry `retry_index` (0-based) with bounded jitter to spread concurrent retries.
pub fn retry_delay(retry_index: usize) -> Duration {
    static JITTER_COUNTER: AtomicU64 = AtomicU64::new(0);
    let base = RETRY_BASE_DELAYS[retry_index.min(RETRY_BASE_DELAYS.len() - 1)];
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |time| u64::from(time.subsec_nanos()));
    let counter = JITTER_COUNTER.fetch_add(1, Ordering::Relaxed);
    let seed = nanos.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(
        u64::from(std::process::id()).wrapping_mul(1_442_695_040_888_963_407) ^ counter.wrapping_mul(2_862_933_555_777_941_757),
    );
    base + Duration::from_millis(seed % MAX_RETRY_JITTER_MS)
}

/// Returns true when `codesign-client` output indicates a transient server or network failure that can be retried.
///
/// Client and authentication errors such as HTTP 400, 401, 403, and 404 return false so they fail immediately.
pub fn is_transient_failure(output: &str) -> bool {
    let lower = output.to_ascii_lowercase();
    if TRANSIENT_PHRASES.iter().any(|phrase| lower.contains(phrase)) {
        return true;
    }
    if contains_transient_http_status(&lower) {
        return true;
    }
    if contains_standalone_timeout(&lower) {
        return true;
    }
    contains_connection_eof(&lower)
}

fn contains_transient_http_status(lower: &str) -> bool {
    let bytes = lower.as_bytes();
    for code in TRANSIENT_HTTP_CODES {
        let mut search_from = 0;
        while let Some(offset) = lower[search_from..].find(code) {
            let start = search_from + offset;
            let end = start + code.len();
            search_from = end;

            let before_is_alnum = start > 0 && bytes[start - 1].is_ascii_alphanumeric();
            let after_is_alnum = end < bytes.len() && bytes[end].is_ascii_alphanumeric();
            if before_is_alnum || after_is_alnum {
                continue;
            }
            if lower[..start].ends_with("<title>") {
                return true;
            }
            let prefix = lower[..start].trim_end_matches([' ', '\t', ':', '=', '(', '"', '\'']);
            let word_start = prefix
                .as_bytes()
                .iter()
                .rposition(|byte| !byte.is_ascii_alphanumeric() && !matches!(byte, b'_' | b'/' | b'.'))
                .map_or(0, |index| index + 1);
            let word = &prefix[word_start..];
            if word.starts_with("http/") || HTTP_STATUS_PREFIX_WORDS.contains(&word) {
                return true;
            }
        }
    }
    false
}

fn contains_standalone_timeout(lower: &str) -> bool {
    const NEEDLE: &str = "timeout";
    let bytes = lower.as_bytes();
    let mut search_from = 0;
    while let Some(offset) = lower[search_from..].find(NEEDLE) {
        let start = search_from + offset;
        let end = start + NEEDLE.len();
        search_from = end;

        let before_blocks =
            start > 0 && (bytes[start - 1].is_ascii_alphanumeric() || matches!(bytes[start - 1], b'/' | b'\\' | b'-' | b'_' | b'.'));
        let after_blocks = end < bytes.len() && (bytes[end].is_ascii_alphanumeric() || matches!(bytes[end], b'-' | b'_' | b'.'));
        if !before_blocks && !after_blocks {
            return true;
        }
    }
    false
}

fn contains_connection_eof(lower: &str) -> bool {
    const NEEDLE: &str = ": eof";
    let bytes = lower.as_bytes();
    let mut search_from = 0;
    while let Some(offset) = lower[search_from..].find(NEEDLE) {
        let end = search_from + offset + NEEDLE.len();
        search_from = end;
        if end == bytes.len() || (!bytes[end].is_ascii_alphanumeric() && bytes[end] != b'_') {
            return true;
        }
    }
    false
}

fn copy_replace(source: &Path, destination: &Path) -> Result<()> {
    if let Some(parent) = destination.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    if destination.exists() {
        let _ = fs::remove_file(destination);
    }
    fs::copy(source, destination).with_context(|| format!("cannot copy {} to {}", source.display(), destination.display()))?;
    Ok(())
}

fn move_replace(source: &Path, destination: &Path) -> Result<()> {
    if let Some(parent) = destination.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    if fs::rename(source, destination).is_ok() {
        return Ok(());
    }
    copy_replace(source, destination)?;
    fs::remove_file(source).with_context(|| format!("cannot remove {}", source.display()))?;
    Ok(())
}

#[cfg(test)]
mod tests;
