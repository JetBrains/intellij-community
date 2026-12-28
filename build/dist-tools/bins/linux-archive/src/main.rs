// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes and checks `.tar.gz` archives of Linux installers.

mod cross_platform_zip;
mod launch_model;
mod module_repository;
mod nsis_export;
mod tar_export;
#[cfg(test)]
mod test_support;
mod zip_export;

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use appinfo::ApplicationInfo;
use codesign::{ClientOptions, SignUninstallerRequest, WindowsSignOptions};
use cross_platform_zip::{CrossPlatformZipOptions, PlatformInput, PlatformKey, write_cross_platform_zip};
use launch_model::read_launch_model;
use nsis::{
    NsisAppInfo, NsisBuildNumber, NsisInput, NsisOptions, NsisSigning, NsisSigningMode, WindowsArch, build_nsis_installer, check_nsis_zip,
};
use nsis_export::collect_bazel_export_nsis_input;
use tar_export::{ArchiveSource, LinuxArchive, check_linux_archive, write_linux_archive};
use zip_export::{ZipArchiveOptions, check_zip_archive, mac_zip_root, write_zip_archive};

const BUILD_NUMBER_PLACEHOLDER: &str = "@BUILD_NUMBER@";

const WRITE_USAGE: &str = "usage: linux-archive (--resolved-layout=<file> | --export=<dir> --layout=<file>) --root-directory=<name> --build-number=<file> --mtime=<seconds> --out=<file>";

const CHECK_USAGE: &str = "usage: linux-archive check --archive=<file> (--resolved-layout=<file> | --export=<dir> --layout=<file>) --root-directory=<name> --build-number=<file> [--stamp=<file>]";

const ZIP_USAGE: &str = "usage: linux-archive zip (--resolved-layout=<file> | --export=<dir> --layout=<file>) [--root-directory=<name> | --mac-application-info=<file> | --launch-model=<file>] [--build-number=<file>] --mtime=<seconds> [--without-runtime=<product-info>] [--exclude-runtime=<path>]... [--compression-level=<0-9>] --out=<file>";

const CHECK_ZIP_USAGE: &str = "usage: linux-archive check-zip --archive=<file> (--resolved-layout=<file> | --export=<dir> --layout=<file>) [--root-directory=<name> | --mac-application-info=<file> | --launch-model=<file>] [--build-number=<file>] --mtime=<seconds> [--without-runtime=<product-info>] [--exclude-runtime=<path>]... [--stamp=<file>]";

const NSIS_USAGE: &str = "usage: linux-archive nsis (--resolved-layout=<file> | --export=<dir> --layout=<file>) --nsis-dir=<dir> --nsis-conf-dir=<dir> --image=<file-or-dir>... [--custom-nsi=<file>]... --application-info=<file> --build-number=<file> --mtime=<seconds> --arch=<x64|aarch64> [--launch-model=<file>] [--base-file-name=<name>] [--product-code=<code>] [--associate-ipr] [--file-association=<ext>]... [--full-name=<name>] [--alternative-full-name=<name>] [--uninstall-feedback-url=<url>] [--install-dir-name=<name>] [--system-selector=<name>] [--exclude-runtime=<path>]... [--uninstaller-out=<file>] [--sign-client=<file> --sign-options=<file> --sign-credentials=<file> [--signed-files=<file>] [--uninstaller-signed-files=<file>]] --out=<file>";

const CHECK_NSIS_ZIP_USAGE: &str = "usage: linux-archive check-nsis-zip --exe=<file> --zip=<file> [--stamp=<file>]";

const SIGN_UNINSTALLER_USAGE: &str = "usage: linux-archive sign-uninstaller --target=<file> --copy-out=<file> --work-dir=<dir> --sign-client=<exe> (--sign-options=<file> | --content-type=<mime> [--extension=<k=v>]...) [--sign-credentials=<file>]";

