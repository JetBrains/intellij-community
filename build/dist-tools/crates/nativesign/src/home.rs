// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing candidates of an installer home's native files (loose files and entries inside `.jar` files), and
//! materialization of their signed overlays into a replacement tree for the composer.
//!
//! Candidates are split into two buckets so build-number-stamped launchers under `bin/` and `MacOS/` do not invalidate
//! the remote signing cache of stable plugin and runtime binaries (`plugins/`, `lib/`, `jbr/`).

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs::{self, File, OpenOptions};
use std::io::{ErrorKind, Read as _, Write as _};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::time::{Duration, UNIX_EPOCH};

use anyhow::{Context as _, bail};
use codesign::{ClientOptions, Credentials};
use nativeoverlay::{JAR_ENTRY_SEPARATOR, OverlayEntries, is_signable_archive};
use nativesig::{Kind, State};
use sha2::{Digest as _, Sha256};

use crate::candidates::{CandidateBucket, LooseKindMode, hex, scan_archive_entries, scan_loose_file, signed_mac_library, unsigned_files};
use crate::options::SignOptions;
use crate::overlay;
use crate::signing::{self, KindFilter, MAX_CONCURRENT_SIGNINGS, Staging};

/// Source of original `.jar` files when materializing a signed home overlay that contains `<jar>!/<entry>` entries.
#[derive(Debug)]
pub enum MaterializeSource<'a> {
    /// An installer home directory on disk.
    Directory(&'a Path),
    /// Explicit `(home-relative path, source file)` mappings (such as from `--home-spec`).
    Files(&'a [(String, PathBuf)]),
}

/// Selects the unsigned native files (loose files and entries inside `.jar` and `.egg` files) below `home` and writes them into
/// two content-addressed candidate zips with their corresponding indexes:
///
/// - `bin_candidates` / `bin_index`: files under `bin/` and `MacOS/` (including `bin/**/*.ps1` and build-stamped
///   Windows launchers);
/// - `stable_candidates` / `stable_index`: all other loose native files and `.jar` native entries below `home`
///   (`plugins/`, `lib/`, `jbr/`, etc.).
///
/// Symbolic links are not followed, nested `.jar` files inside `.jar` files are not opened, and `.class` files are
/// skipped. A loose Windows file of a framework is skipped too, see [`nativesig::is_in_framework`].
///
/// Each zip stores each unique candidate once as `<SHA-256 of the bytes>/<file name>`. Each index has one
/// `<relative path>\t<candidate>` line per file (or `<jar>!/<entry>\t<candidate>` per jar entry), in path order.
///
/// `resigned_dirs` names directories below `home`. A macOS library of such a directory is a candidate even with a
/// signature of another signer.
pub fn select(
    home: &Path,
    resigned_dirs: &[String],
    stable_candidates: &Path,
    stable_index: &Path,
    bin_candidates: &Path,
    bin_index: &Path,
) -> anyhow::Result<()> {
    if !home.is_dir() {
        bail!("{} is not a directory", home.display());
    }
    let mut files = Vec::new();
    collect_regular_files(home, "", &mut files)?;
    files.sort_by(|first, second| first.0.cmp(&second.0));
    select_files(&files, resigned_dirs, stable_candidates, stable_index, bin_candidates, bin_index)
}

/// Selects the unsigned native files (loose files and entries inside `.jar` files) from an explicit list of
/// `(home-relative path, source file)` pairs, split into the `stable` and `bin` buckets in path order. See [`select`] for
/// `resigned_dirs`.
pub fn select_files(
    files: &[(String, PathBuf)],
    resigned_dirs: &[String],
    stable_candidates: &Path,
    stable_index: &Path,
    bin_candidates: &Path,
    bin_index: &Path,
) -> anyhow::Result<()> {
    let mut sorted: Vec<(&str, &Path)> = files.iter().map(|(relative, path)| (relative.as_str(), path.as_path())).collect();
    sorted.sort_by(|first, second| first.0.cmp(second.0));

    let mut stable = CandidateBucket::default();
    let mut bin = CandidateBucket::default();
    for (relative, file) in sorted {
        let bucket = if is_bin_path(relative) { &mut bin } else { &mut stable };
        for (path, data) in unsigned_files(relative, file, LooseKindMode::Home)? {
            bucket.add(&path, data);
        }
        let resigned = resigned_dirs
            .iter()
            .any(|dir| relative.strip_prefix(dir.as_str()).is_some_and(|rest| rest.starts_with('/')));
        if resigned && let Some(data) = signed_mac_library(file)? {
            bucket.add(relative, data);
        }
    }

    stable.write(stable_candidates, stable_index)?;
    bin.write(bin_candidates, bin_index)?;
    Ok(())
}

/// Materializes signed overlay pairs `(candidate_index, signed_overlay_zip)` into `out_dir` as a replacement tree for
/// `intellij_components_dist`.
///
/// Each loose line `<relative path>\t<candidate>` writes the candidate's bytes from its paired overlay zip to
/// `<out_dir>/<relative path>`. Each jar entry line `<jar>!/<entry>\t<candidate>` rewrites the original `<jar>` from
/// `source` via [`nativeoverlay::rewrite_jar`] and writes the signed jar to `<out_dir>/<jar>`.
///
/// `source` is required only when at least one `<jar>!/<entry>` replacement is present. An empty list of overlays or
/// empty indexes writes an empty `out_dir`.
pub fn materialize_overlay(overlays: &[(PathBuf, PathBuf)], source: Option<MaterializeSource<'_>>, out_dir: &Path) -> anyhow::Result<()> {
    if out_dir.exists() {
        let mut entries = fs::read_dir(out_dir).with_context(|| out_dir.display().to_string())?;
        if let Some(first) = entries.next() {
            let first = first.with_context(|| out_dir.display().to_string())?;
            bail!("{} is not empty: {}", out_dir.display(), first.file_name().to_string_lossy());
        }
    } else {
        fs::create_dir_all(out_dir).with_context(|| out_dir.display().to_string())?;
    }

    let entries = OverlayEntries::read_all(overlays)?;
    if !entries.by_jar.is_empty() && source.is_none() {
        let first = entries.by_jar.keys().next().expect("by_jar is non-empty");
        bail!("overlay replaces jar entries (such as '{first}'), which requires --home or --home-spec");
    }

    for (relative, bytes) in &entries.loose {
        write_relative(out_dir, relative, bytes)?;
    }

    if let Some(source) = source
        && !entries.by_jar.is_empty()
    {
        let file_map: Option<HashMap<&str, &Path>> = match source {
            MaterializeSource::Directory(_) => None,
            MaterializeSource::Files(files) => Some(files.iter().map(|(rel, path)| (rel.as_str(), path.as_path())).collect()),
        };
        for (jar, replacements) in &entries.by_jar {
            let source_path = match source {
                MaterializeSource::Directory(home_dir) => join_relative(home_dir, jar),
                MaterializeSource::Files(_) => {
                    let Some(path) = file_map.as_ref().and_then(|map| map.get(jar.as_str())) else {
                        bail!("home source has no jar '{jar}' for overlay replacement");
                    };
                    (*path).to_path_buf()
                }
            };
            let bytes = fs::read(&source_path).with_context(|| format!("cannot read {jar} ({})", source_path.display()))?;
            let rewritten = nativeoverlay::rewrite_jar(jar, bytes, replacements)
                .with_context(|| format!("cannot write the signed entries into {jar}"))?;
            write_relative(out_dir, jar, &rewritten)?;
        }
    }

    Ok(())
}

fn is_bin_path(relative: &str) -> bool {
    relative.starts_with("bin/") || relative.starts_with("MacOS/")
}

fn join_relative(root: &Path, relative: &str) -> PathBuf {
    relative.split('/').fold(root.to_path_buf(), |path, segment| path.join(segment))
}

fn write_relative(out_dir: &Path, relative: &str, bytes: &[u8]) -> anyhow::Result<()> {
    let target = join_relative(out_dir, relative);
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent).with_context(|| parent.display().to_string())?;
    }
    fs::write(&target, bytes).with_context(|| target.display().to_string())
}

