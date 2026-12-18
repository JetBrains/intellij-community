// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing of the planned files with the signing client, before the tool writes its outputs.
//!
//! The client is the command line client of the JetBrains signing service. It reads the account from the environment
//! variables `SERVICE_ACCOUNT_NAME` and `SERVICE_ACCOUNT_TOKEN`, as `EnvSignProperties` of JetSign does. The tool reads
//! them from the credentials file of `--sign-credentials` at run time, so they never enter the action key.

use std::borrow::Cow;
use std::fs;
use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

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
    let results: Vec<anyhow::Result<Vec<u8>>> = std::thread::scope(|scope| {
        #[expect(clippy::needless_collect, reason = "every thread starts before the first join")]
        let handles: Vec<_> = selected
            .iter()
            .map(|&(index, kind)| {
                let planned = &files[index];
                let arguments = match kind {
                    Kind::Mac => &mac_arguments,
                    Kind::Windows => &windows_arguments,
                    Kind::PowerShell => &powershell_arguments,
                };
                let directory = staging.path.join(index.to_string());
                let client = &client;
                let credentials = &credentials;
                scope.spawn(move || {
                    sign_one(
                        client,
                        credentials,
                        arguments,
                        &directory,
                        &planned.file.relative_path,
                        &planned.data,
                    )
                    .with_context(|| format!("cannot sign {}", planned.file.relative_path))
                })
            })
            .collect();
        handles
            .into_iter()
            .map(|handle| {
                handle
                    .join()
                    .unwrap_or_else(|_| Err(anyhow::anyhow!("the signing thread panicked")))
            })
            .collect()
    });
    let mut signed = Vec::with_capacity(selected.len());
    for ((index, kind), result) in selected.into_iter().zip(results) {
        let bytes = result?;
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
/// Its output goes into the error of a failed run only, so a run that succeeds prints nothing.
fn sign_one(
    client: &Path,
    credentials: &Credentials,
    arguments: &[String],
    directory: &Path,
    relative_path: &str,
    data: &[u8],
) -> anyhow::Result<Vec<u8>> {
    let name = relative_path.rsplit('/').next().unwrap_or(relative_path);
    let signed_directory = directory.join("signed");
    fs::create_dir_all(&signed_directory).with_context(|| signed_directory.display().to_string())?;
    let unsigned = directory.join(name);
    fs::write(&unsigned, data).with_context(|| unsigned.display().to_string())?;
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
    if !output.status.success() {
        bail!(
            "the signing client exited with {}:\n{}{}",
            output.status,
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
    }
    let signed = signed_directory.join(name);
    fs::read(&signed).with_context(|| format!("the signing client wrote no {}", signed.display()))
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