const CROSS_PLATFORM_ZIP_USAGE: &str = "usage: linux-archive cross-platform-zip --platform=<platform>|<resolved-layout>|<product-info>... --launch-model=<file> [--dependencies=<file>]... --mtime=<seconds> [--compression-level=<0-9>] --out=<file>";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut arguments: Vec<OsString> = args.into_iter().collect();
    if let Some(first) = arguments.first().and_then(|arg| arg.to_str()) {
        match first {
            "check" => {
                arguments.remove(0);
                return run_check(arguments);
            }
            "zip" => {
                arguments.remove(0);
                return run_zip(arguments, false);
            }
            "check-zip" => {
                arguments.remove(0);
                return run_zip(arguments, true);
            }
            "nsis" => {
                arguments.remove(0);
                return run_nsis(arguments);
            }
            "check-nsis-zip" => {
                arguments.remove(0);
                return run_check_nsis_zip(arguments);
            }
            "sign-uninstaller" => {
                arguments.remove(0);
                return run_sign_uninstaller(arguments);
            }
            "cross-platform-zip" => {
                arguments.remove(0);
                return run_cross_platform_zip(arguments);
            }
            _ => {}
        }
    }
    run_write(arguments)
}

enum OwnedArchiveSource {
    Export { export: PathBuf, layout: PathBuf },
    ResolvedLayout(PathBuf),
}

impl OwnedArchiveSource {
    fn as_ref(&self) -> ArchiveSource<'_> {
        match self {
            Self::Export { export, layout } => ArchiveSource::Export { export, layout },
            Self::ResolvedLayout(path) => ArchiveSource::ResolvedLayout(path),
        }
    }
}

fn parse_archive_source(options: &mut cli::Options, usage: &str) -> Result<OwnedArchiveSource> {
    let resolved = optional_non_empty_path(options, "--resolved-layout", usage)?;
    let export = optional_non_empty_path(options, "--export", usage)?;
    let layout = optional_non_empty_path(options, "--layout", usage)?;
    match (resolved, export, layout) {
        (Some(path), None, None) => Ok(OwnedArchiveSource::ResolvedLayout(path)),
        (None, Some(export), Some(layout)) => Ok(OwnedArchiveSource::Export { export, layout }),
        (Some(_), _, _) => bail!("--resolved-layout cannot be combined with --export or --layout\n{usage}"),
        (None, _, _) => bail!("either --resolved-layout or both --export and --layout are required\n{usage}"),
    }
}

fn run_write(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{WRITE_USAGE}\n{CHECK_USAGE}");
        return Ok(());
    }
    let source = parse_archive_source(&mut options, WRITE_USAGE)?;
    let root_directory = options
        .require("--root-directory")
        .map_err(|error| anyhow!("{error:#}\n{WRITE_USAGE}"))?;
    let build_number_file = required(&mut options, "--build-number", WRITE_USAGE)?;
    let mtime = options.require("--mtime").map_err(|error| anyhow!("{error:#}\n{WRITE_USAGE}"))?;
    let out = required(&mut options, "--out", WRITE_USAGE)?;
    finish(options, WRITE_USAGE)?;
    let mtime: u64 = mtime
        .parse()
        .with_context(|| format!("--mtime={mtime} is not a number of seconds\n{WRITE_USAGE}"))?;
    let root = archive_root(&root_directory, &build_number_file)?;
    write_linux_archive(&LinuxArchive {
        source: source.as_ref(),
        root: &root,
        mtime,
        out: &out,
    })
}

fn run_check(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{CHECK_USAGE}");
        return Ok(());
    }
    let archive = required(&mut options, "--archive", CHECK_USAGE)?;
    let source = parse_archive_source(&mut options, CHECK_USAGE)?;
    let root_directory = options
        .require("--root-directory")
        .map_err(|error| anyhow!("{error:#}\n{CHECK_USAGE}"))?;
    let build_number_file = required(&mut options, "--build-number", CHECK_USAGE)?;
    let stamp = match options.take("--stamp")? {
        Some(value) if value.is_empty() => bail!("--stamp must not be empty"),
        value => value.map(PathBuf::from),
    };
    finish(options, CHECK_USAGE)?;
    let root = archive_root(&root_directory, &build_number_file)?;
    check_linux_archive(&archive, source.as_ref(), &root)?;
    if let Some(stamp) = stamp {
        fs::write(&stamp, b"").with_context(|| stamp.display().to_string())?;
    }
    Ok(())
}

