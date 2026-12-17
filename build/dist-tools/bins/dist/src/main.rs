// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `dist` is the distribution tool: the standing measurements over the distributions, and the updater that
//! installs a distribution into an IDE home.
//!
//! ```text
//! ./build/dist.cmd snapshot take <target> <out.json>
//! ./build/dist.cmd snapshot diff <before.json> <after.json>      # non-zero exit on any difference
//! ./build/dist.cmd trace [--profile=<file>] [--spans=<dir>]      # a Bazel profile and span files, merged
//! ./build/dist.cmd keys <first.log> <second.log> [--mnemonic=<m>]  # two execution logs, compared by cache key
//! ./build/dist.cmd update-ide --home=<dir> [options]              # the distribution, installed into a home
//! ./build/dist.cmd update-ide                                     # in a terminal: a dialog asks for the home
//! ./build/dist.cmd update-ide --last                              # in a terminal: the saved choice, no question
//! ```
//!
//! The wrapper builds this binary and then runs it. The commands run Bazel themselves, and `bazel run` holds the
//! workspace lock while its binary runs. Thus a nested build would wait for its own parent.
//!
//! An option has the form `--key=value` or `--flag`. Each command refuses by name an option that it does not take.

mod bazel;
mod keys;
mod snapshot;
mod trace;
mod update;

#[cfg(test)]
mod test_support;
#[cfg(test)]
mod tests;

use std::ffi::OsString;
use std::io;
use std::process::ExitCode;

use anyhow::{Result, anyhow, bail};

use crate::bazel::Workspace;

const USAGE: &str = "usage: dist <command> [options]

  snapshot take <target> <out.json>               inventory types, links and bytes of a composed distribution
  snapshot diff <before.json> <after.json>        non-zero exit on any difference
  trace [options]                                 one build's Bazel profile and action spans, merged into a timeline
  keys <first.log> <second.log> [--mnemonic=<m>]  two compact execution logs of one build, compared by cache key
  update-ide --home=<dir> [options]               a configured IDE distribution, installed into an IDE home
  update-ide                                      in a terminal: a dialog asks for the IDE home and the plugins
  update-ide --last                               in a terminal: the saved home and plugins, without a question";

const KEYS_USAGE: &str = "usage: dist keys <first.log> <second.log> [--mnemonic=<name>]...

Compares the spawns of two compact execution logs, such as the logs of one build on two hosts. Bazel writes a log with
--execution_log_compact_file. A spawn matches the spawn of the other log with the same mnemonic and the same first
output path. The table counts, per mnemonic, the spawns with an equal key, the host-specific spawns with another
command line, and the spawns of one log only. Exits non-zero when an equal key gives another output, when an equal
command line gives another key, or when a spawn has no key.

  --mnemonic=<name>  a mnemonic to compare, repeatable; by default the mnemonics of the distribution rule of
                     community/build/bazel_scrubbing.cfg

A spawn that hits the action cache is not in a log. Build each side in a new output base, or after `bazel clean`.";

fn trace_usage() -> String {
    format!(
        "usage: dist trace [options]

Merges the Bazel profile of one build with the Jaeger span files that its instrumented packaging actions wrote beside
their outputs. The result is one Chrome trace-event file that opens in https://ui.perfetto.dev. The command prints
where the time went: per mnemonic (count, wall clock, critical-path share), per span name (count, total, max), and
the envelope split of each joined action. The envelope split states the time before the first span of the tool (the
sandbox, the staged inputs and the JVM launch) and the time after the last span (the declared outputs). Each action on
the critical path has a row of its own.

  --profile=<file>  the profile to read; by default the one of the last build, at <output base>/command.profile.gz
  --spans=<dir>     where to look for *{suffix} files; by default out/bazel-out
  --out=<file>      where to write the merged trace; by default {output} under the repository root
  --json=<file>     the summary in machine-readable form

The command builds nothing. It reads what a measuring run left. A measuring run must ask for both halves of the
timeline:

  ./bazel.cmd build <target> {flags}

A profile without --experimental_profile_include_primary_output cannot be joined to a span file. The command refuses
it, and does not report a build with no instrumented actions.",
        suffix = trace::SPAN_FILE_SUFFIX,
        output = trace::DEFAULT_TRACE_OUTPUT,
        flags = trace::MEASURING_RUN_FLAGS,
    )
}

fn main() -> ExitCode {
    let mut arguments = std::env::args_os().skip(1);
    let Some(command) = arguments.next() else {
        eprintln!("{USAGE}");
        return ExitCode::from(2);
    };
    match run(&command.to_string_lossy(), arguments.collect()) {
        Ok(code) => ExitCode::from(code),
        Err(error) => {
            cli::report(&mut io::stderr(), &error);
            ExitCode::from(2)
        }
    }
}

