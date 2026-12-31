// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `toolbox-feed` creates the Toolbox feed of one build from its installers:
//!
//! ```text
//! toolbox-feed --kind=product --product-code=CL --build-number=271.1 --application-info=<file> --artifacts=<dir>
//!     --java=<file> --generator=<zip>
//! ```
//!
//! The feed generator is a Java program of the Toolbox team. This tool gives it the facts of the build, runs it in the
//! `feed` directory of the artifacts and checks that it wrote a feed. For a product with `--artifacts-url`, the tool also
//! writes the link that installs the build with Toolbox, and a page with this link. The generator reads the credentials
//! of the signing service from the properties file of the TeamCity build, so the tool does not know them.

mod download;
mod generator;
mod link;
mod options;

use std::ffi::OsString;
use std::io::Write;
use std::process::ExitCode;

use crate::generator::Generator;
use crate::options::{Arguments, Kind};

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 1 for every error. The generator writes its log to the output streams.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let result = options::parse(args).and_then(|arguments| create_feed(&arguments));
    cli::exit_code(errors, result, 1)
}

fn create_feed(arguments: &Arguments) -> anyhow::Result<()> {
    let generator = Generator::install(&arguments.generator)?;
    let feed = generator.run(arguments)?;
    match &arguments.kind {
        Kind::Product(product) => match &product.artifacts_url {
            Some(url) => link::write(&arguments.artifacts, url, &feed),
            None => Ok(()),
        },
        Kind::JetBrainsClient => Ok(()),
    }
}

#[cfg(test)]
mod tests;
