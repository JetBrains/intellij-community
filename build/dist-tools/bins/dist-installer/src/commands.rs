// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The command line of the installer checks.

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, anyhow, bail};
use nativesign::overlay::Input as OverlayInput;
use nativesign::signing::KindFilter;
use serde::Serialize;

use crate::primitives::{BuildNumberSource, HelpPluginRequest, ProductSource, SignNativeJarRequest, SignNativeJarTarget};
use crate::{class_files, junk_files, native_signatures, primitives, searchable_options};

const USAGE: &str = "usage: dist-installer <command> [options]

  junk-files --dir=<dir> [--out=<file>] [--format=text|json]
                                                  check an installer home for junk files
  native-signatures --dir=<dir> [--out=<file>] [--format=text|json]
                                                  check the native files in the jars of an installer home for signatures
  check-class-files --dir=<dir> --rules=<file>... [--out=<file>] [--format=text|json]
                                                  check class files against version and path rules
  plugin-repository-xml --spec=<file> --dir=<dir> [--format=text|json]
                                                  write plugins.xml and bundle descriptors from a JSON specification
  blockmap --file=<zip>... [--format=text|json]
                                                  write <zip>.blockmap.zip and <zip>.hash.json beside each zip
  help-plugin (--application-info=<file> | --product-name=<name>)
              (--build-number=<value> | --build-number-file=<file>) [--plugin-version=<version>]
              --main-jar=<file> [--lib-jar=<file>]... --topics=<dir> [--images=<dir>] --search=<dir>
              [--zh-cn-topics=<dir> --zh-cn-search=<dir>] [--expected-directory=<name>] --out=<file>
              [--format=text|json]
                                                  write an offline help plugin zip
  keymap-plugins --keymaps=<dir> --build-number=<value> --out=<dir> [--format=text|json]
                                                  write the six keymap plugin zips into --out
  sign-native-jar (--library=<jar> | --candidates=<zip>) (--overlay=<zip> | --out=<jar>)
                  --sign-client=<exe> --sign-options=<file> --sign-credentials=<file>
                  [--kinds=all|mac|windows] [--allow-unsigned] [--signed-files=<list>] [--format=text|json]
                                                  sign unsigned native entries of a jar into an overlay or signed jar
  searchable-options --options=<dir> --layout=<file> --application-info-module=<module>
                     (--home=<dir> | --home-spec=<file>) [--base=<dir>]... --out=<dir> [--format=text|json]
                                                  inject searchable options into distribution jars";

const JUNK_FILES_USAGE: &str = "usage: dist-installer junk-files --dir=<dir> [--out=<file>] [--format=text|json]

Fails when a path below a directory has the name __MACOSX or .DS_Store, in any case. It names each such path. When
--out is given, it writes the empty output file after the check passes.

  --dir=<dir>           the directory to check, such as an installer home
  --out=<file>          optional: the empty file that the check writes when it passes
  --format=text|json    optional: output format, default text";

const NATIVE_SIGNATURES_USAGE: &str = "usage: dist-installer native-signatures --dir=<dir> [--out=<file>] [--format=text|json]

Fails when an entry of a jar below a directory is a macOS or a Windows binary without a signature. It names each such
entry. When --out is given, it writes the empty output file after the check passes.

  --dir=<dir>           the directory to check, such as an installer home
  --out=<file>          optional: the empty file that the check writes when it passes
  --format=text|json    optional: output format, default text";

const CHECK_CLASS_FILES_USAGE: &str =
    "usage: dist-installer check-class-files --dir=<dir> --rules=<file>... [--out=<file>] [--format=text|json]

Checks class files in a directory, its jars, and nested jars against rule files. It names each problem and unmatched
version rule. When --out is given, it writes an empty output file after all checks pass.

  --dir=<dir>           the home of a distribution export, which the paths of the rules are relative to
  --rules=<file>        repeatable: a rule file of community/build/class-file-rules/ or build/class-file-rules/, read in order
  --out=<file>          optional: the empty file that the check writes when it passes
  --format=text|json    optional: output format, default text";

