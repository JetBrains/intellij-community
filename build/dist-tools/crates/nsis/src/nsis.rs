// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Windows NSIS `.exe` installer compilation and `.exe` vs `.win.zip` equivalence checking.
//!
//! Mirrors `WinExeInstallerBuilder.kt`, `NsisFileListGenerator.kt`, and
//! `WindowsDistributionBuilder.checkThatExeInstallerAndZipWithJbrAreTheSame`.

use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::env;
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, Result, bail};
use appinfo::ApplicationInfo;
use codesign::{ClientOptions, Credentials, SignFileRequest, WindowsSignOptions};
use component::layout::read_layout;
use homearchive::home::{ExportLinks, Metadata, export_home, layout_home_prefix, plan_home};
use homearchive::installer::read_build_number;
use homearchive::{join_slash, relative_slash};
use rayon::prelude::*;
use walkdir::WalkDir;
use ziparchive::{ZipEntryLocation, list_zip_entries, zip_entry_matches_reader};

use crate::nsis_reader::{NsisArchive, NsisFileEntry};
use crate::nsis_repack::{encode_placeholder, repack_nsis_lzma_with_replacements};

const MAX_PATH: usize = 260;
const INST_DIR_GUESSED_LENGTH: usize =
    "C:\\Users\\some-reasonably-long-user-name\\AppData\\Local\\JetBrains\\IntelliJ IDEA Community Edition 2024.1.2.SNAPSHOT\\".len() + 10;

/// Target Windows CPU architecture for `INSTALLER_ARCH` in `config.nsi`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WindowsArch {
    X64,
    Aarch64,
}

impl WindowsArch {
    /// Parses a Bazel platform token (`windows_x64`, `windows_aarch64`) or architecture name (`x64`, `amd64`, `aarch64`, `arm64`).
    pub fn parse(value: &str) -> Result<Self> {
        match value {
            "x64" | "amd64" | "windows_x64" => Ok(Self::X64),
            "aarch64" | "arm64" | "windows_aarch64" => Ok(Self::Aarch64),
            _ => bail!("unsupported Windows architecture {value:?}; expected x64 or aarch64"),
        }
    }

    /// PE `IMAGE_FILE_MACHINE_*` constant matching `WinExeInstallerBuilder.kt`.
    #[must_use]
    pub const fn image_file_machine(self) -> u16 {
        match self {
            Self::X64 => 0x8664,
            Self::Aarch64 => 0xAA64,
        }
    }
}

/// Source files for the NSIS installer.
pub enum NsisInput<'a> {
    /// Bazel distribution export with its `local-layout.json`.
    BazelExport { export: &'a Path, layout: &'a Path },
    /// One or more JPS distribution directories, packed in order (later directories override earlier ones).
    Directories(&'a [PathBuf]),
}

/// Product metadata source for `config.nsi`.
pub enum NsisAppInfo<'a> {
    /// `ApplicationInfo.xml` file parsed via `appinfo`.
    XmlFile(&'a Path),
    /// Explicit metadata supplied directly by the caller.
    Explicit {
        short_company_name: &'a str,
        full_product_name: &'a str,
        major_version: &'a str,
        minor_version: &'a str,
        version: &'a str,
        is_eap: bool,
    },
}

/// Build number source for `config.nsi`.
pub enum NsisBuildNumber<'a> {
    /// File containing the product build number.
    File(&'a Path),
    /// Build number string passed directly.
    Value(&'a str),
}

/// Optional JetSign configuration used to sign `Uninstall.exe` and the final `.exe` installer.
#[derive(Debug, Clone, Copy)]
pub struct NsisSigning<'a> {
    pub client: &'a Path,
    pub options: &'a Path,
    pub credentials: &'a Path,
    pub signed_files_out: Option<&'a Path>,
    pub uninstaller_signed_files_out: Option<&'a Path>,
}

/// Signing mode for `build_nsis_installer`.
pub enum NsisSigningMode<'a> {
    /// Signs both `Uninstall.exe` (during `!uninstfinalize`) and the final `.exe` installer.
    Full(NsisSigning<'a>),
    /// Signs only `Uninstall.exe` (during `!uninstfinalize`); leaves the final `.exe` unsigned.
    UninstallerOnly {
        client: &'a Path,
        options: WindowsSignOptions<'a>,
        credentials: Option<&'a Path>,
    },
}

/// Inputs for [`build_nsis_installer`].
pub struct NsisOptions<'a> {
    pub input: NsisInput<'a>,
    pub nsis_dir: &'a Path,
    pub nsis_conf_dir: &'a Path,
    pub community_dir: Option<&'a Path>,
    pub images: &'a [PathBuf],
    pub custom_nsi_files: &'a [PathBuf],
    pub app_info: NsisAppInfo<'a>,
    pub build_number: NsisBuildNumber<'a>,
    pub mtime: u64,
    pub arch: WindowsArch,
    pub base_file_name: &'a str,
    pub product_code: &'a str,
    pub associate_ipr: bool,
    pub file_associations: &'a [String],
    pub full_name_override: Option<&'a str>,
    pub alternative_full_name: Option<&'a str>,
    pub uninstall_feedback_url: Option<&'a str>,
    pub install_dir_name_override: Option<&'a str>,
    pub system_selector_override: Option<&'a str>,
    pub excluded_runtime_paths: &'a [String],
    pub log_dir: Option<&'a Path>,
    pub out: &'a Path,
    pub uninstaller_out: Option<&'a Path>,
    pub signing: Option<NsisSigningMode<'a>>,
}

pub(crate) struct ResolvedAppMeta {
    short_company_name: String,
    full_product_name: String,
    major_version: String,
    minor_version: String,
    version: String,
    is_eap: bool,
}

