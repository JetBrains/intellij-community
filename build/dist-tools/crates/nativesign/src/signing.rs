// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing of the planned files with the signing client, before the tool writes its outputs.
//!
//! The client is the command line client of the JetBrains signing service. It reads the account from the environment
//! variables `SERVICE_ACCOUNT_NAME` and `SERVICE_ACCOUNT_TOKEN`, as `EnvSignProperties` of JetSign does. The tool reads
//! them from the credentials file of `--sign-credentials` at run time, so they never enter the action key.

use std::borrow::Cow;
use std::fs;
use std::io::{ErrorKind, Write as _};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, bail};
use flate2::Compression;
use flate2::write::GzEncoder;
use nativesig::{Kind, State};

use crate::PlannedFile;
use crate::options::{ENTITLEMENTS_EXTENSION, Profile, SignOptions};

/// The signing client, its options and the credentials file of one run, and the list file of the signed files.
#[derive(Debug)]
pub struct Signing {
    pub client: PathBuf,
    pub options: PathBuf,
    pub credentials: PathBuf,
    /// The output that names each file that the run signed, one relative path per line, for [`crate::check`].
    pub signed_files: PathBuf,
}

/// Which native binary kinds [`sign_with_policy`] selects for signing.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum KindFilter {
    /// Both macOS Mach-O and Windows PE binaries.
    #[default]
    All,
    /// Only macOS Mach-O binaries.
    Mac,
    /// Only Windows PE binaries.
    Windows,
}

impl KindFilter {
    pub fn matches(self, kind: Kind) -> bool {
        match self {
            Self::All => true,
            Self::Mac => kind == Kind::Mac,
            Self::Windows => matches!(kind, Kind::Windows | Kind::PowerShell),
        }
    }
}

/// Controls which native binary kinds are signed and whether the signed output is verified.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct SignPolicy {
    pub kinds: KindFilter,
    /// When true, each file written by the signing client must report [`State::Signed`].
    pub verify_signed: bool,
}

