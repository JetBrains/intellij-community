//! `test-metadata`: the build step after `bazel test` that adds metadata to the tests on TeamCity.
//!
//! TeamCity imports each `test.xml` itself. This step reads the same reports and prints `testMetadata` service messages: a
//! link to the `test.log` of each failed test, and the code owner of the class of a test. It also names each class over the
//! class-time budget of an area of `bt.json`.
//!
//! `bazel run` starts the program in its runfiles tree, `bazel-out/<configuration>/bin/...`. The tests of the build leave
//! their reports in `bazel-out/<configuration>/testlogs`, so the working directory names them.
//!
//! The step never turns a build red. Each problem is a warning `message` on TeamCity, and the program answers 0. Only a
//! usage error of the command line answers 2.

mod metadata;
mod owners;

use std::io::{self, BufWriter, Write};
use std::path::PathBuf;
use std::process::ExitCode;

use clap::Parser;

use metadata::Args;

fn main() -> ExitCode {
    let args = Args::parse();
    let workspace = std::env::var_os("BUILD_WORKSPACE_DIRECTORY").map(PathBuf::from);
    let mut out = BufWriter::new(io::stdout().lock());
    let written = std::env::current_dir()
        .and_then(|directory| metadata::run(&args, &directory, workspace.as_deref(), &mut out))
        .and_then(|()| out.flush());
    match written {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("test-metadata: {error}");
            ExitCode::SUCCESS
        }
    }
}