/// Builds the Windows NSIS `.exe` installer (and optional standalone `Uninstall.exe`).
pub fn build_nsis_installer(options: &NsisOptions<'_>) -> Result<()> {
    let self_exe = env::current_exe().context("cannot determine current executable path")?;
    build_nsis_installer_with_self_exe(options, &self_exe)
}

struct CollectedNsisFiles {
    files: Vec<(String, PathBuf)>,
    product_info: Option<PathBuf>,
}

fn collect_nsis_files(input: &NsisInput<'_>, excluded_runtime_paths: &[String]) -> Result<CollectedNsisFiles> {
    let excluded_runtime: HashSet<String> = excluded_runtime_paths
        .iter()
        .map(|item| format!("jbr/{}", item.trim_start_matches('/')))
        .collect();

    match input {
        NsisInput::BazelExport { export, layout } => {
            let prefix = layout_home_prefix(layout);
            if !prefix.is_empty() {
                bail!("NSIS installer requires a Windows export at the root, not prefix {prefix:?}");
            }
            let parsed_layout = read_layout(layout)?;
            let export_home = export_home(export, prefix)?;
            let plan = plan_home(&export_home, &parsed_layout, Metadata::LeaveOutDev, ExportLinks::Staged)?;
            if !plan.links.is_empty() {
                bail!(
                    "NSIS installer export {} contains {} symbolic link(s), which Windows installers do not support",
                    export_home.display(),
                    plan.links.len()
                );
            }
            let mut files: Vec<(String, PathBuf)> = Vec::with_capacity(plan.files.len());
            for job in plan.files {
                if job.path.rsplit('/').next() == Some(".DS_Store") || excluded_runtime.contains(&job.path) {
                    continue;
                }
                let source = std::path::absolute(join_slash(&export_home, &job.path))
                    .with_context(|| format!("cannot resolve path for {}", job.path))?;
                files.push((job.path, source));
            }
            let product_info = export_home.join("product-info.json");
            Ok(CollectedNsisFiles {
                files,
                product_info: product_info.is_file().then_some(product_info),
            })
        }
        NsisInput::Directories(dirs) => {
            if dirs.is_empty() {
                bail!("at least one --dir is required");
            }
            let mut by_rel: BTreeMap<String, PathBuf> = BTreeMap::new();
            for dir in *dirs {
                if !dir.is_dir() {
                    bail!("{} is not a directory", dir.display());
                }
                for item in WalkDir::new(dir).min_depth(1).follow_links(true).sort_by_file_name() {
                    let item = item.with_context(|| format!("cannot walk {}", dir.display()))?;
                    let file_type = item.file_type();
                    if file_type.is_dir() {
                        continue;
                    }
                    let path = item.path();
                    if !file_type.is_file() {
                        bail!("unsupported file type at {}", path.display());
                    }
                    let relative = path
                        .strip_prefix(dir)
                        .with_context(|| format!("cannot relativize {}", path.display()))?;
                    let rel_slash = relative_slash(relative)?;
                    if rel_slash.rsplit('/').next() == Some(".DS_Store") || excluded_runtime.contains(&rel_slash) {
                        continue;
                    }
                    let abs_path = std::path::absolute(path).with_context(|| format!("cannot resolve path for {}", path.display()))?;
                    by_rel.insert(rel_slash, abs_path);
                }
            }
            let product_info = by_rel.get("product-info.json").cloned();
            let files: Vec<(String, PathBuf)> = by_rel.into_iter().collect();
            Ok(CollectedNsisFiles { files, product_info })
        }
    }
}

