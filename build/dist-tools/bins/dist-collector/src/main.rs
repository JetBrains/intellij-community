//! `dist-collector` writes the manifest of one distribution component. The manifest names each file where
//! Bazel already put it. The collector copies nothing, and it reads a payload only to hash a file without metadata.
//!
//! Three modes exist. `intellij_packed_jars_component` (`intellij_dist.bzl`) uses `--jars-file` with
//! `--metadata-catalogue` and `--files-file`. `_dev_plugin` and `dev_plugin_component` use `--plugin-component`. The
//! component of an `ij_plugin` target adds `--runtime-layout-part`, because only the layout file knows its jars.
//!
//! [`inventory`] builds the manifest of each mode. [`plugin_classpath`] gives and checks the classpath record of a plugin
//! component.

mod collect;
mod inventory;
mod plugin_classpath;
mod plugin_component;

use std::ffi::OsString;
use std::io::Write;
use std::path::Path;
use std::process::ExitCode;

use anyhow::{Context, bail};

use crate::inventory::{ManifestHeader, SourcedFile};
use crate::plugin_component::{Outputs, PluginComponentSpec};

/// The mode of a run.
#[derive(Debug)]
enum Mode {
    Jars {
        jars_file: String,
        catalogue: String,
    },
    Files {
        files_file: String,
    },
    /// The checked plugin component spec, the path of the classpath record and of the runtime layout part.
    PluginComponent {
        spec: Box<PluginComponentSpec>,
        classpath: String,
        runtime_layout_part: Option<String>,
    },
}

impl Mode {
    /// The name of the root span.
    const fn job(&self) -> &'static str {
        match self {
            Self::Jars { .. } => "collect packed jars",
            Self::Files { .. } => "collect files",
            Self::PluginComponent { .. } => "collect plugin component metadata",
        }
    }
}

#[derive(Debug)]
struct Options {
    manifest: String,
    kind: String,
    /// Empty for a platform-neutral component, with `arch`.
    os: String,
    arch: String,
    mode: Mode,
    trace_file: Option<String>,
    /// The IDE main class that the manifest declares.
    main_class: Option<String>,
}

impl Options {
    fn header(&self) -> ManifestHeader {
        ManifestHeader {
            kind: self.kind.clone(),
            os: self.os.clone(),
            arch: self.arch.clone(),
            main_class: self.main_class.clone(),
            plugin_component: matches!(self.mode, Mode::PluginComponent { .. }),
        }
    }
}

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 0, or 1 for any error. A run that succeeds writes nothing. The `fileCount`
/// tag of the `inventory build component` span states the number of files.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let Some(options) = cli::ok_or_report(errors, parse_options(args)) else {
        return 1;
    };
    let job = options.mode.job();
    trace::run_traced(job, options.trace_file.as_deref().map(Path::new), 1, errors, |tracer, errors| {
        let root = tracer.span(job);
        root.tag("kind", options.kind.as_str());
        if matches!(options.mode, Mode::PluginComponent { .. }) {
            root.tag("byteCount", 0i64);
        }
        let result = collect(&options, &root);
        root.end_after(&result);
        cli::exit_code(errors, result, 1)
    })
}

/// Collects the files of the mode and writes the manifest. The plugin component mode also writes the classpath record.
fn collect(options: &Options, root: &trace::Span) -> anyhow::Result<()> {
    let (files, classpath) = match &options.mode {
        Mode::Jars { jars_file, catalogue } => {
            let span = root.child("collect platform jars");
            let result = collect::platform_jars(jars_file).and_then(|records| inventory::attach_metadata(&records, Path::new(catalogue)));
            (record_collection(&span, "jarCount", result)?, None)
        }
        Mode::Files { files_file } => {
            let span = root.child("collect explicit files");
            let result = collect::explicit_files(files_file, &options.os);
            (record_collection(&span, "fileCount", result)?, None)
        }
        Mode::PluginComponent {
            spec,
            classpath,
            runtime_layout_part,
        } => {
            let (files, record) = spec.collect(root)?;
            let mut extra = vec![(classpath.as_str(), record)];
            if let (Some(part), PluginComponentSpec::Packed(packed)) = (runtime_layout_part, spec.as_ref()) {
                extra.push((part.as_str(), packed.runtime_layout_part(&options.kind)?));
            }
            (files, Some(extra))
        }
    };
    write_manifest(options, &files, root)?;
    for (output, bytes) in classpath.into_iter().flatten() {
        let output = Path::new(output);
        if let Some(parent) = output.parent().filter(|parent| !parent.as_os_str().is_empty()) {
            std::fs::create_dir_all(parent).with_context(|| format!("create {}", parent.display()))?;
        }
        std::fs::write(output, bytes).with_context(|| format!("write {}", output.display()))?;
    }
    Ok(())
}

fn record_collection(
    span: &trace::Span,
    count_name: &'static str,
    result: anyhow::Result<Vec<SourcedFile>>,
) -> anyhow::Result<Vec<SourcedFile>> {
    match &result {
        Ok(files) => {
            span.tag(count_name, files.len());
            span.tag("byteCount", 0i64);
        }
        Err(error) => span.fail(&format_args!("{error:#}")),
    }
    result
}