fn collect_regular_files(directory: &Path, prefix: &str, files: &mut Vec<(String, PathBuf)>) -> anyhow::Result<()> {
    let at_directory = || directory.display().to_string();
    for entry in fs::read_dir(directory).with_context(at_directory)? {
        let entry = entry.with_context(at_directory)?;
        let path = entry.path();
        let file_type = entry.file_type().with_context(|| path.display().to_string())?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let relative = if prefix.is_empty() { name } else { format!("{prefix}/{name}") };
        if file_type.is_dir() {
            collect_regular_files(&path, &relative, files)?;
        } else if file_type.is_file() {
            files.push((relative, path));
        } else if fs::read_link(&path).with_context(|| path.display().to_string())?.is_absolute() {
            // A home has only relative links. Without the error, the selection finds no file and nothing gets a signature.
            bail!(
                "{} is an absolute link, as the sandbox of Bazel makes; run the selection without the sandbox",
                path.display()
            );
        }
    }
    Ok(())
}

/// Request for in-place native signing of one or more installer home directories.
#[derive(Debug)]
pub struct SignHomeRequest {
    pub dirs: Vec<PathBuf>,
    pub kinds: KindFilter,
    pub force_paths: Vec<PathBuf>,
    pub mtime: Option<u64>,
    pub client: PathBuf,
    pub options: PathBuf,
    pub credentials: PathBuf,
    pub cache_dir: Option<PathBuf>,
    pub verify_signed: bool,
}