fn build_nsis_installer_with_self_exe(options: &NsisOptions<'_>, self_exe: &Path) -> Result<()> {
    let build_number = match options.build_number {
        NsisBuildNumber::File(path) => read_build_number(path)?,
        NsisBuildNumber::Value(value) => {
            let trimmed = value.trim();
            if trimmed.is_empty() {
                bail!("--build-number must not be empty");
            }
            trimmed.to_owned()
        }
    };
    check_build_number(&build_number)?;

    let CollectedNsisFiles {
        files,
        product_info: product_info_path,
    } = collect_nsis_files(&options.input, options.excluded_runtime_paths)?;

    let system_selector = match options.system_selector_override {
        Some(value) if !value.is_empty() => value.to_owned(),
        _ => {
            let path = product_info_path
                .as_deref()
                .context("--system-selector is required when product-info.json is absent")?;
            read_data_directory_name(path)?
        }
    };
    let app = match options.app_info {
        NsisAppInfo::XmlFile(path) => {
            let loaded = ApplicationInfo::load(path, &[], None, i64::try_from(options.mtime).unwrap_or(0))?;
            ResolvedAppMeta {
                short_company_name: loaded.short_company_name,
                full_product_name: loaded.full_product_name,
                major_version: loaded.major_version,
                minor_version: loaded.minor_version,
                version: loaded.version,
                is_eap: loaded.is_eap,
            }
        }
        NsisAppInfo::Explicit {
            short_company_name,
            full_product_name,
            major_version,
            minor_version,
            version,
            is_eap,
        } => ResolvedAppMeta {
            short_company_name: short_company_name.to_owned(),
            full_product_name: full_product_name.to_owned(),
            major_version: major_version.to_owned(),
            minor_version: minor_version.to_owned(),
            version: version.to_owned(),
            is_eap,
        },
    };

    let work = WorkDir::create("homearchive-nsis")?;
    let nsi_conf_dir = work.path.join("nsi-conf");
    let images_dir = work.path.join("images");
    let out_dir = work.path.join("out");
    fs::create_dir_all(&nsi_conf_dir)?;
    fs::create_dir_all(&images_dir)?;
    fs::create_dir_all(&out_dir)?;

    copy_tree_files(options.nsis_conf_dir, &nsi_conf_dir)?;
    stage_images(options.images, &images_dir)?;

    if !cfg!(windows) {
        let idea_nsi_path = nsi_conf_dir.join("idea.nsi");
        let idea_nsi = fs::read_to_string(&idea_nsi_path).with_context(|| format!("cannot read {}", idea_nsi_path.display()))?;
        let patched = idea_nsi.replace("${IMAGES_LOCATION}\\", "${IMAGES_LOCATION}/");
        fs::write(&idea_nsi_path, patched).with_context(|| format!("cannot write {}", idea_nsi_path.display()))?;
    }

    let abs_nsis_dir = std::path::absolute(options.nsis_dir).with_context(|| options.nsis_dir.display().to_string())?;
    // NSISBI stores per-chunk compressed CRC32 in bytecode entries; keep stock makensis compression for NSISBI,
    // and use placeholder staging + parallel Rust LZMA repacking for standard NSIS 3 installers.
    let parallel_repack = !is_nsisbi_dir(&abs_nsis_dir);

    let (installer_nsh, uninstaller_nsh, replacements) = if parallel_repack {
        let placeholders_dir = work.path.join("placeholders");
        fs::create_dir_all(&placeholders_dir)?;
        let (installer_nsh, replacements) = stage_placeholder_installer_list(&files, &placeholders_dir)?;
        let (_, uninstaller_nsh) = generate_nsis_file_lists(&files);
        (installer_nsh, uninstaller_nsh, replacements)
    } else {
        let (installer_nsh, uninstaller_nsh) = generate_nsis_file_lists(&files);
        (installer_nsh, uninstaller_nsh, Vec::new())
    };
    fs::write(nsi_conf_dir.join("idea_win.nsh"), installer_nsh)?;
    fs::write(nsi_conf_dir.join("un_idea_win.nsh"), uninstaller_nsh)?;

    let parsed_full_signing = match &options.signing {
        Some(NsisSigningMode::Full(signing)) => Some((
            std::path::absolute(signing.client).with_context(|| signing.client.display().to_string())?,
            std::path::absolute(signing.options).with_context(|| signing.options.display().to_string())?,
            std::path::absolute(signing.credentials).with_context(|| signing.credentials.display().to_string())?,
            ClientOptions::read_windows(signing.options)?,
            Credentials::read(signing.credentials)?,
            *signing,
        )),
        Some(NsisSigningMode::UninstallerOnly { .. }) | None => None,
    };

    let uninstaller_abs = match options.uninstaller_out {
        Some(path) => {
            if let Some(parent) = path.parent()
                && !parent.as_os_str().is_empty()
            {
                fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
            }
            Some(std::path::absolute(path).with_context(|| path.display().to_string())?)
        }
        None => None,
    };

    let uninstaller_sign_cmd = match (&uninstaller_abs, &parsed_full_signing, &options.signing) {
        (None, _, _) => "echo uninstaller not published".to_owned(),
        (Some(uninstaller_copy), Some((client, sign_options_path, credentials_path, _, _, _)), _) => {
            let abs_self_exe = std::path::absolute(self_exe).with_context(|| self_exe.display().to_string())?;
            let uninstaller_work_dir = work.path.join("sign-uninstaller");
            format_uninstaller_sign_cmd(
                &abs_self_exe,
                uninstaller_copy,
                &uninstaller_work_dir,
                client,
                &WindowsSignOptions::File(sign_options_path),
                Some(credentials_path.as_path()),
                cfg!(windows),
            )
        }
        (
            Some(uninstaller_copy),
            None,
            Some(NsisSigningMode::UninstallerOnly {
                client,
                options: sign_opts,
                credentials,
            }),
        ) => {
            let abs_self_exe = std::path::absolute(self_exe).with_context(|| self_exe.display().to_string())?;
            let abs_client = std::path::absolute(client).with_context(|| client.display().to_string())?;
            let abs_opts_file = match sign_opts {
                WindowsSignOptions::File(path) => Some(std::path::absolute(path).with_context(|| path.display().to_string())?),
                WindowsSignOptions::Inline(_) => None,
            };
            let resolved_opts = match (&abs_opts_file, sign_opts) {
                (Some(abs), _) => WindowsSignOptions::File(abs.as_path()),
                (None, WindowsSignOptions::Inline(inline)) => WindowsSignOptions::Inline(inline.clone()),
                (None, WindowsSignOptions::File(path)) => WindowsSignOptions::File(path),
            };
            let abs_creds = credentials
                .map(|path| std::path::absolute(path).with_context(|| path.display().to_string()))
                .transpose()?;
            let uninstaller_work_dir = work.path.join("sign-uninstaller");
            format_uninstaller_sign_cmd(
                &abs_self_exe,
                uninstaller_copy,
                &uninstaller_work_dir,
                &abs_client,
                &resolved_opts,
                abs_creds.as_deref(),
                cfg!(windows),
            )
        }
        (Some(uninstaller_copy), None, None | Some(NsisSigningMode::Full(_))) => {
            format_uninstaller_copy_cmd(uninstaller_copy, cfg!(windows))
        }
    };

    let mut config_nsi = render_config_nsi(&ConfigNsiParams {
        arch: options.arch,
        images_dir: &images_dir,
        app: &app,
        build_number: &build_number,
        base_file_name: options.base_file_name,
        product_code: options.product_code,
        file_associations: options.file_associations,
        full_name_override: options.full_name_override,
        alternative_full_name: options.alternative_full_name,
        uninstall_feedback_url: options.uninstall_feedback_url,
        install_dir_name_override: options.install_dir_name_override,
        system_selector: &system_selector,
        uninstaller_sign_cmd: &uninstaller_sign_cmd,
    });
    if parallel_repack {
        // Every staged placeholder is 24 bytes; `SetDatablockOptimize on` (the default) linearly compares every
        // equal-sized chunk in `makensis`, turning thousands of placeholders into O(N^2) work.
        config_nsi.push_str("SetDatablockOptimize off\n");
    }
    fs::write(nsi_conf_dir.join("config.nsi"), config_nsi)?;

    let custom_mtime = UNIX_EPOCH + Duration::from_secs(options.mtime);
    for custom in options.custom_nsi_files {
        let Some(name) = custom.file_name() else {
            bail!("custom NSI file has no file name: {}", custom.display());
        };
        let destination = nsi_conf_dir.join(name);
        fs::copy(custom, &destination).with_context(|| format!("cannot copy custom NSI {}", custom.display()))?;
        let file = fs::OpenOptions::new().write(true).open(&destination)?;
        file.set_modified(custom_mtime)
            .with_context(|| format!("cannot set mtime on {}", destination.display()))?;
    }

    if let Some(log_dir) = options.log_dir {
        if log_dir.exists() {
            fs::remove_dir_all(log_dir).with_context(|| format!("cannot clear log directory {}", log_dir.display()))?;
        }
        fs::create_dir_all(log_dir).with_context(|| format!("cannot create log directory {}", log_dir.display()))?;
        copy_tree_files(&nsi_conf_dir, log_dir)?;
    }

    let makensis = resolve_makensis_binary(&abs_nsis_dir, &work.path)?;
    let out_stem = "installer";
    let mut command = Command::new(&makensis);
    if cfg!(windows) {
        command.arg("/V2");
        if let Some(community_dir) = options.community_dir {
            let abs_community = std::path::absolute(community_dir).with_context(|| community_dir.display().to_string())?;
            command.arg(format!("/DCOMMUNITY_DIR={}", abs_community.display()));
        }
        command
            .arg(format!("/DIPR={}", options.associate_ipr))
            .arg(format!("/DOUT_DIR={}", out_dir.display()))
            .arg(format!("/DOUT_FILE={out_stem}"));
    } else {
        command.arg("-V2");
        if let Some(community_dir) = options.community_dir {
            let abs_community = std::path::absolute(community_dir).with_context(|| community_dir.display().to_string())?;
            command.arg(format!("-DCOMMUNITY_DIR={}", abs_community.display()));
        }
        command
            .arg(format!("-DIPR={}", options.associate_ipr))
            .arg(format!("-DOUT_DIR={}", out_dir.display()))
            .arg(format!("-DOUT_FILE={out_stem}"))
            .env("NSISDIR", &abs_nsis_dir)
            .env("LC_CTYPE", "C.UTF-8");
    }
    command.arg(nsi_conf_dir.join("idea.nsi")).current_dir(&work.path);

    let output = command
        .output()
        .with_context(|| format!("cannot run makensis {}", makensis.display()))?;
    if !output.status.success() {
        bail!(
            "makensis failed with {}:\n{}{}",
            output.status,
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
    }

    let built_exe = out_dir.join(format!("{out_stem}.exe"));
    if !built_exe.is_file() {
        bail!("makensis succeeded but did not create {}", built_exe.display());
    }
    if let Some(uninstaller_copy) = &uninstaller_abs
        && !uninstaller_copy.is_file()
    {
        bail!("Windows uninstaller is missing: {}", uninstaller_copy.display());
    }

    let final_unsigned_exe = if parallel_repack {
        let repacked_exe = out_dir.join(format!("{out_stem}.repacked.exe"));
        repack_nsis_lzma_with_replacements(&built_exe, &repacked_exe, &replacements)
            .with_context(|| format!("cannot parallel-compress NSIS installer {}", built_exe.display()))?;
        repacked_exe
    } else {
        built_exe
    };

    if let Some(parent) = options.out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }

    if let Some((client, _, _, client_options, credentials, signing)) = &parsed_full_signing {
        let sign_dir = work.path.join("sign-exe");
        let signed_exe = codesign::sign_file(&SignFileRequest {
            client,
            options: client_options,
            credentials: Some(credentials),
            work_dir: &sign_dir,
            file: &final_unsigned_exe,
        })?;
        move_or_copy_replace(&signed_exe, options.out)?;
        if let Some(list_path) = signing.signed_files_out {
            write_single_signed_name(list_path, options.out)?;
        }
        if let (Some(uninstaller_path), Some(list_path)) = (options.uninstaller_out, signing.uninstaller_signed_files_out) {
            write_single_signed_name(list_path, uninstaller_path)?;
        }
    } else {
        move_or_copy_replace(&final_unsigned_exe, options.out)?;
    }
    Ok(())
}