fn run_zip(arguments: Vec<OsString>, check_mode: bool) -> Result<()> {
    let usage = if check_mode { CHECK_ZIP_USAGE } else { ZIP_USAGE };
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{usage}");
        return Ok(());
    }
    let archive_path = if check_mode {
        required(&mut options, "--archive", usage)?
    } else {
        required(&mut options, "--out", usage)?
    };
    let source = parse_archive_source(&mut options, usage)?;
    let root_directory = options.take("--root-directory")?;
    let mac_app_info = options.take("--mac-application-info")?.map(PathBuf::from);
    let launch_model = options.take("--launch-model")?.map(PathBuf::from);
    let build_number_file = options.take("--build-number")?.map(PathBuf::from);
    let mtime_raw = options.require("--mtime").map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    let without_runtime = options.take("--without-runtime")?.map(PathBuf::from);
    let excluded_runtime_paths = options.take_all("--exclude-runtime")?;
    let compression_level_raw = if check_mode { None } else { options.take("--compression-level")? };
    let stamp = if check_mode {
        match options.take("--stamp")? {
            Some(value) if value.is_empty() => bail!("--stamp must not be empty"),
            value => value.map(PathBuf::from),
        }
    } else {
        None
    };
    finish(options, usage)?;

    let mtime: u64 = mtime_raw
        .parse()
        .with_context(|| format!("--mtime={mtime_raw} is not a number of seconds\n{usage}"))?;
    let compression_level: u32 = match compression_level_raw {
        Some(raw) => raw
            .parse()
            .with_context(|| format!("--compression-level={raw} is not an integer\n{usage}"))?,
        None => 6,
    };
    let root = match (root_directory, launch_model, mac_app_info) {
        (Some(_), Some(_), _) | (Some(_), _, Some(_)) => {
            bail!("--root-directory cannot be combined with --mac-application-info or --launch-model\n{usage}")
        }
        (None, Some(model_path), mac_app_info) => {
            let model = read_launch_model(&model_path)?;
            let overridden_root = match (model.mac_eap_root_directory_name, &mac_app_info) {
                (None, _) => model.mac_root_directory_name,
                (Some(eap_root), Some(app_info)) => {
                    let is_eap = ApplicationInfo::load(app_info, &[], None, i64::try_from(mtime).unwrap_or(0))?.is_eap;
                    if is_eap { Some(eap_root) } else { model.mac_root_directory_name }
                }
                (Some(_), None) => bail!(
                    "--launch-model {} has macBundle.eapRootDirectoryName, so --mac-application-info is required\n{usage}",
                    model_path.display()
                ),
            };
            if let Some(mac_root) = overridden_root {
                if mac_root.ends_with("/Contents") {
                    mac_root
                } else {
                    format!("{mac_root}/Contents")
                }
            } else if let Some(app_info) = mac_app_info {
                mac_zip_root(&app_info, i64::try_from(mtime).unwrap_or(0))?
            } else {
                bail!(
                    "--launch-model {} has no macBundle.rootDirectoryName, so --mac-application-info is required\n{usage}",
                    model_path.display()
                );
            }
        }
        (None, None, Some(app_info)) => mac_zip_root(&app_info, i64::try_from(mtime).unwrap_or(0))?,
        (Some(root_dir), None, None) => {
            if root_dir.contains(BUILD_NUMBER_PLACEHOLDER) {
                let Some(build_number_file) = build_number_file else {
                    bail!("--root-directory uses {BUILD_NUMBER_PLACEHOLDER}, so --build-number is required\n{usage}");
                };
                archive_root(&root_dir, &build_number_file)?
            } else {
                root_dir
            }
        }
        (None, None, None) => String::new(),
    };

    let request = ZipArchiveOptions {
        source: source.as_ref(),
        root: &root,
        mtime,
        without_runtime: without_runtime.as_deref(),
        excluded_runtime_paths: &excluded_runtime_paths,
        compression_level,
        out: &archive_path,
    };
    if check_mode {
        check_zip_archive(&request)?;
        if let Some(stamp) = stamp {
            fs::write(&stamp, b"").with_context(|| stamp.display().to_string())?;
        }
        Ok(())
    } else {
        write_zip_archive(&request)
    }
}