/// Summary of an in-place [`sign_home`] run.
#[derive(Debug, Default)]
pub struct SignHomeSummary {
    /// Loose files that were signed and overwritten in place.
    pub signed_loose_files: Vec<PathBuf>,
    /// Archive entries (`<archive>!/<entry>`) that were signed.
    pub signed_archive_entries: Vec<String>,
    /// Archives (`.jar` / `.egg` / `.zip`) that were rewritten in place.
    pub rewritten_archives: Vec<PathBuf>,
    /// Number of unique candidates (after SHA-256 deduplication) that required signing.
    pub unique_candidates: usize,
    /// Number of unique candidates served from `cache_dir`.
    pub cache_hits: usize,
}

/// Signs unsigned (and forced) native binaries in place across `request.dirs`.
///
/// - For [`KindFilter::Mac`], scans loose Mach-O files and `.jar`/`.egg`/`.zip` archives.
/// - For [`KindFilter::Windows`], scans loose `.exe`/`.dll` and `bin/**/*.ps1` outside frameworks (plus forced files).
/// - Deduplicates unique candidates by `(kind, SHA-256, file name)` across all directories.
/// - Signs unique candidates in parallel with retry and optional single-flight disk caching in `request.cache_dir`.
/// - Verifies signed outputs via [`nativesig::state`] when `request.verify_signed` is true.
/// - Atomically overwrites loose files (preserving Unix permissions) and `.jar`/`.zip` archives (via
///   [`nativeoverlay::rewrite_jar`]), applying `request.mtime` when set.
pub fn sign_home(request: &SignHomeRequest) -> anyhow::Result<SignHomeSummary> {
    sign_home_with_sleep(request, &std::thread::sleep)
}