/// Verifies that the files embedded in the NSIS `exe` installer are byte-identical to `zip`
/// (excluding NSIS-only `$PLUGINSDIR`, `bin/Uninstall.exe`, and `bin/Uninstall.exe.nsis`).
pub fn check_nsis_zip(exe: &Path, zip: &Path) -> Result<usize> {
    let archive = NsisArchive::open(exe)?;
    let nsis_by_path: BTreeMap<&str, &NsisFileEntry> = archive.files().iter().map(|entry| (entry.path.as_str(), entry)).collect();

    let zip_entries: Vec<_> = list_zip_entries(zip)?
        .into_iter()
        .filter(|entry| !entry.name.ends_with('/'))
        .collect();
    let zip_names: HashSet<&str> = zip_entries.iter().map(|entry| entry.name.as_str()).collect();

    let mut extra_in_zip: Vec<String> = zip_entries
        .iter()
        .filter(|entry| !nsis_by_path.contains_key(entry.name.as_str()))
        .map(|entry| entry.name.clone())
        .collect();
    extra_in_zip.sort();

    let mut extra_in_exe: Vec<String> = archive
        .files()
        .iter()
        .filter(|entry| !zip_names.contains(entry.path.as_str()))
        .map(|entry| entry.path.clone())
        .collect();
    extra_in_exe.sort();

    let shared: Vec<(&ZipEntryLocation, &NsisFileEntry)> = zip_entries
        .iter()
        .filter_map(|zip_entry| nsis_by_path.get(zip_entry.name.as_str()).map(|&nsis_entry| (zip_entry, nsis_entry)))
        .collect();

    let comparisons: Vec<Result<Option<&str>>> = shared
        .par_iter()
        .map_init(
            || -> Result<(File, File)> {
                let exe_file = File::open(exe).with_context(|| format!("cannot open {}", exe.display()))?;
                let zip_file = File::open(zip).with_context(|| format!("cannot open {}", zip.display()))?;
                Ok((exe_file, zip_file))
            },
            |handles, &(zip_entry, nsis_entry)| {
                let (exe_file, zip_file) = match handles {
                    Ok(pair) => pair,
                    Err(error) => return Err(anyhow::anyhow!("{error:#}")),
                };
                let nsis_reader = archive.open_entry_reader(exe_file, nsis_entry, zip_entry.uncompressed_size)?;
                if zip_entry_matches_reader(zip_file, zip, zip_entry, nsis_reader)? {
                    Ok(None)
                } else {
                    Ok(Some(zip_entry.name.as_str()))
                }
            },
        )
        .collect();

    let mut differ = Vec::new();
    for item in comparisons {
        if let Some(path) = item? {
            differ.push(path.to_owned());
        }
    }
    differ.sort();

    if !extra_in_zip.is_empty() || !extra_in_exe.is_empty() || !differ.is_empty() {
        let mut message = String::new();
        if !extra_in_zip.is_empty() {
            message.push_str("Files present only in ZIP:\n");
            for path in &extra_in_zip {
                let _ = writeln!(message, "  {path}");
            }
        }
        if !extra_in_exe.is_empty() {
            message.push_str("Files present only in EXE:\n");
            for path in &extra_in_exe {
                let _ = writeln!(message, "  {path}");
            }
        }
        if !differ.is_empty() {
            message.push_str("Files with different content:\n");
            for path in &differ {
                let _ = writeln!(message, "  {path}");
            }
        }
        bail!("{message}");
    }

    Ok(zip_entries.len())
}