fn run_nsis(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{NSIS_USAGE}");
        return Ok(());
    }
    let source = parse_archive_source(&mut options, NSIS_USAGE)?;
    let nsis_dir = required(&mut options, "--nsis-dir", NSIS_USAGE)?;
    let nsis_conf_dir = required(&mut options, "--nsis-conf-dir", NSIS_USAGE)?;
    let images: Vec<PathBuf> = options.take_all("--image")?.into_iter().map(PathBuf::from).collect();
    let custom_nsi_files: Vec<PathBuf> = options.take_all("--custom-nsi")?.into_iter().map(PathBuf::from).collect();
    let application_info = required(&mut options, "--application-info", NSIS_USAGE)?;
    let build_number_file = required(&mut options, "--build-number", NSIS_USAGE)?;
    let mtime_raw = options.require("--mtime").map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?;
    let arch_raw = options.require("--arch").map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?;
    let launch_model_path = options.take("--launch-model")?.map(PathBuf::from);
    let base_file_name = options.take("--base-file-name")?.filter(|value| !value.is_empty());
    let product_code = options.take("--product-code")?.filter(|value| !value.is_empty());
    let associate_ipr_flag = options.flag("--associate-ipr")?;
    let file_associations_cli = options.take_all("--file-association")?;
    let full_name_override = options.take("--full-name")?.filter(|value| !value.is_empty());
    let alternative_full_name = options.take("--alternative-full-name")?.filter(|value| !value.is_empty());
    let uninstall_feedback_url = options.take("--uninstall-feedback-url")?.filter(|value| !value.is_empty());
    let install_dir_name_override = options.take("--install-dir-name")?.filter(|value| !value.is_empty());
    let system_selector_override = options.take("--system-selector")?.filter(|value| !value.is_empty());
    let excluded_runtime_paths = options.take_all("--exclude-runtime")?;
    let out = required(&mut options, "--out", NSIS_USAGE)?;
    let uninstaller_out = options.take("--uninstaller-out")?.map(PathBuf::from);
    let sign_client = options.take("--sign-client")?.map(PathBuf::from);
    let sign_options = options.take("--sign-options")?.map(PathBuf::from);
    let sign_credentials = options.take("--sign-credentials")?.map(PathBuf::from);
    let signed_files_out = options.take("--signed-files")?.map(PathBuf::from);
    let uninstaller_signed_files_out = options.take("--uninstaller-signed-files")?.map(PathBuf::from);
    finish(options, NSIS_USAGE)?;

    let launch_model = launch_model_path.as_deref().map(read_launch_model).transpose()?;
    let windows_installer = launch_model.as_ref().and_then(|model| model.windows_installer.as_ref());
    let Some(base_file_name) = base_file_name.or_else(|| launch_model.as_ref().and_then(|model| model.base_file_name.clone())) else {
        bail!("--base-file-name is required\n{NSIS_USAGE}");
    };
    let Some(product_code) = product_code.or_else(|| launch_model.as_ref().and_then(|model| model.product_code.clone())) else {
        bail!("--product-code is required\n{NSIS_USAGE}");
    };
    let associate_ipr = if associate_ipr_flag {
        true
    } else {
        windows_installer.is_some_and(|wi| wi.associate_ipr)
    };
    let file_associations = if file_associations_cli.is_empty() {
        windows_installer.map_or_else(Vec::new, |wi| wi.file_associations.clone())
    } else {
        file_associations_cli
    };
    let full_name_override = full_name_override.or_else(|| windows_installer.and_then(|wi| wi.full_name.clone()));
    let alternative_full_name = alternative_full_name.or_else(|| windows_installer.and_then(|wi| wi.alternative_full_name.clone()));
    let uninstall_feedback_url = uninstall_feedback_url.or_else(|| windows_installer.and_then(|wi| wi.uninstall_feedback_url.clone()));
    let install_dir_name_override = install_dir_name_override.or_else(|| windows_installer.and_then(|wi| wi.install_dir_name.clone()));

    let mtime: u64 = mtime_raw
        .parse()
        .with_context(|| format!("--mtime={mtime_raw} is not a number of seconds\n{NSIS_USAGE}"))?;
    let arch = WindowsArch::parse(&arch_raw)?;

    let signing = match (&sign_client, &sign_options, &sign_credentials) {
        (None, None, None) => None,
        (Some(client), Some(opts), Some(creds)) => Some(NsisSigningMode::Full(NsisSigning {
            client,
            options: opts,
            credentials: creds,
            signed_files_out: signed_files_out.as_deref(),
            uninstaller_signed_files_out: uninstaller_signed_files_out.as_deref(),
        })),
        _ => bail!("--sign-client, --sign-options, and --sign-credentials must be provided together\n{NSIS_USAGE}"),
    };

    let nsis_input = collect_bazel_export_nsis_input(source.as_ref())?;
    build_nsis_installer(&NsisOptions {
        input: NsisInput::FileList {
            files: &nsis_input.files,
            product_info: nsis_input.product_info.as_deref(),
        },
        nsis_dir: &nsis_dir,
        nsis_conf_dir: &nsis_conf_dir,
        community_dir: None,
        images: &images,
        custom_nsi_files: &custom_nsi_files,
        app_info: NsisAppInfo::XmlFile(&application_info),
        build_number: NsisBuildNumber::File(&build_number_file),
        mtime,
        arch,
        base_file_name: &base_file_name,
        product_code: &product_code,
        associate_ipr,
        file_associations: &file_associations,
        full_name_override: full_name_override.as_deref(),
        alternative_full_name: alternative_full_name.as_deref(),
        uninstall_feedback_url: uninstall_feedback_url.as_deref(),
        install_dir_name_override: install_dir_name_override.as_deref(),
        system_selector_override: system_selector_override.as_deref(),
        excluded_runtime_paths: &excluded_runtime_paths,
        log_dir: None,
        out: &out,
        uninstaller_out: uninstaller_out.as_deref(),
        signing,
    })
}