fn sign_home_with_sleep(request: &SignHomeRequest, sleep: &(impl Fn(Duration) + Sync)) -> anyhow::Result<SignHomeSummary> {
    if request.dirs.is_empty() {
        bail!("at least one directory is required");
    }
    for dir in &request.dirs {
        if !dir.is_dir() {
            bail!("{} is not a directory", dir.display());
        }
    }

    let options = SignOptions::read(&request.options)?;
    let credentials = Credentials::read(&request.credentials)?;
    let force_matcher = ForceMatcher::new(&request.dirs, &request.force_paths)?;

    let mut visited_files: Vec<(String, PathBuf, PathBuf)> = Vec::new();
    let mut seen_resolved: HashSet<PathBuf> = HashSet::new();
    for dir in &request.dirs {
        let resolved_dir = resolve_path(dir)?;
        let mut dir_files = Vec::new();
        collect_regular_files_with_resolved(dir, &resolved_dir, "", &mut dir_files)?;
        dir_files.sort_by(|first, second| first.0.cmp(&second.0));
        for entry in dir_files {
            if seen_resolved.insert(entry.2.clone()) {
                visited_files.push(entry);
            }
        }
    }

    type CandidateKey = (u8, [u8; 32], String);
    struct UniqueCandidate {
        kind: Kind,
        file_name: String,
        display_path: String,
        digest: [u8; 32],
        data: Vec<u8>,
    }
    struct LooseTarget {
        path: PathBuf,
        candidate_idx: usize,
    }
    struct ArchiveTarget {
        path: PathBuf,
        display: String,
        entries: Vec<(String, usize)>,
    }

    let mut unique_candidates: Vec<UniqueCandidate> = Vec::new();
    let mut candidate_indices: HashMap<CandidateKey, usize> = HashMap::new();
    let mut loose_targets: Vec<LooseTarget> = Vec::new();
    let mut archive_targets: Vec<ArchiveTarget> = Vec::new();

    let mut register_candidate = |kind: Kind, file_name: String, display_path: String, data: Vec<u8>| -> usize {
        let digest: [u8; 32] = Sha256::digest(&data).into();
        let key = (kind_tag(kind), digest, file_name.clone());
        if let Some(&existing) = candidate_indices.get(&key) {
            return existing;
        }
        let idx = unique_candidates.len();
        candidate_indices.insert(key, idx);
        unique_candidates.push(UniqueCandidate {
            kind,
            file_name,
            display_path,
            digest,
            data,
        });
        idx
    };

    for (relative, file_path, resolved_path) in visited_files {
        let forced = force_matcher.matches(&resolved_path, &relative);
        let name = relative.rsplit('/').next().unwrap_or(&relative);
        if request.kinds != KindFilter::Windows && (is_signable_archive(name) || name.ends_with(".zip")) {
            let entries = scan_archive_entries(&relative, &file_path, request.kinds, forced)?;
            if !entries.is_empty() {
                let mut target_entries = Vec::with_capacity(entries.len());
                for entry in entries {
                    let entry_file_name = entry.path.rsplit('/').next().unwrap_or(&entry.path).to_owned();
                    let display = format!("{}{JAR_ENTRY_SEPARATOR}{}", file_path.display(), entry.path);
                    let idx = register_candidate(entry.kind, entry_file_name, display, entry.data);
                    target_entries.push((entry.path, idx));
                }
                archive_targets.push(ArchiveTarget {
                    display: file_path.display().to_string(),
                    path: file_path,
                    entries: target_entries,
                });
            }
        } else if let Some((kind, data)) = scan_loose_file(&relative, &file_path, request.kinds, forced)? {
            let idx = register_candidate(kind, name.to_owned(), file_path.display().to_string(), data);
            loose_targets.push(LooseTarget {
                path: file_path,
                candidate_idx: idx,
            });
        }
    }

    if unique_candidates.is_empty() {
        return Ok(SignHomeSummary::default());
    }

    let mac_options = signing::client_options(&options.mac, options.content_type(Kind::Mac))?;
    let windows_options = signing::client_options(&options.windows, options.content_type(Kind::Windows))?;
    let powershell_options = signing::client_options(&options.windows, options.content_type(Kind::PowerShell))?;
    let client = std::path::absolute(&request.client).with_context(|| request.client.display().to_string())?;
    let staging = Staging::create()?;

    let cache = match &request.cache_dir {
        Some(dir) => Some(CandidateCache::prepare(dir, &request.options, &options, request.verify_signed)?),
        None => None,
    };

    let worker_count = unique_candidates.len().min(MAX_CONCURRENT_SIGNINGS);
    let next_task = AtomicUsize::new(0);
    let failed = AtomicBool::new(false);
    let cache_hits = AtomicUsize::new(0);
    type WorkerOutcome = (usize, anyhow::Result<Vec<u8>>);

    let worker_results: Vec<anyhow::Result<Vec<WorkerOutcome>>> = std::thread::scope(|scope| {
        let handles: Vec<_> = (0..worker_count)
            .map(|_| {
                let unique_candidates = &unique_candidates;
                let mac_options = &mac_options;
                let windows_options = &windows_options;
                let powershell_options = &powershell_options;
                let client = &client;
                let credentials = &credentials;
                let staging_path = &staging.path;
                let cache = cache.as_ref();
                let next_task = &next_task;
                let failed = &failed;
                let cache_hits = &cache_hits;
                let verify_signed = request.verify_signed;
                scope.spawn(move || {
                    let mut completed = Vec::new();
                    while !failed.load(Ordering::Relaxed) {
                        let slot = next_task.fetch_add(1, Ordering::Relaxed);
                        let Some(candidate) = unique_candidates.get(slot) else {
                            break;
                        };
                        let client_opts = match candidate.kind {
                            Kind::Mac => mac_options,
                            Kind::Windows => windows_options,
                            Kind::PowerShell => powershell_options,
                        };
                        let directory = staging_path.join(slot.to_string());
                        let result = sign_or_load_cached(
                            cache,
                            candidate.kind,
                            &candidate.file_name,
                            &candidate.display_path,
                            &candidate.digest,
                            &candidate.data,
                            client,
                            credentials,
                            client_opts,
                            &directory,
                            verify_signed,
                            cache_hits,
                            sleep,
                        );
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

    let mut ordered: Vec<Option<anyhow::Result<Vec<u8>>>> = (0..unique_candidates.len()).map(|_| None).collect();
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
    let mut signed_bytes = Vec::with_capacity(unique_candidates.len());
    for slot_result in ordered {
        let bytes = slot_result.ok_or_else(|| anyhow::anyhow!("a signing task produced no result"))??;
        signed_bytes.push(bytes);
    }

    let mut signed_loose_files = Vec::with_capacity(loose_targets.len());
    for target in &loose_targets {
        write_in_place_atomic(&target.path, &signed_bytes[target.candidate_idx], request.mtime)?;
        signed_loose_files.push(target.path.clone());
    }

    let mut signed_archive_entries = Vec::new();
    let mut rewritten_archives = Vec::with_capacity(archive_targets.len());
    if archive_targets.len() <= 1 {
        for target in &archive_targets {
            rewrite_archive_in_place(&target.path, &target.display, &target.entries, &signed_bytes, request.mtime)?;
            rewritten_archives.push(target.path.clone());
            for (entry_path, _) in &target.entries {
                signed_archive_entries.push(format!("{}{JAR_ENTRY_SEPARATOR}{entry_path}", target.display));
            }
        }
    } else {
        let rewrite_workers = archive_targets.len().min(MAX_CONCURRENT_SIGNINGS);
        let next_archive = AtomicUsize::new(0);
        let rewrite_failed = AtomicBool::new(false);
        let rewrite_results: Vec<anyhow::Result<()>> = std::thread::scope(|scope| {
            let handles: Vec<_> = (0..rewrite_workers)
                .map(|_| {
                    let archive_targets = &archive_targets;
                    let signed_bytes = &signed_bytes;
                    let next_archive = &next_archive;
                    let rewrite_failed = &rewrite_failed;
                    let mtime = request.mtime;
                    scope.spawn(move || -> anyhow::Result<()> {
                        while !rewrite_failed.load(Ordering::Relaxed) {
                            let slot = next_archive.fetch_add(1, Ordering::Relaxed);
                            let Some(target) = archive_targets.get(slot) else {
                                break;
                            };
                            if let Err(error) =
                                rewrite_archive_in_place(&target.path, &target.display, &target.entries, signed_bytes, mtime)
                            {
                                rewrite_failed.store(true, Ordering::Relaxed);
                                return Err(error);
                            }
                        }
                        Ok(())
                    })
                })
                .collect();
            handles
                .into_iter()
                .map(|handle| match handle.join() {
                    Ok(res) => res,
                    Err(_) => Err(anyhow::anyhow!("the archive rewrite thread panicked")),
                })
                .collect()
        });
        for result in rewrite_results {
            result?;
        }
        for target in &archive_targets {
            rewritten_archives.push(target.path.clone());
            for (entry_path, _) in &target.entries {
                signed_archive_entries.push(format!("{}{JAR_ENTRY_SEPARATOR}{entry_path}", target.display));
            }
        }
    }

    Ok(SignHomeSummary {
        signed_loose_files,
        signed_archive_entries,
        rewritten_archives,
        unique_candidates: unique_candidates.len(),
        cache_hits: cache_hits.load(Ordering::Relaxed),
    })
}

const fn kind_tag(kind: Kind) -> u8 {
    match kind {
        Kind::Mac => 0,
        Kind::Windows => 1,
        Kind::PowerShell => 2,
    }
}

const CACHE_FORMAT_VERSION: &[u8] = b"sign-home-v1";

struct CandidateCache {
    dir: PathBuf,
    base_hasher: Sha256,
}

impl CandidateCache {
    fn prepare(dir: &Path, options_path: &Path, parsed_options: &SignOptions, verify_signed: bool) -> anyhow::Result<Self> {
        fs::create_dir_all(dir).with_context(|| format!("cannot create {}", dir.display()))?;
        let mut base_hasher = Sha256::new();
        update_len_prefixed(&mut base_hasher, CACHE_FORMAT_VERSION);
        let options_bytes =
            fs::read(options_path).with_context(|| format!("cannot read the signing options {}", options_path.display()))?;
        update_len_prefixed(&mut base_hasher, &options_bytes);
        for entitlements in [
            parsed_options.mac.entitlements.as_deref(),
            parsed_options.windows.entitlements.as_deref(),
        ] {
            match entitlements {
                None => base_hasher.update([0_u8]),
                Some(path) => match hash_file_optional(path)? {
                    Some(digest) => {
                        base_hasher.update([1_u8]);
                        base_hasher.update(digest);
                    }
                    None => base_hasher.update([2_u8]),
                },
            }
        }
        base_hasher.update([u8::from(verify_signed)]);
        Ok(Self {
            dir: dir.to_path_buf(),
            base_hasher,
        })
    }

    fn key(&self, kind: Kind, file_name: &str, digest: &[u8; 32]) -> String {
        let mut hasher = self.base_hasher.clone();
        hasher.update([kind_tag(kind)]);
        update_len_prefixed(&mut hasher, file_name.as_bytes());
        hasher.update(digest);
        hex(&hasher.finalize())
    }
}

fn update_len_prefixed(hasher: &mut Sha256, bytes: &[u8]) {
    hasher.update((bytes.len() as u64).to_le_bytes());
    hasher.update(bytes);
}

fn hash_file_optional(path: &Path) -> anyhow::Result<Option<[u8; 32]>> {
    let mut file = match File::open(path) {
        Ok(file) => file,
        Err(error) if error.kind() == ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(anyhow::Error::from(error).context(format!("cannot open {}", path.display()))),
    };
    let mut hasher = Sha256::new();
    let mut buffer = vec![0_u8; 64 * 1024];
    loop {
        let read = file.read(&mut buffer).with_context(|| format!("cannot read {}", path.display()))?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    Ok(Some(hasher.finalize().into()))
}

#[expect(clippy::too_many_arguments, reason = "internal worker helper")]
fn sign_or_load_cached(
    cache: Option<&CandidateCache>,
    kind: Kind,
    file_name: &str,
    display_path: &str,
    digest: &[u8; 32],
    data: &[u8],
    client: &Path,
    credentials: &Credentials,
    client_opts: &ClientOptions,
    staging_dir: &Path,
    verify_signed: bool,
    cache_hits: &AtomicUsize,
    sleep: &(impl Fn(Duration) + Sync),
) -> anyhow::Result<Vec<u8>> {
    let Some(cache) = cache else {
        let bytes = signing::sign_one_with_sleep(client, credentials, client_opts, staging_dir, file_name, data, sleep)
            .with_context(|| format!("cannot sign {display_path}"))?;
        if verify_signed {
            verify_signature(kind, &bytes, display_path)?;
        }
        return Ok(bytes);
    };

    let key = cache.key(kind, file_name, digest);
    let lock_path = cache.dir.join(format!("{key}.lock"));
    let bin_path = cache.dir.join(format!("{key}.bin"));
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
    if bin_path.is_file() {
        let bytes = fs::read(&bin_path).with_context(|| format!("cannot read {}", bin_path.display()))?;
        cache_hits.fetch_add(1, Ordering::Relaxed);
        return Ok(bytes);
    }
    lock_file
        .unlock()
        .with_context(|| format!("cannot unlock {}", lock_path.display()))?;

    // Slow path: serialize writers on the candidate key so only one caller signs on a miss.
    lock_file.lock().with_context(|| format!("cannot lock {}", lock_path.display()))?;
    if bin_path.is_file() {
        let bytes = fs::read(&bin_path).with_context(|| format!("cannot read {}", bin_path.display()))?;
        cache_hits.fetch_add(1, Ordering::Relaxed);
        return Ok(bytes);
    }

    let bytes = signing::sign_one_with_sleep(client, credentials, client_opts, staging_dir, file_name, data, sleep)
        .with_context(|| format!("cannot sign {display_path}"))?;
    if verify_signed {
        verify_signature(kind, &bytes, display_path)?;
    }

    let temp = overlay::temp_sibling(&bin_path);
    let publish_result = (|| -> anyhow::Result<()> {
        fs::write(&temp, &bytes).with_context(|| format!("cannot write {}", temp.display()))?;
        overlay::replace_file(&temp, &bin_path)?;
        Ok(())
    })();
    if publish_result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    publish_result?;
    Ok(bytes)
}

fn verify_signature(kind: Kind, bytes: &[u8], display_path: &str) -> anyhow::Result<()> {
    match nativesig::state(kind, bytes).with_context(|| format!("cannot verify signature of {display_path}"))? {
        State::Signed(_) => Ok(()),
        State::Unsigned => bail!("signing client returned an unsigned file for {display_path}"),
    }
}

fn rewrite_archive_in_place(
    archive_path: &Path,
    display: &str,
    entries: &[(String, usize)],
    signed_bytes: &[Vec<u8>],
    mtime: Option<u64>,
) -> anyhow::Result<()> {
    let bytes = fs::read(archive_path).with_context(|| format!("cannot read {display}"))?;
    let mut replacements: BTreeMap<String, &[u8]> = BTreeMap::new();
    for (entry_path, candidate_idx) in entries {
        replacements.insert(entry_path.clone(), signed_bytes[*candidate_idx].as_slice());
    }
    let rewritten = nativeoverlay::rewrite_jar(display, bytes, &replacements)
        .with_context(|| format!("cannot write the signed entries into {display}"))?;
    write_in_place_atomic(archive_path, &rewritten, mtime)
}

fn write_in_place_atomic(target: &Path, bytes: &[u8], mtime: Option<u64>) -> anyhow::Result<()> {
    #[cfg(unix)]
    let permissions = fs::metadata(target)
        .with_context(|| format!("cannot read metadata of {}", target.display()))?
        .permissions();

    let temp = overlay::temp_sibling(target);
    let write_result = (|| -> anyhow::Result<()> {
        let mut file = File::create(&temp).with_context(|| format!("cannot create {}", temp.display()))?;
        file.write_all(bytes).with_context(|| format!("cannot write {}", temp.display()))?;
        #[cfg(unix)]
        fs::set_permissions(&temp, permissions).with_context(|| format!("cannot set permissions on {}", temp.display()))?;
        if let Some(seconds) = mtime {
            file.set_modified(UNIX_EPOCH + Duration::from_secs(seconds))
                .with_context(|| format!("cannot set mtime on {}", temp.display()))?;
        }
        drop(file);
        overlay::replace_file(&temp, target)?;
        Ok(())
    })();
    if write_result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    write_result
}

struct ForceMatcher {
    resolved_paths: Vec<PathBuf>,
    relative_paths: Vec<String>,
}

impl ForceMatcher {
    fn new(dirs: &[PathBuf], force_paths: &[PathBuf]) -> anyhow::Result<Self> {
        let mut resolved_paths = Vec::new();
        let mut relative_paths = Vec::new();
        for force_path in force_paths {
            if force_path.as_os_str().is_empty() {
                bail!("--force-path must not be empty");
            }
            if force_path.is_absolute() {
                if !force_path.exists() {
                    bail!("--force-path {} does not exist", force_path.display());
                }
                resolved_paths.push(resolve_path(force_path)?);
            } else {
                let in_dir = dirs.iter().any(|dir| dir.join(force_path).exists());
                let direct = force_path.exists();
                if !in_dir && !direct {
                    bail!("--force-path {} does not exist in any --dir", force_path.display());
                }
                if in_dir {
                    relative_paths.push(normalize_relative_path(force_path));
                }
                if direct {
                    resolved_paths.push(resolve_path(force_path)?);
                }
            }
        }
        Ok(Self {
            resolved_paths,
            relative_paths,
        })
    }

    fn matches(&self, resolved_file: &Path, relative: &str) -> bool {
        for rel in &self.relative_paths {
            if rel.is_empty()
                || relative == rel
                || (relative.len() > rel.len() && relative.starts_with(rel.as_str()) && relative.as_bytes()[rel.len()] == b'/')
            {
                return true;
            }
        }
        self.resolved_paths
            .iter()
            .any(|forced| resolved_file == forced || resolved_file.starts_with(forced))
    }
}

fn normalize_relative_path(path: &Path) -> String {
    let raw = path.to_string_lossy().replace('\\', "/");
    let mut trimmed = raw.as_str();
    while let Some(rest) = trimmed.strip_prefix("./") {
        trimmed = rest;
    }
    let trimmed = trimmed.trim_matches('/');
    if trimmed == "." { String::new() } else { trimmed.to_owned() }
}

fn resolve_path(path: &Path) -> anyhow::Result<PathBuf> {
    match fscopy::resolve_links(path) {
        Ok(resolved) => Ok(resolved),
        Err(_) => std::path::absolute(path).with_context(|| path.display().to_string()),
    }
}

fn collect_regular_files_with_resolved(
    directory: &Path,
    resolved_dir: &Path,
    prefix: &str,
    files: &mut Vec<(String, PathBuf, PathBuf)>,
) -> anyhow::Result<()> {
    let at_directory = || directory.display().to_string();
    for entry in fs::read_dir(directory).with_context(at_directory)? {
        let entry = entry.with_context(at_directory)?;
        let path = entry.path();
        let file_type = entry.file_type().with_context(|| path.display().to_string())?;
        let file_name = entry.file_name();
        let resolved = resolved_dir.join(&file_name);
        let name = file_name.to_string_lossy().into_owned();
        let relative = if prefix.is_empty() { name } else { format!("{prefix}/{name}") };
        if file_type.is_dir() {
            collect_regular_files_with_resolved(&path, &resolved, &relative, files)?;
        } else if file_type.is_file() {
            files.push((relative, path, resolved));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests;