/// Generates `idea_win.nsh` referencing 24-byte placeholder files so 32-bit `makensis` stays far below its
/// 2 GiB datablock limit and finishes in under a second while preserving exact file names, timestamps, and section size.
fn stage_placeholder_installer_list(files: &[(String, PathBuf)], placeholders_dir: &Path) -> Result<(String, Vec<PathBuf>)> {
    let directory_to_files = group_files_by_directory(files);

    let mut replacements: Vec<PathBuf> = Vec::with_capacity(files.len());
    let mut staged_entries: Vec<(usize, PathBuf, Option<SystemTime>)> = Vec::with_capacity(files.len());
    let mut extra_size_kb = 0u64;

    let mut body = String::new();
    for (dir, dir_files) in &directory_to_files {
        if dir_files.is_empty() {
            continue;
        }
        body.push('\n');
        let file_names: Vec<&str> = dir_files.iter().map(|(name, _)| name.as_str()).collect();
        let mut dir_specs: Vec<(String, PathBuf, Option<PathBuf>)> = Vec::with_capacity(dir_files.len());
        for (file_name, abs_path) in dir_files {
            let meta = fs::metadata(abs_path).with_context(|| format!("cannot stat {}", abs_path.display()))?;
            let real_size = meta.len();
            if real_size == 0 {
                dir_specs.push((file_name.clone(), abs_path.clone(), None));
            } else {
                let replacement_index = replacements.len();
                replacements.push(abs_path.clone());
                extra_size_kb = extra_size_kb.saturating_add(real_size.div_ceil(1024).saturating_sub(1));
                // On Unix, `makensis` enumerates and stats every entry in the parent directory for each `File` command
                // (emulating case-insensitive `FindFirstFile`), so keep placeholder directories tiny to avoid O(K^2) stat storms.
                let bucket = replacement_index / 8;
                let placeholder_path = placeholders_dir.join(format!("b{bucket}")).join(format!("p{replacement_index}"));
                staged_entries.push((replacement_index, placeholder_path.clone(), meta.modified().ok()));
                dir_specs.push((file_name.clone(), abs_path.clone(), Some(placeholder_path)));
            }
        }
        write_with_long_path_support(&mut body, Some(dir.as_str()), &file_names, |out| {
            let escaped = escape_win_path(dir);
            if dir.is_empty() {
                out.push_str("SetOutPath \"$INSTDIR\"\n");
            } else {
                let _ = writeln!(out, "SetOutPath \"$INSTDIR\\{escaped}\"");
            }
            for (file_name, abs_path, placeholder_path) in &dir_specs {
                if let Some(placeholder) = placeholder_path {
                    let oname = escape_nsis_oname(file_name);
                    let _ = writeln!(out, "File \"/oname={oname}\" \"{}\"", placeholder.display());
                } else {
                    let _ = writeln!(out, "File \"{}\"", abs_path.display());
                }
            }
        });
    }

    let num_buckets = staged_entries.len().div_ceil(8);
    for bucket in 0..num_buckets {
        fs::create_dir_all(placeholders_dir.join(format!("b{bucket}")))?;
    }
    staged_entries.par_iter().try_for_each(|(index, path, mtime)| -> Result<()> {
        let mut file = File::create(path).with_context(|| format!("cannot create placeholder {}", path.display()))?;
        file.write_all(&encode_placeholder(*index))?;
        if let Some(modified) = mtime {
            let _ = file.set_modified(*modified);
        }
        Ok(())
    })?;

    let mut installer = String::with_capacity(body.len() + 64);
    installer.push_str("SetCompress off\n");
    if extra_size_kb > 0 {
        let _ = writeln!(installer, "AddSize {extra_size_kb}");
    }
    installer.push_str(&body);
    installer.push_str("\nSetCompress auto\n");
    Ok((installer, replacements))
}