fn write_manifest(options: &Options, files: &[SourcedFile], root: &trace::Span) -> anyhow::Result<()> {
    let span = root.child("inventory build component");
    match inventory::write_manifest(Path::new(&options.manifest), &options.header(), files) {
        Ok(stats) => {
            span.tag("fileCount", stats.file_count);
            span.tag("hashedFileCount", stats.hashed_file_count);
            span.tag("byteCount", stats.byte_count);
            Ok(())
        }
        Err(error) => {
            span.fail(&format_args!("{error:#}"));
            Err(error)
        }
    }
}

/// The value of an option. An empty value is an absent option.
fn value(options: &mut cli::Options, name: &str) -> anyhow::Result<Option<String>> {
    Ok(options.take(name)?.filter(|value| !value.is_empty()))
}

/// Parses the options and reads the plugin component spec. `run` calls this before the tracer starts, so an invalid
/// spec writes no span file.
fn parse_options(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Options> {
    let mut options = cli::parse(args)?;
    let manifest = options.require("--component-manifest")?;
    let kind = options.require("--kind")?;
    let os = value(&mut options, "--os")?;
    let arch = value(&mut options, "--arch")?;
    let platform_neutral = options.flag("--platform-neutral")?;
    let jars_file = value(&mut options, "--jars-file")?;
    let files_file = value(&mut options, "--files-file")?;
    let plugin_component = value(&mut options, "--plugin-component")?;
    let catalogue = value(&mut options, "--metadata-catalogue")?;
    let plugin_classpath = value(&mut options, "--plugin-classpath-part")?;
    let trace_file = value(&mut options, "--trace-file")?;
    let runtime_layout_part = value(&mut options, "--runtime-layout-part")?;
    let main_class = value(&mut options, "--main-class")?;
    options.finish()?;
    if plugin_component.is_some() != plugin_classpath.is_some() {
        bail!("--plugin-component and --plugin-classpath-part are required together");
    }
    let (os, arch) = if platform_neutral {
        if plugin_component.is_none() {
            bail!("--platform-neutral applies only to --plugin-component: no rule collects neutral jars or files");
        }
        if os.is_some() || arch.is_some() {
            bail!("--platform-neutral cannot be combined with --os or --arch");
        }
        (String::new(), String::new())
    } else {
        (target_os(os.as_deref())?, target_arch(arch.as_deref())?)
    };
    let mode = match (jars_file, files_file, plugin_component.zip(plugin_classpath)) {
        (Some(jars_file), None, None) => {
            let Some(catalogue) = catalogue else {
                bail!("packed jars require --metadata-catalogue; payload inventories belong to the packing action");
            };
            Mode::Jars { jars_file, catalogue }
        }
        (None, Some(files_file), None) => {
            if catalogue.is_some() {
                bail!("--files-file cannot use --metadata-catalogue: no rule passes metadata for explicit files");
            }
            Mode::Files { files_file }
        }
        (None, None, Some((spec, classpath))) => {
            if catalogue.is_some() {
                bail!("--plugin-component cannot use --metadata-catalogue");
            }
            if main_class.is_some() {
                bail!("--plugin-component cannot declare --main-class");
            }
            let outputs = Outputs {
                manifest: &manifest,
                classpath: &classpath,
                trace_file: trace_file.as_deref(),
                runtime_layout_part: runtime_layout_part.as_deref(),
            };
            let spec = Box::new(PluginComponentSpec::read(&spec, &outputs)?);
            Mode::PluginComponent {
                spec,
                classpath,
                runtime_layout_part,
            }
        }
        _ => bail!("exactly one of --jars-file, --files-file and --plugin-component is required"),
    };
    Ok(Options {
        manifest,
        kind,
        os,
        arch,
        mode,
        trace_file,
        main_class,
    })
}

/// The OS of the manifest. The rules pass the OS of a `HOST_PLATFORMS` entry, with `macos` for `darwin`.
fn target_os(value: Option<&str>) -> anyhow::Result<String> {
    let os = match value {
        None => match std::env::consts::OS {
            "macos" => "mac",
            "linux" => "linux",
            "windows" => "windows",
            host => bail!("unsupported host OS {host:?}, expected one of windows, macos, linux"),
        },
        Some("macos") => "mac",
        Some("linux") => "linux",
        Some("windows") => "windows",
        Some(other) => bail!("unknown --os value {other:?}, expected one of windows, macos, linux"),
    };
    Ok(os.to_owned())
}

/// The architecture of the manifest. The rules pass the architecture of a `HOST_PLATFORMS` entry.
fn target_arch(value: Option<&str>) -> anyhow::Result<String> {
    let arch = match value {
        None => match std::env::consts::ARCH {
            "x86_64" => "x64",
            "aarch64" => "aarch64",
            host => bail!("unsupported host architecture {host:?}, expected one of x64, aarch64"),
        },
        Some("x64") => "x64",
        Some("aarch64") => "aarch64",
        Some(other) => bail!("unknown --arch value {other:?}, expected one of x64, aarch64"),
    };
    Ok(arch.to_owned())
}

#[cfg(test)]
mod test_support;

#[cfg(test)]
mod tests;
