// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes the offline help plugin zip `<Product>Help.zip`.

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use helpplugin::{HelpPlugin, write_help_plugin, write_help_plugin_to_dir};

const USAGE: &str = "usage: help-plugin --application-info=<file> --build-number=<file> --main-jar=<file> [--lib-jar=<file>]...
    --topics=<dir> [--images=<dir>] --search=<dir> [--zh-cn-topics=<dir> --zh-cn-search=<dir>]
    [--expected-directory=<name>] (--out=<file> | --out-dir=<dir>)";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut options = cli::parse(args)?;
    if options.flag("--help")? {
        println!("{USAGE}");
        return Ok(());
    }
    let application_info = required(&mut options, "--application-info")?;
    let build_number_file = required(&mut options, "--build-number")?;
    let main_jar = required(&mut options, "--main-jar")?;
    let lib_jars: Vec<PathBuf> = options.take_all("--lib-jar")?.into_iter().map(PathBuf::from).collect();
    let topics = required(&mut options, "--topics")?;
    let images = value(&mut options, "--images")?.map(PathBuf::from);
    let search = required(&mut options, "--search")?;
    let zh_cn_topics = value(&mut options, "--zh-cn-topics")?.map(PathBuf::from);
    let zh_cn_search = value(&mut options, "--zh-cn-search")?.map(PathBuf::from);
    let expected_directory = value(&mut options, "--expected-directory")?;
    let out = value(&mut options, "--out")?.map(PathBuf::from);
    let out_dir = value(&mut options, "--out-dir")?.map(PathBuf::from);
    finish(options)?;
    let build_number = read_build_number(&build_number_file)?;
    match (out, out_dir) {
        (Some(out), None) => write_help_plugin(&HelpPlugin {
            application_info: &application_info,
            build_number: &build_number,
            expected_directory: expected_directory.as_deref(),
            main_jar: &main_jar,
            lib_jars: &lib_jars,
            topics: &topics,
            images: images.as_deref(),
            search: &search,
            zh_cn_topics: zh_cn_topics.as_deref(),
            zh_cn_search: zh_cn_search.as_deref(),
            out: &out,
        }),
        (None, Some(out_dir)) => write_help_plugin_to_dir(
            &HelpPlugin {
                application_info: &application_info,
                build_number: &build_number,
                expected_directory: expected_directory.as_deref(),
                main_jar: &main_jar,
                lib_jars: &lib_jars,
                topics: &topics,
                images: images.as_deref(),
                search: &search,
                zh_cn_topics: zh_cn_topics.as_deref(),
                zh_cn_search: zh_cn_search.as_deref(),
                out: &out_dir,
            },
            &out_dir,
        )
        .map(|_| ()),
        (Some(_), Some(_)) => bail!("--out and --out-dir are mutually exclusive\n{USAGE}"),
        (None, None) => bail!("--out or --out-dir is required\n{USAGE}"),
    }
}

fn value(options: &mut cli::Options, name: &str) -> Result<Option<String>> {
    match options.take(name)? {
        Some(value) if value.is_empty() => bail!("{name} must not be empty"),
        value => Ok(value),
    }
}

fn required(options: &mut cli::Options, name: &str) -> Result<PathBuf> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    Ok(PathBuf::from(value))
}

fn finish(mut options: cli::Options) -> Result<()> {
    let positional = options.positionals();
    options.finish().map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    if !positional.is_empty() {
        bail!("{USAGE}");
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

#[cfg(test)]
mod tests;