/// The account of the signing service, and the service URL when the credentials file states one.
struct Credentials {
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

const ACCOUNT_NAME: &str = "SERVICE_ACCOUNT_NAME";
const ACCOUNT_TOKEN: &str = "SERVICE_ACCOUNT_TOKEN";
const SERVICE_URL: &str = "SERVICE_URL";

const MAX_CONCURRENT_SIGNINGS: usize = 8;
const MAX_SIGN_ATTEMPTS: usize = 4;
const RETRY_BASE_DELAYS: [Duration; MAX_SIGN_ATTEMPTS - 1] = [Duration::from_secs(2), Duration::from_secs(5), Duration::from_secs(10)];
const MAX_RETRY_JITTER_MS: u64 = 500;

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

impl Credentials {
    /// Reads the credentials file: one `key=value` per line, with the keys of `EnvSignProperties`. An error names the
    /// file and the key, never a value.
    fn read(path: &Path) -> anyhow::Result<Self> {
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
}

/// Signs each planned file that a signing client signs, in place, and returns the relative path of each file that it
/// signed, in the plan order. A file is signed when it carries no signature: a Mach-O binary without a CMS signature, or a
/// Windows file without a certificate table. A file with a signature of any signer stays as it is.
///
/// The selection follows the build scripts: `recursivelySignMacBinaries` signs the Mach-O binaries that are not signed,
/// and `signWindowsBinaries` signs the Windows binaries without a valid signature. The tool does not verify a signature,
/// so a file with an invalid one stays as it is too.
pub fn sign(files: &mut [PlannedFile<'_>], signing: &Signing) -> anyhow::Result<Vec<String>> {
    sign_with_policy(files, signing, SignPolicy::default())
}

/// Signs each planned file accepted by `policy.kinds` that carries no signature, in place, and returns the relative path
/// of each file that it signed, in the plan order. When `policy.verify_signed` is true, each file written by the client
/// must report [`State::Signed`].
pub fn sign_with_policy(files: &mut [PlannedFile<'_>], signing: &Signing, policy: SignPolicy) -> anyhow::Result<Vec<String>> {
    sign_with_policy_with_sleep(files, signing, policy, &std::thread::sleep)
}

fn sign_with_policy_with_sleep(
    files: &mut [PlannedFile<'_>],
    signing: &Signing,
    policy: SignPolicy,
    sleep: &(impl Fn(Duration) + Sync),
) -> anyhow::Result<Vec<String>> {
    let options = SignOptions::read(&signing.options)?;
    let credentials = Credentials::read(&signing.credentials)?;
    let mut selected = Vec::new();
    for (index, planned) in files.iter().enumerate() {
        let path = &planned.file.relative_path;
        let name = path.rsplit('/').next().unwrap_or(path);
        let Some(kind) = nativesig::candidate_kind(name, &planned.data).with_context(|| path.clone())? else {
            continue;
        };
        if !policy.kinds.matches(kind) {
            continue;
        }
        if nativesig::state(kind, &planned.data).with_context(|| path.clone())? == State::Unsigned {
            selected.push((index, kind));
        }
    }
    if selected.is_empty() {
        return Ok(Vec::new());
    }
    let mac_arguments = client_arguments(&options.mac, options.content_type(Kind::Mac))?;
    let windows_arguments = client_arguments(&options.windows, options.content_type(Kind::Windows))?;
    let powershell_arguments = client_arguments(&options.windows, options.content_type(Kind::PowerShell))?;
    // Each client runs in its staging directory, so a relative path of the exec root must become absolute.
    let client = std::path::absolute(&signing.client).with_context(|| signing.client.display().to_string())?;
    let staging = Staging::create()?;
    let worker_count = selected.len().min(MAX_CONCURRENT_SIGNINGS);
    let next_task = AtomicUsize::new(0);
    let failed = AtomicBool::new(false);
    type WorkerOutcome = (usize, anyhow::Result<Vec<u8>>);

    let worker_results: Vec<anyhow::Result<Vec<WorkerOutcome>>> = std::thread::scope(|scope| {
        // Start every worker before joining any of them.
        let handles: Vec<_> = (0..worker_count)
            .map(|_| {
                let selected = &selected;
                let files = &*files;
                let mac_arguments = &mac_arguments;
                let windows_arguments = &windows_arguments;
                let powershell_arguments = &powershell_arguments;
                let client = &client;
                let credentials = &credentials;
                let staging_path = &staging.path;
                let next_task = &next_task;
                let failed = &failed;
                scope.spawn(move || {
                    let mut completed = Vec::new();
                    while !failed.load(Ordering::Relaxed) {
                        let slot = next_task.fetch_add(1, Ordering::Relaxed);
                        let Some(&(index, kind)) = selected.get(slot) else {
                            break;
                        };
                        let planned = &files[index];
                        let arguments = match kind {
                            Kind::Mac => mac_arguments,
                            Kind::Windows => windows_arguments,
                            Kind::PowerShell => powershell_arguments,
                        };
                        let directory = staging_path.join(index.to_string());
                        let result = sign_one_with_sleep(
                            client,
                            credentials,
                            arguments,
                            &directory,
                            &planned.file.relative_path,
                            &planned.data,
                            sleep,
                        )
                        .with_context(|| format!("cannot sign {}", planned.file.relative_path));
                        if result.is_err() {
                            failed.store(true, Ordering::Relaxed);
                        }
                        completed.push((slot, result));
                    }
                    completed
                })
            })
            .collect();
        handles
            .into_iter()
            .map(|handle| match handle.join() {
                Ok(completed) => Ok(completed),
                Err(_) => Err(anyhow::anyhow!("the signing thread panicked")),
            })
            .collect()
    });
    let mut ordered: Vec<Option<anyhow::Result<Vec<u8>>>> = (0..selected.len()).map(|_| None).collect();
    for worker_result in worker_results {
        for (slot, result) in worker_result? {
            ordered[slot] = Some(result);
        }
    }
    if let Some(error) = ordered.iter_mut().find_map(|slot| match slot {
        Some(Err(_)) => slot.take().and_then(Result::err),
        _ => None,
    }) {
        return Err(error);
    }
    let mut signed = Vec::with_capacity(selected.len());
    for ((index, kind), slot_result) in selected.into_iter().zip(ordered) {
        let bytes = slot_result.ok_or_else(|| anyhow::anyhow!("a signing task produced no result"))??;
        if policy.verify_signed {
            let path = &files[index].file.relative_path;
            match nativesig::state(kind, &bytes).with_context(|| format!("cannot verify signature of {path}"))? {
                State::Signed(_) => {}
                State::Unsigned => bail!("signing client returned an unsigned file for {path}"),
            }
        }
        files[index].data = Cow::Owned(bytes);
        signed.push(files[index].file.relative_path.clone());
    }
    Ok(signed)
}

/// The client arguments of one kind: the content type and the extensions, with the entitlements file encoded.
fn client_arguments(profile: &Profile, content_type: &str) -> anyhow::Result<Vec<String>> {
    let mut extensions: Vec<String> = profile.extensions.iter().map(|(name, value)| format!("{name}={value}")).collect();
    if let Some(entitlements) = &profile.entitlements {
        extensions.push(format!("{ENTITLEMENTS_EXTENSION}={}", encode_file_extension(entitlements)?));
    }
    let mut arguments = vec![format!("-denoted-content-type={content_type}")];
    if !extensions.is_empty() {
        arguments.push(format!("-extensions={}", extensions.join(",")));
    }
    Ok(arguments)
}

/// The value of a file extension of the client: the Base64 text of the gzip bytes of the file, as
/// `SignParametersExpandFiles` of JetSign encodes it. The client passes the value to the service as it is.
fn encode_file_extension(path: &Path) -> anyhow::Result<String> {
    let content = fs::read(path).with_context(|| format!("cannot read the entitlements {}", path.display()))?;
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(&content)?;
    Ok(base64(&encoder.finish()?))
}

/// The standard Base64 text of `bytes`, with padding. It is written by hand, because no locked crate encodes Base64 and
/// the tool encodes one small file.
pub fn base64(bytes: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut text = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for chunk in bytes.chunks(3) {
        let group = chunk
            .iter()
            .enumerate()
            .fold(0_u32, |group, (index, byte)| group | u32::from(*byte) << (16 - 8 * index));
        for position in 0..4 {
            if position <= chunk.len() {
                text.push(char::from(ALPHABET[(group >> (18 - 6 * position) & 0x3f) as usize]));
            } else {
                text.push('=');
            }
        }
    }
    text
}

/// Signs the bytes `data` of the file `relative_path` in `directory` and returns the signed bytes.
///
/// The client takes a file and writes the signed copy into the directory of `-signed-files-dir` under the same name.
/// Its output goes into the error of a failed run only, so a run that succeeds prints nothing. Transient server and
/// transport errors are retried up to [`MAX_SIGN_ATTEMPTS`] times with a clean `-signed-files-dir` on each attempt.
fn sign_one_with_sleep(
    client: &Path,
    credentials: &Credentials,
    arguments: &[String],
    directory: &Path,
    relative_path: &str,
    data: &[u8],
    sleep: &(impl Fn(Duration) + Sync),
) -> anyhow::Result<Vec<u8>> {
    let name = relative_path.rsplit('/').next().unwrap_or(relative_path);
    let signed_directory = directory.join("signed");
    let unsigned = directory.join(name);
    fs::create_dir_all(directory).with_context(|| directory.display().to_string())?;
    fs::write(&unsigned, data).with_context(|| unsigned.display().to_string())?;

    let mut attempt = 1;
    loop {
        reset_directory(&signed_directory)?;
        let mut command = Command::new(client);
        command
            .arg("-log-format=text")
            .arg(format!("-signed-files-dir={}", signed_directory.display()));
        if let Some(url) = &credentials.url {
            command.arg(format!("-server-url={url}"));
        }
        // The client stops reading flags at the first file, so the file comes last.
        command
            .args(arguments)
            .arg(&unsigned)
            .current_dir(directory)
            .env(ACCOUNT_NAME, &credentials.name)
            .env(ACCOUNT_TOKEN, &credentials.token);
        let output = command
            .output()
            .with_context(|| format!("cannot run the signing client {}", client.display()))?;
        if output.status.success() {
            let signed = signed_directory.join(name);
            return fs::read(&signed).with_context(|| format!("the signing client wrote no {}", signed.display()));
        }
        let combined_output = format!(
            "{}{}",
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
        if attempt < MAX_SIGN_ATTEMPTS && is_transient_client_failure(&combined_output) {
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

/// Deletes any previous contents of `path` and recreates it as an empty directory.
fn reset_directory(path: &Path) -> anyhow::Result<()> {
    match fs::remove_dir_all(path) {
        Ok(()) => {}
        Err(error) if error.kind() == ErrorKind::NotFound => {}
        Err(error) => {
            return Err(anyhow::Error::from(error).context(format!("cannot clean {}", path.display())));
        }
    }
    fs::create_dir_all(path).with_context(|| path.display().to_string())
}

/// Computes the backoff delay before retry `retry_index` (0-based) with light jitter to spread concurrent retries.
fn retry_delay(retry_index: usize) -> Duration {
    static JITTER_COUNTER: AtomicU64 = AtomicU64::new(0);
    let base = RETRY_BASE_DELAYS[retry_index];
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |time| u64::from(time.subsec_nanos()));
    let counter = JITTER_COUNTER.fetch_add(1, Ordering::Relaxed);
    let seed = nanos.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(
        u64::from(std::process::id()).wrapping_mul(1_442_695_040_888_963_407) ^ counter.wrapping_mul(2_862_933_555_777_941_757),
    );
    base + Duration::from_millis(seed % MAX_RETRY_JITTER_MS)
}

/// Returns true when the signing client output indicates a transient server or network failure that can be retried.
///
/// Client and authentication errors such as HTTP 400, 401, 403, and 404 return false so they fail immediately.
fn is_transient_client_failure(output: &str) -> bool {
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

        let before_blocks = start > 0 && (bytes[start - 1].is_ascii_alphanumeric() || matches!(bytes[start - 1], b'/' | b'\\'));
        let after_blocks = end < bytes.len() && bytes[end].is_ascii_alphanumeric();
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

/// The directory of the unsigned and the signed copies. The drop deletes it.
struct Staging {
    path: PathBuf,
}

impl Staging {
    /// Creates a new directory in the temporary directory of the system. An action that signs runs without the sandbox,
    /// so the directory stays outside the output tree of Bazel.
    ///
    /// The name holds the process, the time and a counter of the process. The clock of macOS counts microseconds, so the
    /// counter keeps two directories of one process apart. The creation fails when the directory exists.
    fn create() -> anyhow::Result<Self> {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let nanos = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |time| time.as_nanos());
        let index = NEXT.fetch_add(1, Ordering::Relaxed);
        let name = format!("native-files-sign-{}-{nanos}-{index}", std::process::id());
        let path = std::env::temp_dir().join(name);
        fs::create_dir(&path).with_context(|| format!("cannot create {}", path.display()))?;
        Ok(Self { path })
    }
}

impl Drop for Staging {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

#[cfg(test)]
mod tests;
