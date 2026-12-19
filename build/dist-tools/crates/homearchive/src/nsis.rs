// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Windows NSIS `.exe` installer compilation and `.exe` vs `.win.zip` equivalence checking.
//!
//! Mirrors `WinExeInstallerBuilder.kt`, `NsisFileListGenerator.kt`, and
//! `WindowsDistributionBuilder.checkThatExeInstallerAndZipWithJbrAreTheSame`.

use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::env;
use std::ffi::OsString;
use std::fmt::Write as _;
use std::fs;
use std::io::ErrorKind;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, Result, bail};
use appinfo::ApplicationInfo;
use component::layout::read_layout;
use rayon::prelude::*;
use walkdir::WalkDir;

use crate::home::{ExportLinks, Metadata, export_home, layout_home_prefix, plan_home};
use crate::installer::read_build_number;
use crate::join_slash;
use crate::zip_archive::{list_zip_entries, zip_entry_matches_file};

const MAX_PATH: usize = 260;
const INST_DIR_GUESSED_LENGTH: usize =
    "C:\\Users\\some-reasonably-long-user-name\\AppData\\Local\\JetBrains\\IntelliJ IDEA Community Edition 2024.1.2.SNAPSHOT\\".len() + 10;

const ACCOUNT_NAME: &str = "SERVICE_ACCOUNT_NAME";
const ACCOUNT_TOKEN: &str = "SERVICE_ACCOUNT_TOKEN";
const SERVICE_URL: &str = "SERVICE_URL";

const MAX_SIGN_ATTEMPTS: usize = 4;
const RETRY_BASE_DELAYS: [Duration; MAX_SIGN_ATTEMPTS - 1] = [Duration::from_secs(2), Duration::from_secs(5), Duration::from_secs(10)];
const UNINSTALLER_RETRY_DELAYS_SECS: [u64; MAX_SIGN_ATTEMPTS - 1] = [2, 5, 10];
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

const UNIX_TRANSIENT_ERE: &str = concat!(
    "internal server error|bad gateway|service unavailable|gateway time-?out|too many requests",
    "|connection reset|connection refused|unexpected eof|timed out|tls handshake timeout|i/o timeout|client\\.timeout",
    "|deadline exceeded|broken pipe|temporary failure in name resolution|no such host|server misbehaving|eai_again",
    "|client connection lost|server sent goaway|use of closed network connection",
    "|network is unreachable|host is unreachable|no route to host|forcibly closed",
    "|((^|[^[:alnum:]_/.])(http/[0-9.]+|http|status|status_code|statuscode|code|returned|got|received|response|error)[[:space:]:=(\"']+|<title>)(429|500|502|503|504)([^[:alnum:]]|$)",
    "|(^|[^[:alnum:]/\\_.-])timeout([^[:alnum:]_.-]|$)",
    "|: eof([^[:alnum:]_]|$)",
);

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

/// Optional JetSign configuration used to sign `Uninstall.exe` and the final `.exe` installer.
#[derive(Debug, Clone, Copy)]
pub struct NsisSigning<'a> {
    pub client: &'a Path,
    pub options: &'a Path,
    pub credentials: &'a Path,
    pub signed_files_out: Option<&'a Path>,
    pub uninstaller_signed_files_out: Option<&'a Path>,
}

/// Inputs for [`build_nsis_installer`].
pub struct NsisOptions<'a> {
    pub export: &'a Path,
    pub layout: &'a Path,
    pub nsis_dir: &'a Path,
    pub nsis_conf_dir: &'a Path,
    pub images: &'a [PathBuf],
    pub custom_nsi_files: &'a [PathBuf],
    pub application_info: &'a Path,
    pub build_number_file: &'a Path,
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
    pub out: &'a Path,
    pub uninstaller_out: Option<&'a Path>,
    pub signing: Option<NsisSigning<'a>>,
}

/// Outcome of [`check_nsis_zip`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CheckNsisZipOutcome {
    Checked(usize),
    SkippedMissing7z,
}