const PLUGIN_REPOSITORY_XML_USAGE: &str = "usage: dist-installer plugin-repository-xml --spec=<file> --dir=<dir> [--format=text|json]

Writes plugins.xml and optional bundle descriptors into --dir from a JSON specification file.

  --spec=<file>         JSON specification with buildNumber, plugins, and optional bundles
  --dir=<dir>           target repository directory where plugins.xml and bundles/*.json are written
  --format=text|json    optional: output format, default text";

const BLOCKMAP_USAGE: &str = "usage: dist-installer blockmap --file=<zip>... [--format=text|json]

Writes <zip>.blockmap.zip and <zip>.hash.json beside each plugin zip.

  --file=<zip>          repeatable: plugin zip file to index
  --format=text|json    optional: output format, default text";

const HELP_PLUGIN_USAGE: &str = "usage: dist-installer help-plugin (--application-info=<file> | --product-name=<name>)
    (--build-number=<value> | --build-number-file=<file>) [--plugin-version=<version>]
    --main-jar=<file> [--lib-jar=<file>]... --topics=<dir> [--images=<dir>] --search=<dir>
    [--zh-cn-topics=<dir> --zh-cn-search=<dir>] [--expected-directory=<name>] --out=<file>
    [--format=text|json]

Writes the offline help plugin zip <ProductWithoutSpaces>Help.zip.

  --application-info=<file>   ApplicationInfo.xml (mutually exclusive with --product-name)
  --product-name=<name>       full product name (mutually exclusive with --application-info)
  --build-number=<value>      product build number (mutually exclusive with --build-number-file)
  --build-number-file=<file>  file containing the product build number
  --plugin-version=<version>  optional: explicit plugin version
  --main-jar=<file>           compiled jar or classes directory of intellij.builtInHelp
  --lib-jar=<file>            repeatable: runtime library jar of intellij.builtInHelp
  --topics=<dir>              topics/ directory
  --images=<dir>              optional: images/ directory
  --search=<dir>              search/ directory
  --zh-cn-topics=<dir>        optional: zh-cn/topics/ directory (requires --zh-cn-search)
  --zh-cn-search=<dir>        optional: zh-cn/search/ directory (requires --zh-cn-topics)
  --expected-directory=<name> optional: expected top-level plugin directory name
  --out=<file>                output zip path
  --format=text|json          optional: output format, default text";

const KEYMAP_PLUGINS_USAGE: &str =
    "usage: dist-installer keymap-plugins --keymaps=<dir> --build-number=<value> --out=<dir> [--format=text|json]

Writes the six keymap plugin zips into --out from the <keymap>.xml files in --keymaps.

  --keymaps=<dir>        directory containing <keymap>.xml files
  --build-number=<value> product build number (part before the last dot becomes since-build)
  --out=<dir>            target directory where keymap plugin zips are written
  --format=text|json     optional: output format, default text";

const SIGN_NATIVE_JAR_USAGE: &str =
    "usage: dist-installer sign-native-jar (--library=<jar> | --candidates=<zip>) (--overlay=<zip> | --out=<jar>)
    --sign-client=<exe> --sign-options=<file> --sign-credentials=<file>
    [--kinds=all|mac|windows] [--allow-unsigned] [--signed-files=<list>] [--format=text|json]

Signs unsigned native entries of a jar or candidate zip and writes an overlay zip or a signed jar.

  --library=<jar>             library jar whose native entries are signed (mutually exclusive with --candidates)
  --candidates=<zip>          candidate zip whose entries are signed (requires --overlay)
  --overlay=<zip>             output overlay zip holding only signed entries (mutually exclusive with --out)
  --out=<jar>                 output jar holding all entries with signed natives replaced (requires --library)
  --sign-client=<exe>         path to the JetBrains signing client executable
  --sign-options=<file>       key=value signing options file
  --sign-credentials=<file>   signing credentials file
  --kinds=all|mac|windows     optional: native binary kinds to sign, default all
  --allow-unsigned            optional: skip signature verification of signed outputs (development mode only)
  --signed-files=<list>       optional: output text file listing signed entry names
  --format=text|json          optional: output format, default text";

const SEARCHABLE_OPTIONS_USAGE: &str = "usage: dist-installer searchable-options --options=<dir> --layout=<file>
    --application-info-module=<module> (--home=<dir> | --home-spec=<file>) [--base=<dir>]... --out=<dir>
    [--format=text|json]

Writes the jars of an IDE distribution that receive searchable options into --out, preserving any --base trees.

  --options=<dir>                     output directory of traverseUI containing content.json
  --layout=<file>                     runtime module repository layout JSON
  --application-info-module=<module>  core plugin module whose jar receives com.intellij options
  --home=<dir>                        composed IDE home directory (mutually exclusive with --home-spec)
  --home-spec=<file>                  JSON spec referencing local-layout.json and runfiles (mutually exclusive with --home)
  --base=<dir>                        optional repeatable replacement tree copied into --out before injection
  --out=<dir>                         output replacement tree directory
  --format=text|json                  optional: output format, default text";

/// The exit outcome of one command run.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Outcome {
    Passed,
    Failed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum OutputFormat {
    Text,
    Json,
}

#[derive(Debug, Serialize)]
struct Report<'a> {
    ok: bool,
    command: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
    problems: Vec<String>,
}

#[derive(Debug, Serialize)]
struct SuccessReport<'a, T> {
    ok: bool,
    command: &'a str,
    #[serde(flatten)]
    payload: T,
}

pub(crate) fn run(args: impl IntoIterator<Item = OsString>, output: &mut dyn Write) -> Result<Outcome> {
    let mut args = args.into_iter();
    let Some(command) = args.next() else {
        bail!("{USAGE}");
    };
    let command = command.to_string_lossy();
    if command == "--help" {
        writeln!(output, "{USAGE}")?;
        return Ok(Outcome::Passed);
    }
    run_command_with_output(&command, args.collect(), output)
}

#[cfg(test)]
pub(crate) fn run_command(command: &str, arguments: Vec<OsString>) -> Result<()> {
    match run_command_with_output(command, arguments, &mut std::io::stdout())? {
        Outcome::Passed => Ok(()),
        Outcome::Failed => bail!("{command} failed"),
    }
}

pub(crate) fn run_command_with_output(command: &str, arguments: Vec<OsString>, output: &mut dyn Write) -> Result<Outcome> {
    let json_errors = requested_json_format(&arguments);
    match dispatch_command(command, arguments, output) {
        Ok(outcome) => Ok(outcome),
        Err(error) if json_errors => {
            write_report(
                output,
                &Report {
                    ok: false,
                    command,
                    error: Some(format!("{error:#}")),
                    problems: Vec::new(),
                },
            )?;
            Ok(Outcome::Failed)
        }
        Err(error) => Err(error),
    }
}

fn requested_json_format(arguments: &[OsString]) -> bool {
    let mut found_json = false;
    for arg in arguments {
        if let Some(value) = arg.to_str().and_then(|text| text.strip_prefix("--format=")) {
            if value == "json" {
                found_json = true;
            } else {
                return false;
            }
        }
    }
    found_json
}

fn dispatch_command(command: &str, arguments: Vec<OsString>, output: &mut dyn Write) -> Result<Outcome> {
    match command {
        "junk-files" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{JUNK_FILES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let dir = required(&mut options, "--dir", JUNK_FILES_USAGE)?;
            let out = optional_path(&mut options, "--out", JUNK_FILES_USAGE)?;
            let format = output_format(&mut options, JUNK_FILES_USAGE)?;
            finish(options, JUNK_FILES_USAGE)?;
            finish_check(
                "junk-files",
                format,
                out.as_deref(),
                junk_files::check(&dir),
                |error| {
                    error
                        .downcast_ref::<junk_files::Problems>()
                        .map_or_default(|problems| problems.paths().to_vec())
                },
                output,
            )
        }
        "native-signatures" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{NATIVE_SIGNATURES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let dir = required(&mut options, "--dir", NATIVE_SIGNATURES_USAGE)?;
            let out = optional_path(&mut options, "--out", NATIVE_SIGNATURES_USAGE)?;
            let format = output_format(&mut options, NATIVE_SIGNATURES_USAGE)?;
            finish(options, NATIVE_SIGNATURES_USAGE)?;
            finish_check(
                "native-signatures",
                format,
                out.as_deref(),
                native_signatures::check(&dir),
                |error| {
                    error
                        .downcast_ref::<native_signatures::Problems>()
                        .map_or_default(|problems| problems.entries().to_vec())
                },
                output,
            )
        }
        "check-class-files" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{CHECK_CLASS_FILES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let dir = required(&mut options, "--dir", CHECK_CLASS_FILES_USAGE)?;
            let rules: Vec<PathBuf> = options.take_all("--rules")?.into_iter().map(PathBuf::from).collect();
            let out = optional_path(&mut options, "--out", CHECK_CLASS_FILES_USAGE)?;
            let format = output_format(&mut options, CHECK_CLASS_FILES_USAGE)?;
            finish(options, CHECK_CLASS_FILES_USAGE)?;
            if rules.is_empty() {
                bail!("--rules is required\n{CHECK_CLASS_FILES_USAGE}");
            }
            let result = class_files::read_rules(&rules).and_then(|rules| class_files::check(&rules, &dir));
            finish_check(
                "check-class-files",
                format,
                out.as_deref(),
                result,
                |error| {
                    error
                        .downcast_ref::<class_files::Problems>()
                        .map_or_default(|problems| problems.lines().to_vec())
                },
                output,
            )
        }
        "plugin-repository-xml" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{PLUGIN_REPOSITORY_XML_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let spec = required(&mut options, "--spec", PLUGIN_REPOSITORY_XML_USAGE)?;
            let dir = required(&mut options, "--dir", PLUGIN_REPOSITORY_XML_USAGE)?;
            let format = output_format(&mut options, PLUGIN_REPOSITORY_XML_USAGE)?;
            finish(options, PLUGIN_REPOSITORY_XML_USAGE)?;
            finish_primitive(
                "plugin-repository-xml",
                format,
                primitives::plugin_repository_xml(&spec, &dir),
                output,
            )
        }
        "blockmap" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{BLOCKMAP_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let files: Vec<PathBuf> = options.take_all("--file")?.into_iter().map(PathBuf::from).collect();
            let format = output_format(&mut options, BLOCKMAP_USAGE)?;
            finish(options, BLOCKMAP_USAGE)?;
            if files.is_empty() {
                bail!("--file is required\n{BLOCKMAP_USAGE}");
            }
            if files.iter().any(|file| file.as_os_str().is_empty()) {
                bail!("--file must not be empty\n{BLOCKMAP_USAGE}");
            }
            finish_primitive("blockmap", format, primitives::write_blockmaps(&files), output)
        }
        "help-plugin" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{HELP_PLUGIN_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let application_info = optional_path(&mut options, "--application-info", HELP_PLUGIN_USAGE)?;
            let product_name = optional_string(&mut options, "--product-name", HELP_PLUGIN_USAGE)?;
            let build_number = optional_string(&mut options, "--build-number", HELP_PLUGIN_USAGE)?;
            let build_number_file = optional_path(&mut options, "--build-number-file", HELP_PLUGIN_USAGE)?;
            let plugin_version = optional_string(&mut options, "--plugin-version", HELP_PLUGIN_USAGE)?;
            let main_jar = required(&mut options, "--main-jar", HELP_PLUGIN_USAGE)?;
            let lib_jars: Vec<PathBuf> = options.take_all("--lib-jar")?.into_iter().map(PathBuf::from).collect();
            let topics = required(&mut options, "--topics", HELP_PLUGIN_USAGE)?;
            let images = optional_path(&mut options, "--images", HELP_PLUGIN_USAGE)?;
            let search = required(&mut options, "--search", HELP_PLUGIN_USAGE)?;
            let zh_cn_topics = optional_path(&mut options, "--zh-cn-topics", HELP_PLUGIN_USAGE)?;
            let zh_cn_search = optional_path(&mut options, "--zh-cn-search", HELP_PLUGIN_USAGE)?;
            let expected_directory = optional_string(&mut options, "--expected-directory", HELP_PLUGIN_USAGE)?;
            let out = required(&mut options, "--out", HELP_PLUGIN_USAGE)?;
            let format = output_format(&mut options, HELP_PLUGIN_USAGE)?;
            finish(options, HELP_PLUGIN_USAGE)?;

            let product = match (application_info, product_name) {
                (Some(path), None) => ProductSource::ApplicationInfo(path),
                (None, Some(name)) => ProductSource::ProductName(name),
                (Some(_), Some(_)) => bail!("--application-info and --product-name are mutually exclusive\n{HELP_PLUGIN_USAGE}"),
                (None, None) => bail!("--application-info or --product-name is required\n{HELP_PLUGIN_USAGE}"),
            };
            let build_number = match (build_number, build_number_file) {
                (Some(value), None) => BuildNumberSource::Value(value),
                (None, Some(path)) => BuildNumberSource::File(path),
                (Some(_), Some(_)) => bail!("--build-number and --build-number-file are mutually exclusive\n{HELP_PLUGIN_USAGE}"),
                (None, None) => bail!("--build-number or --build-number-file is required\n{HELP_PLUGIN_USAGE}"),
            };
            let request = HelpPluginRequest {
                product,
                build_number,
                plugin_version,
                expected_directory,
                main_jar,
                lib_jars,
                topics,
                images,
                search,
                zh_cn_topics,
                zh_cn_search,
                out,
            };
            finish_primitive("help-plugin", format, primitives::help_plugin(&request), output)
        }
        "keymap-plugins" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{KEYMAP_PLUGINS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let keymaps = required(&mut options, "--keymaps", KEYMAP_PLUGINS_USAGE)?;
            let build_number = required_string(&mut options, "--build-number", KEYMAP_PLUGINS_USAGE)?;
            let out = required(&mut options, "--out", KEYMAP_PLUGINS_USAGE)?;
            let format = output_format(&mut options, KEYMAP_PLUGINS_USAGE)?;
            finish(options, KEYMAP_PLUGINS_USAGE)?;
            finish_primitive(
                "keymap-plugins",
                format,
                primitives::write_keymap_plugins(&keymaps, &build_number, &out),
                output,
            )
        }
        "sign-native-jar" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{SIGN_NATIVE_JAR_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let library = optional_path(&mut options, "--library", SIGN_NATIVE_JAR_USAGE)?;
            let candidates = optional_path(&mut options, "--candidates", SIGN_NATIVE_JAR_USAGE)?;
            let overlay = optional_path(&mut options, "--overlay", SIGN_NATIVE_JAR_USAGE)?;
            let out = optional_path(&mut options, "--out", SIGN_NATIVE_JAR_USAGE)?;
            let client = required(&mut options, "--sign-client", SIGN_NATIVE_JAR_USAGE)?;
            let sign_options = required(&mut options, "--sign-options", SIGN_NATIVE_JAR_USAGE)?;
            let credentials = required(&mut options, "--sign-credentials", SIGN_NATIVE_JAR_USAGE)?;
            let signed_files = optional_path(&mut options, "--signed-files", SIGN_NATIVE_JAR_USAGE)?;
            let kinds = kind_filter(&mut options, SIGN_NATIVE_JAR_USAGE)?;
            let allow_unsigned = options.flag("--allow-unsigned")?;
            let format = output_format(&mut options, SIGN_NATIVE_JAR_USAGE)?;
            finish(options, SIGN_NATIVE_JAR_USAGE)?;

            let target = match (library, candidates, overlay, out) {
                (Some(library), None, Some(overlay), None) => SignNativeJarTarget::Overlay {
                    input: OverlayInput::Library(library),
                    overlay,
                },
                (None, Some(candidates), Some(overlay), None) => SignNativeJarTarget::Overlay {
                    input: OverlayInput::Candidates(candidates),
                    overlay,
                },
                (Some(library), None, None, Some(out)) => SignNativeJarTarget::SignedJar { library, out },
                (None, Some(_), None, Some(_)) => {
                    bail!("--candidates requires --overlay and cannot be combined with --out\n{SIGN_NATIVE_JAR_USAGE}")
                }
                (Some(_), Some(_), _, _) => {
                    bail!("--library and --candidates are mutually exclusive\n{SIGN_NATIVE_JAR_USAGE}")
                }
                (None, None, _, _) => bail!("--library or --candidates is required\n{SIGN_NATIVE_JAR_USAGE}"),
                (_, _, Some(_), Some(_)) => bail!("--overlay and --out are mutually exclusive\n{SIGN_NATIVE_JAR_USAGE}"),
                (_, _, None, None) => bail!("--overlay or --out is required\n{SIGN_NATIVE_JAR_USAGE}"),
            };
            let request = SignNativeJarRequest {
                target,
                client,
                options: sign_options,
                credentials,
                signed_files,
                kinds,
                verify_signed: !allow_unsigned,
            };
            finish_primitive("sign-native-jar", format, primitives::sign_native_jar(&request), output)
        }
        "searchable-options" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{SEARCHABLE_OPTIONS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let options_dir = required(&mut options, "--options", SEARCHABLE_OPTIONS_USAGE)?;
            let layout = required(&mut options, "--layout", SEARCHABLE_OPTIONS_USAGE)?;
            let application_info_module = required_string(&mut options, "--application-info-module", SEARCHABLE_OPTIONS_USAGE)?;
            let home_dir = optional_path(&mut options, "--home", SEARCHABLE_OPTIONS_USAGE)?;
            let home_spec = optional_path(&mut options, "--home-spec", SEARCHABLE_OPTIONS_USAGE)?;
            let bases: Vec<PathBuf> = options
                .take_all("--base")
                .map_err(|error| anyhow!("{error:#}\n{SEARCHABLE_OPTIONS_USAGE}"))?
                .into_iter()
                .map(PathBuf::from)
                .collect();
            let out = required(&mut options, "--out", SEARCHABLE_OPTIONS_USAGE)?;
            let format = output_format(&mut options, SEARCHABLE_OPTIONS_USAGE)?;
            finish(options, SEARCHABLE_OPTIONS_USAGE)?;

            let home = match (home_dir, home_spec) {
                (Some(dir), None) => searchable_options::HomeInput::Directory(dir),
                (None, Some(spec)) => searchable_options::HomeInput::Spec(spec),
                (Some(_), Some(_)) => bail!("--home and --home-spec are mutually exclusive\n{SEARCHABLE_OPTIONS_USAGE}"),
                (None, None) => bail!("--home or --home-spec is required\n{SEARCHABLE_OPTIONS_USAGE}"),
            };
            let request = searchable_options::Request {
                options: options_dir,
                layout,
                application_info_module,
                home,
                bases,
                out,
            };
            finish_primitive("searchable-options", format, searchable_options::run(&request), output)
        }
        _ => bail!("unknown command '{command}'\n{USAGE}"),
    }
}

fn finish_check(
    command: &str,
    format: OutputFormat,
    out: Option<&Path>,
    result: Result<()>,
    problems: fn(&anyhow::Error) -> Vec<String>,
    output: &mut dyn Write,
) -> Result<Outcome> {
    match format {
        OutputFormat::Text => {
            result?;
            write_out(out)?;
            Ok(Outcome::Passed)
        }
        OutputFormat::Json => match result {
            Ok(()) => {
                write_out(out)?;
                write_report(
                    output,
                    &Report {
                        ok: true,
                        command,
                        error: None,
                        problems: Vec::new(),
                    },
                )?;
                Ok(Outcome::Passed)
            }
            Err(error) => {
                write_report(
                    output,
                    &Report {
                        ok: false,
                        command,
                        error: Some(format!("{error:#}")),
                        problems: problems(&error),
                    },
                )?;
                Ok(Outcome::Failed)
            }
        },
    }
}

fn write_out(out: Option<&Path>) -> Result<()> {
    if let Some(path) = out {
        fs::write(path, "").with_context(|| format!("cannot write {}", path.display()))?;
    }
    Ok(())
}

fn write_report<T: Serialize>(output: &mut dyn Write, report: &T) -> Result<()> {
    serde_json::to_writer(&mut *output, report).context("cannot encode JSON report")?;
    writeln!(output).context("cannot write JSON report")?;
    Ok(())
}

fn finish_primitive<T: Serialize>(command: &str, format: OutputFormat, result: Result<T>, output: &mut dyn Write) -> Result<Outcome> {
    match format {
        OutputFormat::Text => {
            result?;
            Ok(Outcome::Passed)
        }
        OutputFormat::Json => match result {
            Ok(payload) => {
                write_report(
                    output,
                    &SuccessReport {
                        ok: true,
                        command,
                        payload,
                    },
                )?;
                Ok(Outcome::Passed)
            }
            Err(error) => {
                write_report(
                    output,
                    &Report {
                        ok: false,
                        command,
                        error: Some(format!("{error:#}")),
                        problems: Vec::new(),
                    },
                )?;
                Ok(Outcome::Failed)
            }
        },
    }
}

fn required(options: &mut cli::Options, name: &str, usage: &str) -> Result<PathBuf> {
    Ok(PathBuf::from(required_string(options, name, usage)?))
}

fn required_string(options: &mut cli::Options, name: &str, usage: &str) -> Result<String> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    if value.is_empty() {
        bail!("{name} must not be empty\n{usage}");
    }
    Ok(value)
}

fn optional_string(options: &mut cli::Options, name: &str, usage: &str) -> Result<Option<String>> {
    match options.take(name).map_err(|error| anyhow!("{error:#}\n{usage}"))? {
        None => Ok(None),
        Some(value) if value.is_empty() => bail!("{name} must not be empty\n{usage}"),
        Some(value) => Ok(Some(value)),
    }
}

fn optional_path(options: &mut cli::Options, name: &str, usage: &str) -> Result<Option<PathBuf>> {
    match options.take(name).map_err(|error| anyhow!("{error:#}\n{usage}"))? {
        None => Ok(None),
        Some(value) if value.is_empty() => bail!("{name} must not be empty\n{usage}"),
        Some(value) => Ok(Some(PathBuf::from(value))),
    }
}

fn kind_filter(options: &mut cli::Options, usage: &str) -> Result<KindFilter> {
    match options.take("--kinds").map_err(|error| anyhow!("{error:#}\n{usage}"))?.as_deref() {
        None | Some("all") => Ok(KindFilter::All),
        Some("mac") => Ok(KindFilter::Mac),
        Some("windows") => Ok(KindFilter::Windows),
        Some(other) => bail!("unsupported --kinds value {other:?}; expected \"all\", \"mac\", or \"windows\"\n{usage}"),
    }
}

fn output_format(options: &mut cli::Options, usage: &str) -> Result<OutputFormat> {
    match options.take("--format").map_err(|error| anyhow!("{error:#}\n{usage}"))?.as_deref() {
        None | Some("text") => Ok(OutputFormat::Text),
        Some("json") => Ok(OutputFormat::Json),
        Some(other) => bail!("unsupported --format value {other:?}; expected \"text\" or \"json\"\n{usage}"),
    }
}

fn finish(options: cli::Options, usage: &str) -> Result<()> {
    options.finish().map_err(|error| anyhow!("{error:#}\n{usage}"))
}
