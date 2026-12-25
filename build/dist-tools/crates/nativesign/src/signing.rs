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
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, bail};
use codesign::{ClientOptions, Credentials, SignFileRequest, sign_file_with_sleep};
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
    /// When true, a file with a signature is signed again.
    pub resign: bool,
}

pub(crate) const MAX_CONCURRENT_SIGNINGS: usize = 8;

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

/// Signs each planned file accepted by `policy.kinds` that carries no signature, or every such file with `policy.resign`, in place, and returns the relative path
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
        if policy.resign || nativesig::state(kind, &planned.data).with_context(|| path.clone())? == State::Unsigned {
            selected.push((index, kind));
        }
    }
    if selected.is_empty() {
        return Ok(Vec::new());
    }
    let mac_options = client_options(&options.mac, options.content_type(Kind::Mac))?;
    let windows_options = client_options(&options.windows, options.content_type(Kind::Windows))?;
    let powershell_options = client_options(&options.windows, options.content_type(Kind::PowerShell))?;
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
                let mac_options = &mac_options;
                let windows_options = &windows_options;
                let powershell_options = &powershell_options;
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
                        let client_opts = match kind {
                            Kind::Mac => mac_options,
                            Kind::Windows => windows_options,
                            Kind::PowerShell => powershell_options,
                        };
                        let directory = staging_path.join(index.to_string());
                        let result = sign_one_with_sleep(
                            client,
                            credentials,
                            client_opts,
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

/// The client options of one kind: the content type and the extensions, with the entitlements file encoded.
pub(crate) fn client_options(profile: &Profile, content_type: &str) -> anyhow::Result<ClientOptions> {
    let mut extensions = profile.extensions.clone();
    if let Some(entitlements) = &profile.entitlements {
        extensions.push((ENTITLEMENTS_EXTENSION.to_owned(), encode_file_extension(entitlements)?));
    }
    Ok(ClientOptions {
        content_type: content_type.to_owned(),
        extensions,
    })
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
pub(crate) fn sign_one_with_sleep(
    client: &Path,
    credentials: &Credentials,
    options: &ClientOptions,
    directory: &Path,
    relative_path: &str,
    data: &[u8],
    sleep: &(impl Fn(Duration) + Sync),
) -> anyhow::Result<Vec<u8>> {
    let name = relative_path.rsplit('/').next().unwrap_or(relative_path);
    let unsigned = directory.join(name);
    fs::create_dir_all(directory).with_context(|| directory.display().to_string())?;
    fs::write(&unsigned, data).with_context(|| unsigned.display().to_string())?;
    let signed = sign_file_with_sleep(
        &SignFileRequest {
            client,
            options,
            credentials: Some(credentials),
            work_dir: directory,
            file: &unsigned,
        },
        sleep,
    )?;
    fs::read(&signed).with_context(|| format!("cannot read signed file {}", signed.display()))
}

/// The directory of the unsigned and the signed copies. The drop deletes it.
pub(crate) struct Staging {
    pub(crate) path: PathBuf,
}

impl Staging {
    /// Creates a new directory in the temporary directory of the system. An action that signs runs without the sandbox,
    /// so the directory stays outside the output tree of Bazel.
    ///
    /// The name holds the process, the time and a counter of the process. The clock of macOS counts microseconds, so the
    /// counter keeps two directories of one process apart. The creation fails when the directory exists.
    pub(crate) fn create() -> anyhow::Result<Self> {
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