/// Runs one command and returns the exit code of the process. An error exits with 2.
fn run(command: &str, arguments: Vec<OsString>) -> Result<u8> {
    match command {
        "snapshot" => snapshot(arguments),
        "trace" => {
            let mut options = cli::parse(arguments)?;
            let help = options.flag("--help")?;
            let trace_options = trace::TraceOptions {
                profile: value(&mut options, "--profile")?.map(Into::into),
                spans: value(&mut options, "--spans")?.map(Into::into),
                out: value(&mut options, "--out")?.map(Into::into),
                json: value(&mut options, "--json")?.map(Into::into),
            };
            finish(options, 0, "usage: dist trace [options]")?;
            if help {
                println!("{}", trace_usage());
                return Ok(0);
            }
            trace::trace(&Workspace::open()?, &trace_options)
        }
        "keys" => {
            let mut options = cli::parse(arguments)?;
            let help = options.flag("--help")?;
            let mnemonics = options.take_all("--mnemonic")?;
            if help {
                println!("{KEYS_USAGE}");
                return Ok(0);
            }
            let positional = finish(options, 2, KEYS_USAGE)?;
            keys::keys(&Workspace::open()?.root, positional[0].as_ref(), positional[1].as_ref(), mnemonics)
        }
        "update-ide" => update_ide(arguments),
        _ => bail!("unknown command '{command}'\n{USAGE}"),
    }
}

fn update_ide(arguments: Vec<OsString>) -> Result<u8> {
    let interactive_only = arguments.iter().all(|arg| {
        let text = arg.to_string_lossy();
        text == "--last" || text.starts_with("--products=")
    });
    let mut options = cli::parse(arguments)?;
    if options.flag("--help")? {
        println!("{}", update::USAGE);
        return Ok(0);
    }
    let products_file = value(&mut options, "--products")?.map(std::path::PathBuf::from);
    let last = options.flag("--last")?;
    if interactive_only {
        finish(options, 0, update::USAGE)?;
        let catalog = update::ProductCatalog::load_default(products_file.as_deref())?;
        return update::interactive::run_in_terminal(&catalog, last);
    }
    if last {
        bail!("--last takes no other options\n{}", update::USAGE);
    }
    let (command, catalog) =
        update::UpdateCommand::parse_with(&mut options, || update::ProductCatalog::load_default(products_file.as_deref()))
            .map_err(|error| anyhow!("{error:#}\n{}", update::USAGE))?;
    finish(options, 0, update::USAGE)?;
    update::update_ide(catalog.as_ref(), &command)?;
    Ok(0)
}

fn snapshot(mut arguments: Vec<OsString>) -> Result<u8> {
    if arguments.is_empty() {
        bail!("snapshot needs 'take' or 'diff'\n{USAGE}");
    }
    let subcommand = arguments.remove(0).to_string_lossy().into_owned();
    match subcommand.as_str() {
        "take" => {
            let positional = finish(cli::parse(arguments)?, 2, "usage: dist snapshot take <target> <out.json>")?;
            snapshot::snapshot_take(&Workspace::open()?, &positional[0], positional[1].as_ref())?;
            Ok(0)
        }
        "diff" => {
            let positional = finish(cli::parse(arguments)?, 2, "usage: dist snapshot diff <before.json> <after.json>")?;
            snapshot::snapshot_diff(positional[0].as_ref(), positional[1].as_ref())
        }
        _ => bail!("unknown snapshot subcommand '{subcommand}'; expected 'take' or 'diff'"),
    }
}

/// Returns the value of an option, or `None` for an absent option. An absent option means the default, so an empty
/// value fails: an empty `--profile=` would name no file.
fn value(options: &mut cli::Options, name: &str) -> Result<Option<String>> {
    match options.take(name)? {
        Some(value) if value.is_empty() => bail!("{name} must not be empty"),
        value => Ok(value),
    }
}

/// Refuses the options that the command does not take, and returns the positional arguments. An unknown option and a
/// count other than `count` fail with the usage of the command, which names the options that it takes.
///
/// A misspelled option fails and is not ignored. Each command runs a distribution build, and a `--nobuild` that means
/// nothing costs half an hour.
fn finish(mut options: cli::Options, count: usize, usage: &str) -> Result<Vec<String>> {
    let positional = options.positionals();
    options.finish().map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    if positional.len() != count {
        bail!("{usage}");
    }
    Ok(positional)
}