fn run_check_nsis_zip(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{CHECK_NSIS_ZIP_USAGE}");
        return Ok(());
    }
    let exe = required(&mut options, "--exe", CHECK_NSIS_ZIP_USAGE)?;
    let zip = required(&mut options, "--zip", CHECK_NSIS_ZIP_USAGE)?;
    let stamp = match options.take("--stamp")? {
        Some(value) if value.is_empty() => bail!("--stamp must not be empty"),
        value => value.map(PathBuf::from),
    };
    finish(options, CHECK_NSIS_ZIP_USAGE)?;

    let checked_count = check_nsis_zip(&exe, &zip)?;
    if let Some(stamp) = stamp {
        let note = format!("checked {checked_count} file(s)\n");
        fs::write(&stamp, note).with_context(|| stamp.display().to_string())?;
    }
    Ok(())
}

fn run_sign_uninstaller(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{SIGN_UNINSTALLER_USAGE}");
        return Ok(());
    }
    let target = required(&mut options, "--target", SIGN_UNINSTALLER_USAGE)?;
    let copy_out = required(&mut options, "--copy-out", SIGN_UNINSTALLER_USAGE)?;
    let work_dir = required(&mut options, "--work-dir", SIGN_UNINSTALLER_USAGE)?;
    let sign_client = required(&mut options, "--sign-client", SIGN_UNINSTALLER_USAGE)?;
    let sign_options_file = optional_non_empty_path(&mut options, "--sign-options", SIGN_UNINSTALLER_USAGE)?;
    let content_type = optional_non_empty_string(&mut options, "--content-type", SIGN_UNINSTALLER_USAGE)?;
    let raw_extensions = options
        .take_all("--extension")
        .map_err(|error| anyhow!("{error:#}\n{SIGN_UNINSTALLER_USAGE}"))?;
    let sign_credentials = optional_non_empty_path(&mut options, "--sign-credentials", SIGN_UNINSTALLER_USAGE)?;
    finish(options, SIGN_UNINSTALLER_USAGE)?;

    let sign_options = match (sign_options_file.as_deref(), content_type) {
        (Some(path), None) => {
            if !raw_extensions.is_empty() {
                bail!("--sign-options cannot be combined with --extension\n{SIGN_UNINSTALLER_USAGE}");
            }
            WindowsSignOptions::File(path)
        }
        (None, Some(content_type)) => {
            let extensions = raw_extensions
                .iter()
                .map(|raw| ClientOptions::parse_extension(raw))
                .collect::<Result<Vec<_>>>()?;
            WindowsSignOptions::Inline(ClientOptions { content_type, extensions })
        }
        (Some(_), Some(_)) => bail!("--sign-options and --content-type are mutually exclusive\n{SIGN_UNINSTALLER_USAGE}"),
        (None, None) => bail!("--sign-options or --content-type is required\n{SIGN_UNINSTALLER_USAGE}"),
    };

    codesign::sign_uninstaller(&SignUninstallerRequest {
        target: &target,
        copy_out: &copy_out,
        work_dir: &work_dir,
        client: &sign_client,
        options: sign_options,
        credentials: sign_credentials.as_deref(),
    })
}