fn group_files_by_directory(files: &[(String, PathBuf)]) -> BTreeMap<String, Vec<(String, PathBuf)>> {
    let mut directory_to_files: BTreeMap<String, Vec<(String, PathBuf)>> = BTreeMap::new();
    for (relative_path, abs_path) in files {
        let (dir, file_name) = match relative_path.rsplit_once('/') {
            Some((dir, name)) => (dir.to_owned(), name.to_owned()),
            None => (String::new(), relative_path.clone()),
        };
        directory_to_files
            .entry(dir.clone())
            .or_default()
            .push((file_name, abs_path.clone()));
        register_parent_directories(&dir, &mut directory_to_files);
    }
    for list in directory_to_files.values_mut() {
        list.sort_by(|first, second| first.0.cmp(&second.0));
    }
    directory_to_files
}

/// Generates `(idea_win.nsh, un_idea_win.nsh)` matching `NsisFileListGenerator.kt`.
pub(crate) fn generate_nsis_file_lists(files: &[(String, PathBuf)]) -> (String, String) {
    let directory_to_files = group_files_by_directory(files);
    let mut relative_paths: Vec<String> = files.iter().map(|(path, _)| path.clone()).collect();
    relative_paths.sort();

    let mut installer = String::new();
    for (dir, dir_files) in &directory_to_files {
        if dir_files.is_empty() {
            continue;
        }
        installer.push('\n');
        let file_names: Vec<&str> = dir_files.iter().map(|(name, _)| name.as_str()).collect();
        write_with_long_path_support(&mut installer, Some(dir.as_str()), &file_names, |out| {
            let escaped = escape_win_path(dir);
            if dir.is_empty() {
                out.push_str("SetOutPath \"$INSTDIR\"\n");
            } else {
                let _ = writeln!(out, "SetOutPath \"$INSTDIR\\{escaped}\"");
            }
            for (_, abs_path) in dir_files {
                let _ = writeln!(out, "File \"{}\"", abs_path.display());
            }
        });
    }

    let mut uninstaller = String::new();
    for path in &relative_paths {
        write_with_long_path_support(&mut uninstaller, None, &[path.as_str()], |out| {
            let escaped = escape_win_path(path);
            let _ = writeln!(out, "Delete \"$INSTDIR\\{escaped}\"");
            if path.ends_with(".py") {
                let _ = writeln!(out, "Delete \"$INSTDIR\\{escaped}c\"");
            }
        });
    }
    uninstaller.push('\n');
    let directories: BTreeSet<&str> = directory_to_files.keys().map(String::as_str).collect();
    for dir in directories.into_iter().rev() {
        if !dir.is_empty() {
            write_with_long_path_support(&mut uninstaller, None, &[dir], |out| {
                let escaped = escape_win_path(dir);
                let _ = writeln!(out, "RMDir /R \"$INSTDIR\\{escaped}\\__pycache__\"");
                let _ = writeln!(out, "RMDir \"$INSTDIR\\{escaped}\"");
            });
        }
    }
    uninstaller.push_str("RMDir \"$INSTDIR\"\n");

    (installer, uninstaller)
}

fn register_parent_directories(dir: &str, directory_to_files: &mut BTreeMap<String, Vec<(String, PathBuf)>>) {
    let mut current = dir;
    while let Some((parent, _)) = current.rsplit_once('/') {
        directory_to_files.entry(parent.to_owned()).or_default();
        current = parent;
    }
    if !dir.is_empty() {
        directory_to_files.entry(String::new()).or_default();
    }
}

fn escape_win_path(path: &str) -> String {
    path.replace('/', "\\").replace('$', "$$")
}

fn escape_nsis_oname(file_name: &str) -> String {
    file_name.replace('$', "$$").replace('"', "$\\\"")
}

fn write_with_long_path_support(out: &mut String, relative_path: Option<&str>, files: &[&str], write_body: impl FnOnce(&mut String)) {
    let long_paths = guess_max_path_length(relative_path, files) > MAX_PATH;
    if long_paths {
        out.push_str("Push $INSTDIR\nGetFullPathName $INSTDIR \"$INSTDIR\"\nStrCpy $INSTDIR \"\\\\?\\$INSTDIR\"\n");
    }
    write_body(out);
    if long_paths {
        out.push_str("Pop $INSTDIR\n");
    }
}

fn guess_max_path_length(relative_path: Option<&str>, files: &[&str]) -> usize {
    let dir_len = INST_DIR_GUESSED_LENGTH + relative_path.map_or(0, |path| path.len() + 1);
    dir_len + files.iter().map(|name| name.len()).max().unwrap_or(0)
}

pub(crate) struct ConfigNsiParams<'a> {
    pub arch: WindowsArch,
    pub images_dir: &'a Path,
    pub app: &'a ResolvedAppMeta,
    pub build_number: &'a str,
    pub base_file_name: &'a str,
    pub product_code: &'a str,
    pub file_associations: &'a [String],
    pub full_name_override: Option<&'a str>,
    pub alternative_full_name: Option<&'a str>,
    pub uninstall_feedback_url: Option<&'a str>,
    pub install_dir_name_override: Option<&'a str>,
    pub system_selector: &'a str,
    pub uninstaller_sign_cmd: &'a str,
}