#[derive(Debug)]
struct WindowsSignConfig {
    content_type: String,
    extensions: Vec<(String, String)>,
}

struct Credentials {
    name: String,
    token: String,
    url: Option<String>,
}

/// Builds the Windows NSIS `.exe` installer (and optional standalone `Uninstall.exe`) from a Bazel Windows export.
pub fn build_nsis_installer(options: &NsisOptions<'_>) -> Result<()> {
    let prefix = layout_home_prefix(options.layout);
    if !prefix.is_empty() {
        bail!("NSIS installer requires a Windows export at the root, not prefix {prefix:?}");
    }
    let build_number = read_build_number(options.build_number_file)?;
    check_build_number(&build_number)?;

    let layout = read_layout(options.layout)?;
    let export_home = export_home(options.export, prefix)?;
    let plan = plan_home(&export_home, &layout, Metadata::LeaveOutDev, ExportLinks::Staged)?;
    if !plan.links.is_empty() {
        bail!(
            "NSIS installer export {} contains {} symbolic link(s), which Windows installers do not support",
            export_home.display(),
            plan.links.len()
        );
    }

    let excluded_runtime: HashSet<String> = options
        .excluded_runtime_paths
        .iter()
        .map(|item| format!("jbr/{}", item.trim_start_matches('/')))
        .collect();

    let mut files: Vec<(String, PathBuf)> = Vec::with_capacity(plan.files.len());
    for job in plan.files {
        if job.path.rsplit('/').next() == Some(".DS_Store") || excluded_runtime.contains(&job.path) {
            continue;
        }
        let source =
            std::path::absolute(join_slash(&export_home, &job.path)).with_context(|| format!("cannot resolve path for {}", job.path))?;
        files.push((job.path, source));
    }

    let system_selector = match options.system_selector_override {
        Some(value) if !value.is_empty() => value.to_owned(),
        _ => read_data_directory_name(&export_home.join("product-info.json"))?,
    };
    let app = ApplicationInfo::load(options.application_info, &[], None, i64::try_from(options.mtime).unwrap_or(0))?;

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

    let (installer_nsh, uninstaller_nsh) = generate_nsis_file_lists(&files);
    fs::write(nsi_conf_dir.join("idea_win.nsh"), installer_nsh)?;
    fs::write(nsi_conf_dir.join("un_idea_win.nsh"), uninstaller_nsh)?;

    let parsed_signing = match options.signing {
        Some(signing) => Some((
            std::path::absolute(signing.client).with_context(|| signing.client.display().to_string())?,
            read_windows_sign_config(signing.options)?,
            Credentials::read(signing.credentials)?,
            signing,
        )),
        None => None,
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

    let uninstaller_sign_cmd = match (&uninstaller_abs, &parsed_signing) {
        (None, _) => "echo uninstaller not published".to_owned(),
        (Some(uninstaller_copy), Some((client, sign_config, credentials, _))) => {
            let script = prepare_uninstaller_sign_script(&nsi_conf_dir, client, sign_config, credentials.url.as_deref(), uninstaller_copy)?;
            format_uninstaller_sign_cmd(&script, cfg!(windows))
        }
        (Some(uninstaller_copy), None) => format_uninstaller_copy_cmd(uninstaller_copy, cfg!(windows)),
    };

    let config_nsi = render_config_nsi(&ConfigNsiParams {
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

    let abs_nsis_dir = std::path::absolute(options.nsis_dir).with_context(|| options.nsis_dir.display().to_string())?;
    let makensis = resolve_makensis_binary(&abs_nsis_dir, &work.path)?;
    let out_stem = "installer";
    let mut command = Command::new(&makensis);
    if cfg!(windows) {
        command
            .arg("/V2")
            .arg(format!("/DIPR={}", options.associate_ipr))
            .arg(format!("/DOUT_DIR={}", out_dir.display()))
            .arg(format!("/DOUT_FILE={out_stem}"));
    } else {
        command
            .arg("-V2")
            .arg(format!("-DIPR={}", options.associate_ipr))
            .arg(format!("-DOUT_DIR={}", out_dir.display()))
            .arg(format!("-DOUT_FILE={out_stem}"))
            .env("NSISDIR", &abs_nsis_dir)
            .env("LC_CTYPE", "C.UTF-8");
    }
    if let Some((_, _, credentials, _)) = &parsed_signing {
        command.env(ACCOUNT_NAME, &credentials.name).env(ACCOUNT_TOKEN, &credentials.token);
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

    if let Some(parent) = options.out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }

    if let Some((client, sign_config, credentials, signing)) = &parsed_signing {
        let sign_dir = work.path.join("sign-exe");
        let signed_exe = sign_windows_exe(client, sign_config, credentials, &sign_dir, &built_exe)?;
        copy_replace(&signed_exe, options.out)?;
        if let Some(list_path) = signing.signed_files_out {
            write_single_signed_name(list_path, options.out)?;
        }
        if let (Some(uninstaller_path), Some(list_path)) = (options.uninstaller_out, signing.uninstaller_signed_files_out) {
            write_single_signed_name(list_path, uninstaller_path)?;
        }
    } else {
        copy_replace(&built_exe, options.out)?;
    }
    Ok(())
}

/// Verifies that unpacking `exe` with `7z x -bd` yields the exact same files and bytes as `zip`
/// (excluding NSIS-only `$PLUGINSDIR`, `bin/Uninstall.exe`, and `bin/Uninstall.exe.nsis`).
pub fn check_nsis_zip(exe: &Path, zip: &Path, seven_zip: Option<&Path>, allow_missing_7z: bool) -> Result<CheckNsisZipOutcome> {
    let tool = match seven_zip {
        Some(path) => Some(path.to_path_buf()),
        None => find_seven_zip(),
    };
    let Some(seven_zip_bin) = tool else {
        if allow_missing_7z {
            return Ok(CheckNsisZipOutcome::SkippedMissing7z);
        }
        bail!("7z is required on PATH to validate {} against {}", exe.display(), zip.display());
    };

    let abs_exe = std::path::absolute(exe).with_context(|| exe.display().to_string())?;
    let work = WorkDir::create("homearchive-check-nsis")?;
    let output = Command::new(&seven_zip_bin)
        .args(["x", "-bd"])
        .arg(&abs_exe)
        .current_dir(&work.path)
        .output()
        .with_context(|| format!("cannot run {}", seven_zip_bin.display()))?;
    if !output.status.success() {
        bail!(
            "{} x -bd {} failed with {}:\n{}{}",
            seven_zip_bin.display(),
            abs_exe.display(),
            output.status,
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
    }

    let plugins_dir = work.path.join("$PLUGINSDIR");
    if plugins_dir.exists() {
        fs::remove_dir_all(&plugins_dir).with_context(|| format!("cannot remove {}", plugins_dir.display()))?;
    }
    for nsis_file in ["bin/Uninstall.exe.nsis", "bin/Uninstall.exe"] {
        let path = join_slash(&work.path, nsis_file);
        if path.exists() {
            fs::remove_file(&path).with_context(|| format!("cannot remove {}", path.display()))?;
        }
    }

    let checked_count = compare_zip_with_extracted_dir(zip, &work.path)?;
    Ok(CheckNsisZipOutcome::Checked(checked_count))
}

/// Compares all file entries in `zip` against all regular files in `extracted_dir`.
pub(crate) fn compare_zip_with_extracted_dir(zip: &Path, extracted_dir: &Path) -> Result<usize> {
    let entries: Vec<_> = list_zip_entries(zip)?
        .into_iter()
        .filter(|entry| !entry.name.ends_with('/'))
        .collect();
    let expected_names: HashSet<&str> = entries.iter().map(|entry| entry.name.as_str()).collect();

    let comparisons: Vec<Result<Option<(&str, bool)>>> = entries
        .par_iter()
        .map(|entry| {
            let file_in_exe = join_slash(extracted_dir, &entry.name);
            if !file_in_exe.is_file() {
                return Ok(Some((entry.name.as_str(), true)));
            }
            if zip_entry_matches_file(zip, entry, &file_in_exe)? {
                Ok(None)
            } else {
                Ok(Some((entry.name.as_str(), false)))
            }
        })
        .collect();

    let mut extra_in_zip = Vec::new();
    let mut differ = Vec::new();
    for item in comparisons {
        if let Some((path, only_in_zip)) = item? {
            if only_in_zip {
                extra_in_zip.push(path.to_owned());
            } else {
                differ.push(path.to_owned());
            }
        }
    }
    extra_in_zip.sort();
    differ.sort();

    let mut extra_in_exe = Vec::new();
    for entry in WalkDir::new(extracted_dir).min_depth(1).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", extracted_dir.display()))?;
        if !entry.file_type().is_file() {
            continue;
        }
        let Some(relative) = entry.path().strip_prefix(extracted_dir).ok().and_then(distpath::slash_path) else {
            bail!("non-UTF-8 path in extracted installer: {}", entry.path().display());
        };
        if !expected_names.contains(relative.as_str()) {
            extra_in_exe.push(relative);
        }
    }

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

    Ok(entries.len())
}

/// Generates `(idea_win.nsh, un_idea_win.nsh)` matching `NsisFileListGenerator.kt`.
pub(crate) fn generate_nsis_file_lists(files: &[(String, PathBuf)]) -> (String, String) {
    let mut directory_to_files: BTreeMap<String, Vec<(String, PathBuf)>> = BTreeMap::new();
    let mut relative_paths: Vec<String> = Vec::with_capacity(files.len());

    for (relative_path, abs_path) in files {
        relative_paths.push(relative_path.clone());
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
    pub app: &'a ApplicationInfo,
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

fn read_windows_sign_config(path: &Path) -> Result<WindowsSignConfig> {
    let text = fs::read_to_string(path).with_context(|| format!("cannot read signing options {}", path.display()))?;
    let mut content_type = None;
    let mut extensions = Vec::new();
    for line in text.lines() {
        if line.is_empty() {
            continue;
        }
        let Some((key, value)) = line.split_once('=') else {
            continue;
        };
        match key {
            "windows-content-type" => content_type = Some(value.to_owned()),
            "windows-extension" => {
                if let Some((name, val)) = value.split_once('=') {
                    extensions.push((name.to_owned(), val.to_owned()));
                }
            }
            _ => {}
        }
    }
    let content_type = content_type.with_context(|| format!("{} has no windows-content-type", path.display()))?;
    Ok(WindowsSignConfig { content_type, extensions })
}

impl Credentials {
    fn read(path: &Path) -> Result<Self> {
        let text = fs::read_to_string(path).with_context(|| {
            format!(
                "cannot read signing credentials {}, which must state {ACCOUNT_NAME} and {ACCOUNT_TOKEN}",
                path.display()
            )
        })?;
        let (mut name, mut token, mut url) = (None, None, None);
        for line in text.lines().filter(|line| !line.trim().is_empty()) {
            let Some((key, value)) = line.split_once('=') else {
                bail!("signing credentials {} hold a line that is not key=value", path.display());
            };
            let value = value.trim();
            if value.is_empty() {
                continue;
            }
            match key.trim() {
                ACCOUNT_NAME => name = Some(value.to_owned()),
                ACCOUNT_TOKEN => token = Some(value.to_owned()),
                SERVICE_URL => url = Some(value.to_owned()),
                other => bail!("signing credentials {} state unknown key {other}", path.display()),
            }
        }
        match (name, token) {
            (Some(name), Some(token)) => Ok(Self { name, token, url }),
            _ => bail!(
                "signing credentials {} do not state {ACCOUNT_NAME} and {ACCOUNT_TOKEN}",
                path.display()
            ),
        }
    }
}

fn posix_single_quote(value: &str) -> String {
    format!("'{}'", value.replace('\'', "'\\''"))
}

fn format_uninstaller_sign_cmd(script: &Path, windows: bool) -> String {
    if windows {
        format!("$\\\"{}$\\\" $\\\"%1$\\\"", script.display())
    } else {
        format!("{} '%1'", posix_single_quote(&script.display().to_string()))
    }
}

fn format_uninstaller_copy_cmd(uninstaller_copy: &Path, windows: bool) -> String {
    if windows {
        format!("COPY /B /Y $\\\"%1$\\\" $\\\"{}$\\\"", uninstaller_copy.display())
    } else {
        format!("cp -f '%1' {}", posix_single_quote(&uninstaller_copy.display().to_string()))
    }
}

fn render_unix_uninstaller_sign_script(
    nsi_conf_dir: &Path,
    client: &Path,
    sign_config: &WindowsSignConfig,
    server_url: Option<&str>,
    signed_dir: &Path,
    uninstaller_copy: &Path,
) -> String {
    render_unix_uninstaller_sign_script_with_delays(
        nsi_conf_dir,
        client,
        sign_config,
        server_url,
        signed_dir,
        uninstaller_copy,
        &UNINSTALLER_RETRY_DELAYS_SECS,
    )
}

fn render_unix_uninstaller_sign_script_with_delays(
    nsi_conf_dir: &Path,
    client: &Path,
    sign_config: &WindowsSignConfig,
    server_url: Option<&str>,
    signed_dir: &Path,
    uninstaller_copy: &Path,
    retry_delays_secs: &[u64],
) -> String {
    let conf_uninst = posix_single_quote(&nsi_conf_dir.join("Uninstall.exe").display().to_string());
    let signed_dir_quoted = posix_single_quote(&signed_dir.display().to_string());
    let signed_uninst = posix_single_quote(&signed_dir.join("Uninstall.exe").display().to_string());
    let copy_path = posix_single_quote(&uninstaller_copy.display().to_string());
    let client_path = posix_single_quote(&client.display().to_string());
    let signed_flag = posix_single_quote(&format!("-signed-files-dir={}", signed_dir.display()));
    let ct_flag = posix_single_quote(&format!("-denoted-content-type={}", sign_config.content_type));
    let log_prefix = posix_single_quote(&nsi_conf_dir.join("sign-uninstaller").display().to_string());
    let transient_pattern = posix_single_quote(UNIX_TRANSIENT_ERE);

    let mut args = vec![client_path, "'-log-format=text'".to_owned()];
    if let Some(url) = server_url {
        args.push(posix_single_quote(&format!("-server-url={url}")));
    }
    if !sign_config.extensions.is_empty() {
        let joined = sign_config
            .extensions
            .iter()
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join(",");
        args.push(posix_single_quote(&format!("-extensions={joined}")));
    }
    args.push(ct_flag);
    args.push(signed_flag);
    args.push(conf_uninst.clone());

    let mut delay_items = String::new();
    for delay in retry_delays_secs {
        let _ = write!(delay_items, "{delay} ");
    }
    delay_items.push_str("''");

    format!(
        "#!/bin/sh\n\
set -eu\n\
mv -f \"$1\" {conf_uninst}\n\
log_file={log_prefix}\".$$.log\"\n\
trap 'rm -f \"$log_file\"' EXIT\n\
for delay in {delay_items}; do\n\
  rm -rf {signed_dir_quoted}\n\
  mkdir -p {signed_dir_quoted}\n\
  status=0\n\
  {} >\"$log_file\" 2>&1 || status=$?\n\
  if [ \"$status\" -eq 0 ]; then\n\
    break\n\
  fi\n\
  if [ -z \"$delay\" ] || ! grep -Eiq {transient_pattern} \"$log_file\"; then\n\
    cat \"$log_file\" >&2\n\
    exit \"$status\"\n\
  fi\n\
  if [ \"$delay\" -gt 0 ]; then\n\
    sleep \"$delay\"\n\
  fi\n\
done\n\
cp -f {signed_uninst} {copy_path}\n\
mv -f {signed_uninst} \"$1\"\n",
        args.join(" "),
    )
}

fn render_windows_uninstaller_sign_script(
    nsi_conf_dir: &Path,
    client: &Path,
    sign_config: &WindowsSignConfig,
    server_url: Option<&str>,
    signed_dir: &Path,
    uninstaller_copy: &Path,
) -> String {
    render_windows_uninstaller_sign_script_with_delays(
        nsi_conf_dir,
        client,
        sign_config,
        server_url,
        signed_dir,
        uninstaller_copy,
        &UNINSTALLER_RETRY_DELAYS_SECS,
    )
}

fn render_windows_uninstaller_sign_script_with_delays(
    nsi_conf_dir: &Path,
    client: &Path,
    sign_config: &WindowsSignConfig,
    server_url: Option<&str>,
    signed_dir: &Path,
    uninstaller_copy: &Path,
    retry_delays_secs: &[u64],
) -> String {
    let extensions_flag = if sign_config.extensions.is_empty() {
        String::new()
    } else {
        let joined = sign_config
            .extensions
            .iter()
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join(",");
        format!(" -extensions={joined}")
    };
    let server_flag = server_url.map_or_else(String::new, |url| format!(" -server-url={url}"));
    let max_attempts = retry_delays_secs.len() + 1;
    let mut wait_rules = String::new();
    for (index, &delay_secs) in retry_delays_secs.iter().enumerate() {
        if delay_secs > 0 {
            let attempt_number = index + 1;
            let pings = delay_secs + 1;
            let _ = write!(wait_rules, "IF %ATTEMPT% EQU {attempt_number} SET WAIT_PINGS={pings}\r\n");
        }
    }

    format!(
        "@ECHO OFF\r\n\
SETLOCAL\r\n\
MOVE /Y \"%~1\" \"{conf}\\Uninstall.exe\"\r\n\
IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n\
SET ATTEMPT=0\r\n\
:RETRY_SIGN\r\n\
SET /A ATTEMPT+=1\r\n\
IF EXIST \"{signed}\" RD /S /Q \"{signed}\"\r\n\
MKDIR \"{signed}\"\r\n\
IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n\
\"{client}\" -log-format=text{server_flag}{extensions_flag} -denoted-content-type={ct} -signed-files-dir=\"{signed}\" \"{conf}\\Uninstall.exe\"\r\n\
SET SIGN_EXIT=%ERRORLEVEL%\r\n\
IF %SIGN_EXIT% EQU 0 GOTO SIGN_OK\r\n\
IF %ATTEMPT% GEQ {max_attempts} EXIT /B %SIGN_EXIT%\r\n\
SET WAIT_PINGS=0\r\n\
{wait_rules}\
IF %WAIT_PINGS% GTR 0 ping -n %WAIT_PINGS% 127.0.0.1 >nul\r\n\
GOTO RETRY_SIGN\r\n\
:SIGN_OK\r\n\
COPY /B /Y \"{signed}\\Uninstall.exe\" \"{copy}\"\r\n\
IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n\
MOVE /Y \"{signed}\\Uninstall.exe\" \"%~1\"\r\n\
IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n",
        conf = nsi_conf_dir.display(),
        client = client.display(),
        ct = sign_config.content_type,
        signed = signed_dir.display(),
        copy = uninstaller_copy.display(),
    )
}

fn prepare_uninstaller_sign_script(
    nsi_conf_dir: &Path,
    client: &Path,
    sign_config: &WindowsSignConfig,
    server_url: Option<&str>,
    uninstaller_copy: &Path,
) -> Result<PathBuf> {
    let signed_dir = nsi_conf_dir.join("_signed");
    fs::create_dir_all(&signed_dir)?;

    let script_path = nsi_conf_dir.join(if cfg!(windows) {
        "sign-uninstaller.cmd"
    } else {
        "sign-uninstaller.sh"
    });
    let content = if cfg!(windows) {
        render_windows_uninstaller_sign_script(nsi_conf_dir, client, sign_config, server_url, &signed_dir, uninstaller_copy)
    } else {
        render_unix_uninstaller_sign_script(nsi_conf_dir, client, sign_config, server_url, &signed_dir, uninstaller_copy)
    };
    fs::write(&script_path, content).with_context(|| format!("cannot write {}", script_path.display()))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt as _;
        fs::set_permissions(&script_path, fs::Permissions::from_mode(0o755))?;
    }
    Ok(script_path)
}

fn sign_windows_exe(
    client: &Path,
    sign_config: &WindowsSignConfig,
    credentials: &Credentials,
    directory: &Path,
    exe_path: &Path,
) -> Result<PathBuf> {
    sign_windows_exe_with_sleep(client, sign_config, credentials, directory, exe_path, &std::thread::sleep)
}

fn sign_windows_exe_with_sleep(
    client: &Path,
    sign_config: &WindowsSignConfig,
    credentials: &Credentials,
    directory: &Path,
    exe_path: &Path,
    sleep: &impl Fn(Duration),
) -> Result<PathBuf> {
    let Some(name) = exe_path.file_name() else {
        bail!("installer path has no file name: {}", exe_path.display());
    };
    let signed_dir = directory.join("signed");
    let mut attempt = 1;
    loop {
        reset_directory(&signed_dir)?;
        let mut command = Command::new(client);
        command
            .arg("-log-format=text")
            .arg(format!("-signed-files-dir={}", signed_dir.display()))
            .arg(format!("-denoted-content-type={}", sign_config.content_type));
        if let Some(url) = &credentials.url {
            command.arg(format!("-server-url={url}"));
        }
        if !sign_config.extensions.is_empty() {
            let joined = sign_config
                .extensions
                .iter()
                .map(|(k, v)| format!("{k}={v}"))
                .collect::<Vec<_>>()
                .join(",");
            command.arg(format!("-extensions={joined}"));
        }
        command
            .arg(exe_path)
            .current_dir(directory)
            .env(ACCOUNT_NAME, &credentials.name)
            .env(ACCOUNT_TOKEN, &credentials.token);

        let output = command
            .output()
            .with_context(|| format!("cannot run signing client {}", client.display()))?;
        if output.status.success() {
            let signed = signed_dir.join(name);
            if !signed.is_file() {
                bail!("signing client wrote no {}", signed.display());
            }
            return Ok(signed);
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
            bail!("signing client exited with {}:\n{combined_output}", output.status);
        }
        bail!(
            "signing client exited with {} after {attempt} attempts:\n{combined_output}",
            output.status
        );
    }
}

fn reset_directory(path: &Path) -> Result<()> {
    match fs::remove_dir_all(path) {
        Ok(()) => {}
        Err(error) if error.kind() == ErrorKind::NotFound => {}
        Err(error) => {
            return Err(anyhow::Error::from(error).context(format!("cannot clean {}", path.display())));
        }
    }
    fs::create_dir_all(path).with_context(|| format!("cannot create {}", path.display()))
}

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
    if destination.exists() {
        let _ = fs::remove_file(destination);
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

fn find_seven_zip() -> Option<PathBuf> {
    let path_var: OsString = env::var_os("PATH")?;
    let candidates: &[&str] = if cfg!(windows) {
        &["7z.exe", "7zz.exe", "7za.exe"]
    } else {
        &["7z", "7zz", "7za"]
    };
    for candidate in candidates {
        for dir in env::split_paths(&path_var) {
            let full = dir.join(candidate);
            if full.is_file() {
                return Some(full);
            }
        }
    }
    None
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