fn run_cross_platform_zip(arguments: Vec<OsString>) -> Result<()> {
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{CROSS_PLATFORM_ZIP_USAGE}");
        return Ok(());
    }
    let raw_platforms = options
        .take_all("--platform")
        .map_err(|error| anyhow!("{error:#}\n{CROSS_PLATFORM_ZIP_USAGE}"))?;
    if raw_platforms.is_empty() {
        bail!("--platform is required\n{CROSS_PLATFORM_ZIP_USAGE}");
    }
    let mut platforms = Vec::with_capacity(raw_platforms.len());
    for raw in raw_platforms {
        let mut parts = raw.splitn(3, '|');
        let (Some(token), Some(layout), Some(product_info)) = (parts.next(), parts.next(), parts.next()) else {
            bail!("--platform must be <platform>|<resolved-layout>|<product-info>, got '{raw}'\n{CROSS_PLATFORM_ZIP_USAGE}");
        };
        if layout.is_empty() || product_info.is_empty() {
            bail!("--platform paths must not be empty, got '{raw}'\n{CROSS_PLATFORM_ZIP_USAGE}");
        }
        platforms.push(PlatformInput {
            platform: PlatformKey::parse(token)?,
            resolved_layout: PathBuf::from(layout),
            product_info_without_runtime: PathBuf::from(product_info),
        });
    }
    let launch_model = required(&mut options, "--launch-model", CROSS_PLATFORM_ZIP_USAGE)?;
    let dependencies: Vec<PathBuf> = options
        .take_all("--dependencies")
        .map_err(|error| anyhow!("{error:#}\n{CROSS_PLATFORM_ZIP_USAGE}"))?
        .into_iter()
        .map(PathBuf::from)
        .collect();
    let mtime: u64 = options
        .require("--mtime")
        .map_err(|error| anyhow!("{error:#}\n{CROSS_PLATFORM_ZIP_USAGE}"))?
        .parse()
        .context("--mtime must be an integer")?;
    let compression_level: u32 = match options.take("--compression-level")? {
        Some(value) => value.parse().context("--compression-level must be an integer 0..=9")?,
        None => 6,
    };
    let out = required(&mut options, "--out", CROSS_PLATFORM_ZIP_USAGE)?;
    finish(options, CROSS_PLATFORM_ZIP_USAGE)?;

    write_cross_platform_zip(&CrossPlatformZipOptions {
        platforms: &platforms,
        launch_model: &launch_model,
        dependencies: &dependencies,
        mtime,
        compression_level,
        out: &out,
    })
}

fn optional_non_empty_string(options: &mut cli::Options, name: &str, usage: &str) -> Result<Option<String>> {
    match options.take(name).map_err(|error| anyhow!("{error:#}\n{usage}"))? {
        None => Ok(None),
        Some(value) if value.is_empty() => bail!("{name} must not be empty\n{usage}"),
        Some(value) => Ok(Some(value)),
    }
}

fn optional_non_empty_path(options: &mut cli::Options, name: &str, usage: &str) -> Result<Option<PathBuf>> {
    Ok(optional_non_empty_string(options, name, usage)?.map(PathBuf::from))
}

fn required(options: &mut cli::Options, name: &str, usage: &str) -> Result<PathBuf> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    if value.is_empty() {
        bail!("{name} must not be empty\n{usage}");
    }
    Ok(PathBuf::from(value))
}

fn finish(mut options: cli::Options, usage: &str) -> Result<()> {
    let positional = options.positionals();
    options.finish().map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    if !positional.is_empty() {
        bail!("{usage}");
    }
    Ok(())
}

fn read_build_number(path: &Path) -> Result<String> {
    let text = fs::read_to_string(path).with_context(|| format!("cannot read the build number of {}", path.display()))?;
    let trimmed = text.trim();
    if trimmed.is_empty() {
        bail!("the build number file {} is empty", path.display());
    }
    Ok(trimmed.to_owned())
}

fn archive_root(root_directory: &str, build_number_file: &Path) -> Result<String> {
    Ok(root_directory.replace(BUILD_NUMBER_PLACEHOLDER, &read_build_number(build_number_file)?))
}

#[cfg(test)]
mod tests;