pub(crate) fn render_config_nsi(params: &ConfigNsiParams<'_>) -> String {
    let expected_arch = params.arch.image_file_machine();
    let mui_product = params.full_name_override.unwrap_or(&params.app.full_product_name);
    let mui_product_alt = params.alternative_full_name.unwrap_or("");
    let associations = if params.file_associations.is_empty() {
        "NoAssociation".to_owned()
    } else {
        params
            .file_associations
            .iter()
            .map(|ext| if ext.starts_with('.') { ext.clone() } else { format!(".{ext}") })
            .collect::<Vec<_>>()
            .join(",")
    };
    let uninstall_web_page = if params.app.is_eap {
        String::new()
    } else {
        params.uninstall_feedback_url.map_or_else(String::new, |template| {
            template
                .replace("{productCode}", params.product_code)
                .replace("{majorVersion}", &params.app.major_version)
                .replace("{minorVersion}", &params.app.minor_version)
        })
    };
    let install_dir_and_shortcut_name = if let Some(custom) = params.install_dir_name_override {
        custom.to_owned()
    } else {
        let ver = if params.app.is_eap {
            params.build_number
        } else {
            &params.app.version
        };
        format!("{mui_product} {ver}")
    };
    let file_version_num = amend_version_number(&params.build_number.replace(".SNAPSHOT", ".0"));
    let product_version_num = amend_version_number(&format!("{}.{}", params.app.major_version, params.app.minor_version));
    let version_string = if params.app.is_eap {
        params.build_number.to_owned()
    } else {
        format!("{}.{}", params.app.major_version, params.app.minor_version)
    };

    format!(
        "!define INSTALLER_ARCH {expected_arch}\n\
!define IMAGES_LOCATION \"{}\"\n\
\n\
!define MANUFACTURER \"{}\"\n\
!define MUI_PRODUCT \"{mui_product}\"\n\
!define MUI_PRODUCT_ALT \"{mui_product_alt}\"\n\
!define PRODUCT_EXE_FILE \"{}64.exe\"\n\
!define PRODUCT_ICON_FILE \"install.ico\"\n\
!define PRODUCT_UNINSTALL_ICON_FILE \"uninstall.ico\"\n\
!define PRODUCT_LOGO_FILE \"logo.bmp\"\n\
!define PRODUCT_HEADER_FILE \"headerlogo.bmp\"\n\
!define ASSOCIATION \"{associations}\"\n\
!define UNINSTALL_WEB_PAGE \"{uninstall_web_page}\"\n\
\n\
!define MUI_VERSION_MAJOR \"{}\"\n\
!define MUI_VERSION_MINOR \"{}\"\n\
!define VER_BUILD {}\n\
!define FILE_VERSION_NUM {file_version_num}\n\
!define PRODUCT_VERSION_NUM {product_version_num}\n\
!define INSTALL_DIR_AND_SHORTCUT_NAME \"{install_dir_and_shortcut_name}\"\n\
!define PRODUCT_WITH_VER \"${{MUI_PRODUCT}} {version_string}\"\n\
!define PRODUCT_PATHS_SELECTOR \"{}\"\n\
\n\
!uninstfinalize \"{}\"\n",
        params.images_dir.display(),
        params.app.short_company_name,
        params.base_file_name,
        params.app.major_version,
        params.app.minor_version,
        params.build_number,
        params.system_selector,
        params.uninstaller_sign_cmd,
    )
}

pub(crate) fn amend_version_number(base: &str) -> String {
    let dots = base.bytes().filter(|&b| b == b'.').count();
    format!("{base}{}", ".0".repeat(3usize.saturating_sub(dots)))
}

pub(crate) fn check_build_number(build_number: &str) -> Result<()> {
    let mut digits = String::new();
    for ch in build_number.chars().chain(std::iter::once('.')) {
        if ch.is_ascii_digit() {
            digits.push(ch);
        } else if !digits.is_empty() {
            if let Ok(number) = digits.parse::<u64>()
                && number > 65535
            {
                bail!("{build_number}: the build number component '{number}' cannot exceed 65535");
            }
            digits.clear();
        }
    }
    Ok(())
}

fn read_data_directory_name(product_info_path: &Path) -> Result<String> {
    let text = fs::read_to_string(product_info_path).with_context(|| format!("cannot read {}", product_info_path.display()))?;
    let value: serde_json::Value =
        serde_json::from_str(&text).with_context(|| format!("{} is not valid JSON", product_info_path.display()))?;
    value
        .get("dataDirectoryName")
        .and_then(serde_json::Value::as_str)
        .filter(|name| !name.is_empty())
        .map(str::to_owned)
        .with_context(|| format!("{} has no non-empty dataDirectoryName", product_info_path.display()))
}

fn copy_tree_files(source_dir: &Path, target_dir: &Path) -> Result<()> {
    for entry in WalkDir::new(source_dir).min_depth(1).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", source_dir.display()))?;
        let relative = entry.path().strip_prefix(source_dir)?;
        let destination = target_dir.join(relative);
        if entry.file_type().is_dir() {
            fs::create_dir_all(&destination)?;
        } else {
            if let Some(parent) = destination.parent() {
                fs::create_dir_all(parent)?;
            }
            fs::copy(entry.path(), &destination)
                .with_context(|| format!("cannot copy {} to {}", entry.path().display(), destination.display()))?;
        }
    }
    Ok(())
}

fn stage_images(images: &[PathBuf], images_dir: &Path) -> Result<()> {
    if images.is_empty() {
        bail!("at least one Windows installer image or directory must be provided");
    }
    for image in images {
        if image.is_dir() {
            copy_tree_files(image, images_dir)?;
        } else {
            let Some(name) = image.file_name() else {
                bail!("image path has no file name: {}", image.display());
            };
            fs::copy(image, images_dir.join(name)).with_context(|| format!("cannot copy installer image {}", image.display()))?;
        }
    }
    for required in ["install.ico", "uninstall.ico", "logo.bmp", "headerlogo.bmp"] {
        if !images_dir.join(required).is_file() {
            bail!("missing required Windows installer image {required}");
        }
    }
    Ok(())
}

fn is_nsisbi_dir(nsis_dir: &Path) -> bool {
    nsis_dir.join("Stubs").join("lzma-amd64-unicode").is_file()
}

