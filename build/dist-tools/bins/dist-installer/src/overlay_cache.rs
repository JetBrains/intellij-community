// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Content-addressed single-flight disk cache for `sign-native-jar --overlay --cache-dir=<dir>`.

use std::fmt::Write as _;
use std::fs::{self, File, OpenOptions};
use std::io::{ErrorKind, Read as _};
use std::path::Path;

use anyhow::{Context as _, Result};
use nativesign::options::SignOptions;
use nativesign::overlay::{self, Input};
use nativesign::signing::{KindFilter, SignPolicy, Signing};
use sha2::{Digest as _, Sha256};

const CACHE_FORMAT_VERSION: &[u8] = b"v1";

/// Signs `input` into `overlay` using a content-addressed single-flight cache in `cache_dir`.
///
/// Each cache entry stores three files under `cache_dir`:
/// - `<key>.lock`: advisory file lock for single-flight coordination across threads and processes
/// - `<key>.signed`: newline-separated sorted list of signed entry names
/// - `<key>.zip`: commit artifact containing the signed overlay zip (valid even when empty)
pub(crate) fn write_cached_overlay(
    input: &Input,
    overlay: &Path,
    cache_dir: &Path,
    signing: &Signing,
    policy: SignPolicy,
    write_signed_files: bool,
) -> Result<Vec<String>> {
    overlay::ensure_distinct_paths(input.path(), overlay, "overlay")?;
    let key = compute_cache_key(input, &signing.options, policy)?;
    fs::create_dir_all(cache_dir).with_context(|| format!("cannot create {}", cache_dir.display()))?;

    let lock_path = cache_dir.join(format!("{key}.lock"));
    let signed_path = cache_dir.join(format!("{key}.signed"));
    let zip_path = cache_dir.join(format!("{key}.zip"));

    let lock_file = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .open(&lock_path)
        .with_context(|| format!("cannot open {}", lock_path.display()))?;

    // Fast path: concurrent readers serve cache hits under a shared lock.
    lock_file
        .lock_shared()
        .with_context(|| format!("cannot lock {}", lock_path.display()))?;
    if zip_path.is_file() && signed_path.is_file() {
        return materialize_hit(&zip_path, &signed_path, overlay, signing, write_signed_files);
    }
    lock_file
        .unlock()
        .with_context(|| format!("cannot unlock {}", lock_path.display()))?;

    // Slow path: serialize writers on the cache key so only one caller signs on a miss.
    lock_file.lock().with_context(|| format!("cannot lock {}", lock_path.display()))?;
    if zip_path.is_file() && signed_path.is_file() {
        return materialize_hit(&zip_path, &signed_path, overlay, signing, write_signed_files);
    }

    let temp_zip = overlay::temp_sibling(&zip_path);
    let temp_signed = overlay::temp_sibling(&signed_path);
    let publish_result = (|| -> Result<Vec<String>> {
        let signed_files = overlay::write_overlay_with_policy(input, &temp_zip, signing, policy, false)?;
        write_signed_files_list(&temp_signed, &signed_files)?;
        overlay::replace_file(&temp_signed, &signed_path)?;
        // Publish `<key>.zip` last so it acts as the atomic commit marker.
        overlay::replace_file(&temp_zip, &zip_path)?;
        Ok(signed_files)
    })();
    if publish_result.is_err() {
        let _ = fs::remove_file(&temp_zip);
        let _ = fs::remove_file(&temp_signed);
    }
    let signed_files = publish_result?;
    copy_file_atomically(&zip_path, overlay)?;
    if write_signed_files {
        write_signed_files_list(&signing.signed_files, &signed_files)?;
    }
    Ok(signed_files)
}

fn materialize_hit(
    zip_path: &Path,
    signed_path: &Path,
    overlay: &Path,
    signing: &Signing,
    write_signed_files: bool,
) -> Result<Vec<String>> {
    let signed_files = read_signed_files_list(signed_path)?;
    copy_file_atomically(zip_path, overlay)?;
    if write_signed_files {
        write_signed_files_list(&signing.signed_files, &signed_files)?;
    }
    Ok(signed_files)
}

fn compute_cache_key(input: &Input, options_path: &Path, policy: SignPolicy) -> Result<String> {
    let mut hasher = Sha256::new();
    update_len_prefixed(&mut hasher, CACHE_FORMAT_VERSION);
    let mode: &[u8] = match input {
        Input::Library(_) => b"library",
        Input::Candidates(_) => b"candidates",
    };
    update_len_prefixed(&mut hasher, mode);
    hasher.update(hash_file(input.path())?);

    let options_bytes = fs::read(options_path).with_context(|| format!("cannot read the signing options {}", options_path.display()))?;
    update_len_prefixed(&mut hasher, &options_bytes);
    let parsed_options = SignOptions::read(options_path)?;
    for entitlements in [
        parsed_options.mac.entitlements.as_deref(),
        parsed_options.windows.entitlements.as_deref(),
    ] {
        match entitlements {
            None => hasher.update([0_u8]),
            Some(path) => match hash_file_optional(path)? {
                Some(digest) => {
                    hasher.update([1_u8]);
                    hasher.update(digest);
                }
                None => hasher.update([2_u8]),
            },
        }
    }

    let kinds: &[u8] = match policy.kinds {
        KindFilter::All => b"all",
        KindFilter::Mac => b"mac",
        KindFilter::Windows => b"windows",
    };
    update_len_prefixed(&mut hasher, kinds);
    hasher.update([u8::from(policy.verify_signed)]);

    Ok(hex_lower(&hasher.finalize()))
}

fn update_len_prefixed(hasher: &mut Sha256, bytes: &[u8]) {
    hasher.update((bytes.len() as u64).to_le_bytes());
    hasher.update(bytes);
}

fn hash_file(path: &Path) -> Result<[u8; 32]> {
    let mut file = File::open(path).with_context(|| format!("cannot open {}", path.display()))?;
    hash_reader(&mut file, path)
}

fn hash_file_optional(path: &Path) -> Result<Option<[u8; 32]>> {
    match File::open(path) {
        Ok(mut file) => Ok(Some(hash_reader(&mut file, path)?)),
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
        Err(error) => Err(anyhow::Error::from(error).context(format!("cannot open {}", path.display()))),
    }
}

fn hash_reader(file: &mut File, path: &Path) -> Result<[u8; 32]> {
    let mut hasher = Sha256::new();
    let mut buffer = vec![0_u8; 64 * 1024];
    loop {
        let read = file.read(&mut buffer).with_context(|| format!("cannot read {}", path.display()))?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    Ok(hasher.finalize().into())
}

fn hex_lower(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(&mut out, "{byte:02x}");
    }
    out
}

fn copy_file_atomically(source: &Path, destination: &Path) -> Result<()> {
    if let Some(parent) = destination.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let temp = overlay::temp_sibling(destination);
    let copy_result = (|| -> Result<()> {
        fs::copy(source, &temp).with_context(|| format!("cannot copy {} to {}", source.display(), temp.display()))?;
        overlay::replace_file(&temp, destination)?;
        Ok(())
    })();
    if copy_result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    copy_result
}

fn write_signed_files_list(path: &Path, names: &[String]) -> Result<()> {
    if let Some(parent) = path.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let list: String = names.iter().map(|name| format!("{name}\n")).collect();
    fs::write(path, list).with_context(|| format!("cannot write {}", path.display()))
}

fn read_signed_files_list(path: &Path) -> Result<Vec<String>> {
    let text = fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
    Ok(text.lines().filter(|line| !line.is_empty()).map(str::to_owned).collect())
}
