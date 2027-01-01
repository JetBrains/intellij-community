// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `archive-tree` extracts archive-tree assets into a directory artifact and writes its `filemeta` inventory.

mod archive;
mod deps_json;
mod extract;
mod gzip_resources;

use std::ffi::OsString;
use std::fs;
use std::io::{self, Write};
use std::path::PathBuf;
use std::process::ExitCode;

use anyhow::{Context as _, Result, bail};

const SERVICE_NAME: &str = "archive-tree";
const GZIP_RESOURCES_MODE: &str = "gzip-resources";
const FAILURE: u8 = 3;
const USAGE: &str = "usage: archive-tree --spec=<file> --output-dir=<dir> --metadata-file=<file> [--trace-file=<file>]";

struct Options {
    spec: PathBuf,
    output_dir: PathBuf,
    metadata_file: PathBuf,
    trace_file: Option<PathBuf>,
}

fn parse_options(arguments: impl IntoIterator<Item = OsString>) -> Result<Options> {
    let mut spec = None;
    let mut output_dir = None;
    let mut metadata_file = None;
    let mut trace_file = None;
    for argument in arguments {
        let Some(text) = argument.to_str() else {
            bail!("argument is not UTF-8");
        };
        let Some((flag, value)) = text.split_once('=') else {
            bail!("expected --option=value, got {text:?}");
        };
        if value.is_empty() {
            bail!("{flag} requires a value");
        }
        match flag {
            "--spec" => spec = Some(PathBuf::from(value)),
            "--output-dir" => output_dir = Some(PathBuf::from(value)),
            "--metadata-file" => metadata_file = Some(PathBuf::from(value)),
            "--trace-file" => trace_file = Some(PathBuf::from(value)),
            _ => bail!("unknown option {flag}"),
        }
    }
    Ok(Options {
        spec: spec.ok_or_else(|| anyhow::anyhow!("missing --spec"))?,
        output_dir: output_dir.ok_or_else(|| anyhow::anyhow!("missing --output-dir"))?,
        metadata_file: metadata_file.ok_or_else(|| anyhow::anyhow!("missing --metadata-file"))?,
        trace_file,
    })
}

fn main() -> ExitCode {
    let mut stderr = io::stderr().lock();
    let code = run(std::env::args_os().skip(1), &mut stderr);
    ExitCode::from(code)
}

fn run_gzip_resources(arguments: Vec<OsString>, stderr: &mut dyn Write) -> u8 {
    let parsed = (|| -> Result<(PathBuf, Vec<PathBuf>)> {
        let mut options = cli::parse(arguments)?;
        let output_dir = PathBuf::from(options.require("--output-dir")?);
        let archives: Vec<PathBuf> = options.positionals().into_iter().map(PathBuf::from).collect();
        options.finish()?;
        if archives.is_empty() {
            bail!("gzip-resources requires at least one archive");
        }
        Ok((output_dir, archives))
    })();
    let (output_dir, archives) = match parsed {
        Ok(value) => value,
        Err(error) => {
            cli::report(stderr, &error);
            return 2;
        }
    };
    if let Err(error) = gzip_resources::write_gzip_resources(&archives, &output_dir) {
        cli::report(stderr, &error);
        return 1;
    }
    0
}

fn run(arguments: impl IntoIterator<Item = OsString>, stderr: &mut dyn Write) -> u8 {
    let mut iter = arguments.into_iter().peekable();
    if iter.peek().and_then(|arg| arg.to_str()) == Some(GZIP_RESOURCES_MODE) {
        let _ = iter.next();
        return run_gzip_resources(iter.collect(), stderr);
    }
    let options = match parse_options(iter) {
        Ok(options) => options,
        Err(error) => {
            cli::report(stderr, &error);
            let _ = writeln!(stderr, "{USAGE}");
            return FAILURE;
        }
    };
    trace::run_traced(SERVICE_NAME, options.trace_file.as_deref(), FAILURE, stderr, |tracer, stderr| {
        let root = tracer.span("extract archive tree");
        let result = (|| -> Result<()> {
            let bytes = fs::read(&options.spec).with_context(|| options.spec.display().to_string())?;
            let spec: extract::Spec = serde_json::from_slice(&bytes).with_context(|| options.spec.display().to_string())?;
            extract::run(&spec, &options.output_dir, &options.metadata_file)
        })();
        if let Err(error) = &result {
            root.fail(&format!("{error:#}"));
            let _ = writeln!(stderr, "ERROR: {error:#}");
            root.end();
            return FAILURE;
        }
        root.end();
        0
    })
}

#[cfg(test)]
mod tests;