fn resolve_makensis_binary(nsis_dir: &Path, work_dir: &Path) -> Result<PathBuf> {
    let ext = if cfg!(windows) {
        ".exe"
    } else {
        let os = match env::consts::OS {
            "macos" => "mac",
            "linux" => "linux",
            other => bail!("unsupported host OS {other:?} for NSIS"),
        };
        let arch = match env::consts::ARCH {
            "x86_64" => "amd64",
            "aarch64" => "aarch64",
            other => bail!("unsupported host CPU {other:?} for NSIS"),
        };
        return prepare_unix_makensis(nsis_dir, work_dir, &format!("-{os}-{arch}"));
    };
    let bin = nsis_dir.join("Bin").join(format!("makensis{ext}"));
    if !bin.is_file() {
        bail!("makensis binary is missing: {}", bin.display());
    }
    Ok(bin)
}

fn prepare_unix_makensis(nsis_dir: &Path, work_dir: &Path, suffix: &str) -> Result<PathBuf> {
    let bin = nsis_dir.join("Bin").join(format!("makensis{suffix}"));
    if !bin.is_file() {
        bail!("makensis binary is missing: {}", bin.display());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt as _;
        let mode = fs::metadata(&bin)?.permissions().mode();
        if mode & 0o111 != 0 {
            return Ok(bin);
        }
        let copied = work_dir.join(format!("makensis{suffix}"));
        fs::copy(&bin, &copied).with_context(|| format!("cannot copy {}", bin.display()))?;
        fs::set_permissions(&copied, fs::Permissions::from_mode(0o755))?;
        Ok(copied)
    }
    #[cfg(not(unix))]
    {
        let _ = work_dir;
        Ok(bin)
    }
}

fn nsis_posix_single_quote(value: &str) -> String {
    let escaped = value.replace('"', "$\\\"");
    format!("'{}'", escaped.replace('\'', "'\\''"))
}

fn nsis_windows_quote(value: &str) -> String {
    let mut quoted = String::from("$\\\"");
    let mut backslashes = 0usize;
    for ch in value.chars() {
        if ch == '\\' {
            backslashes += 1;
        } else if ch == '"' {
            for _ in 0..=(backslashes * 2) {
                quoted.push('\\');
            }
            quoted.push_str("$\\\"");
            backslashes = 0;
        } else {
            for _ in 0..backslashes {
                quoted.push('\\');
            }
            backslashes = 0;
            quoted.push(ch);
        }
    }
    for _ in 0..(backslashes * 2) {
        quoted.push('\\');
    }
    quoted.push_str("$\\\"");
    quoted
}

fn format_uninstaller_sign_cmd(
    tool: &Path,
    copy_out: &Path,
    work_dir: &Path,
    client: &Path,
    options: &WindowsSignOptions<'_>,
    credentials: Option<&Path>,
    windows: bool,
) -> String {
    let mut args = vec![
        "--target=%1".to_owned(),
        format!("--copy-out={}", copy_out.display()),
        format!("--work-dir={}", work_dir.display()),
        format!("--sign-client={}", client.display()),
    ];
    match options {
        WindowsSignOptions::File(path) => args.push(format!("--sign-options={}", path.display())),
        WindowsSignOptions::Inline(inline) => {
            args.push(format!("--content-type={}", inline.content_type));
            for (key, value) in &inline.extensions {
                args.push(format!("--extension={key}={value}"));
            }
        }
    }
    if let Some(creds) = credentials {
        args.push(format!("--sign-credentials={}", creds.display()));
    }
    if windows {
        // NSIS runs `!uninstfinalize` via `cmd.exe /C`, which strips the first and last quote when
        // multiple quoted arguments are present; wrapping the entire command in extra outer quotes
        // preserves all inner argument quotes.
        let quoted_args = args.iter().map(|arg| nsis_windows_quote(arg)).collect::<Vec<_>>().join(" ");
        format!(
            "$\\\"{} sign-uninstaller {quoted_args}$\\\"",
            nsis_windows_quote(&tool.display().to_string()),
        )
    } else {
        let mut full = Vec::with_capacity(args.len() + 2);
        full.push(tool.display().to_string());
        full.push("sign-uninstaller".to_owned());
        full.extend(args);
        full.iter().map(|arg| nsis_posix_single_quote(arg)).collect::<Vec<_>>().join(" ")
    }
}

fn format_uninstaller_copy_cmd(uninstaller_copy: &Path, windows: bool) -> String {
    if windows {
        format!(
            "COPY /B /Y $\\\"%1$\\\" {}",
            nsis_windows_quote(&uninstaller_copy.display().to_string())
        )
    } else {
        format!("cp -f '%1' {}", nsis_posix_single_quote(&uninstaller_copy.display().to_string()))
    }
}

fn move_or_copy_replace(source: &Path, destination: &Path) -> Result<()> {
    if destination.exists() {
        let _ = fs::remove_file(destination);
    }
    if fs::rename(source, destination).is_ok() {
        return Ok(());
    }
    fs::copy(source, destination).with_context(|| format!("cannot copy {} to {}", source.display(), destination.display()))?;
    Ok(())
}

fn write_single_signed_name(list_path: &Path, file: &Path) -> Result<()> {
    let name = file
        .file_name()
        .and_then(|value| value.to_str())
        .with_context(|| format!("non-UTF-8 file name {}", file.display()))?;
    if let Some(parent) = list_path.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent)?;
    }
    fs::write(list_path, format!("{name}\n")).with_context(|| format!("cannot write {}", list_path.display()))
}

struct WorkDir {
    path: PathBuf,
}

impl WorkDir {
    fn create(prefix: &str) -> Result<Self> {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let nanos = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |time| time.as_nanos());
        let index = NEXT.fetch_add(1, Ordering::Relaxed);
        let path = env::temp_dir().join(format!("{prefix}-{}-{nanos}-{index}", std::process::id()));
        fs::create_dir_all(&path).with_context(|| format!("cannot create {}", path.display()))?;
        Ok(Self { path })
    }
}

impl Drop for WorkDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

#[cfg(test)]
mod tests;
