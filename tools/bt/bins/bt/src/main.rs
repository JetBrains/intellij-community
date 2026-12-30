//! `bt`: the process boundary and nothing else. Its argv, the environment variables that say where the checkout is,
//! whether it is a host slot and how long its build took, and its own descriptors are the values a test cannot be
//! given; everything `bt` decides is in [`cli::run`], where a test supplies all of them.
//!
//! `BUILD_WORKSPACE_DIRECTORY` is the checkout root by construction rather than by search: `bt.cmd` exports it, and a
//! `bazel run` of this target sets it. `BD_HOST_RUN` names the run of `brd-host`, whose agent sets it for every command
//! that it runs in a host slot. `BT_SELF_BUILD_MS` is the time of the `bazel build` of this binary, which `bt.cmd`
//! names, so the digest can show it.
//!
//! The contract:
//!
//! - The digest is advisory and may be reformatted.
//! - The `--json` payload is the STABLE contract.
//! - `<system-out>`/`<system-err>` bodies are never parsed or printed. Only a log path is offered.
//! - The six exit codes of [`bt_core::exit`] are a stable contract too: a caller automates against them.

mod build;
mod ci_plan;
mod cli;
mod digest;
mod execute;
mod options;
mod remote;
mod shards;

use std::io::IsTerminal as _;
use std::path::PathBuf;
use std::process::ExitCode;

fn env_truthy(name: &str) -> bool {
    std::env::var_os(name).is_some_and(|value| {
        let text = value.to_string_lossy();
        let trimmed = text.trim();
        !trimmed.is_empty() && trimmed != "0" && !trimmed.eq_ignore_ascii_case("false")
    })
}

fn main() -> ExitCode {
    let repo_root = std::env::var_os("BUILD_WORKSPACE_DIRECTORY").map(PathBuf::from);
    let boundary = cli::Boundary {
        repo_root: repo_root.as_deref(),
        host_slot: std::env::var_os("BD_HOST_RUN").is_some_and(|run| !run.is_empty()),
        ci: env_truthy("TEAMCITY_VERSION") || env_truthy("CI"),
        heartbeats: env_truthy("BT_HEARTBEAT") || std::io::stderr().is_terminal(),
        self_build_ms: std::env::var("BT_SELF_BUILD_MS").ok().and_then(|millis| millis.trim().parse().ok()),
    };
    // Unlocked handles: the heartbeat writes to stderr from its own thread while a run is in progress.
    ExitCode::from(cli::run(
        std::env::args_os().skip(1),
        &boundary,
        &mut std::io::stdout(),
        &mut std::io::stderr(),
    ))
}
