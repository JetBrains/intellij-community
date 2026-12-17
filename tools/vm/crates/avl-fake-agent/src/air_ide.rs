//! The `air-ide` command of the control server: the agent process runs `air-ide` with the arguments of the command, as
//! an agent runs it from its shell. The process finds `air-ide` on its `PATH` and gives it its own environment, so the
//! run takes the credential and the socket that the IDE gave the launch. The run starts in the directory of the last
//! session that the IDE opened ([SessionDirectory]), because `air-ide` finds its session by that directory.

use std::ffi::OsStr;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Mutex, PoisonError};

use serde_json::Value;

use crate::json::parse_object;
use crate::mcp::Outcome;
use crate::process::{marker, say};

/// The program of the command, which the `PATH` of the process resolves.
pub(crate) const AIR_IDE: &str = "air-ide";

/// The `cwd` of the last `session/new`, `session/load` or `session/resume` request of the IDE.
#[derive(Default)]
pub(crate) struct SessionDirectory(Mutex<Option<PathBuf>>);

impl SessionDirectory {
    /// Takes the `cwd` of `line` when it is a request that opens a session.
    pub(crate) fn observe(&self, line: &str) {
        if !line.contains("\"session/") {
            return;
        }
        let Ok(frame) = parse_object(line) else { return };
        let opens = matches!(
            frame.get("method").and_then(Value::as_str),
            Some("session/new" | "session/load" | "session/resume")
        );
        let cwd = frame.pointer("/params/cwd").and_then(Value::as_str);
        if let (true, Some(cwd)) = (opens, cwd) {
            *self.0.lock().unwrap_or_else(PoisonError::into_inner) = Some(PathBuf::from(cwd));
        }
    }

    /// The directory of the last session, or `None` before the first one.
    pub(crate) fn get(&self) -> Option<PathBuf> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }
}

/// Runs `program` with `args` and no input in `directory`, or in the directory of the process when it is `None`, and
/// writes its diagnostic line. A run that exits with 0 answers its standard output. A run that exits with another code,
/// or that does not start, answers an error with the reason and the output.
pub(crate) fn run(program: &OsStr, args: &[String], directory: Option<&Path>) -> Outcome {
    let command = args.iter().take(2).map(String::as_str).collect::<Vec<_>>().join(" ");
    let place = directory.map_or_else(
        || "the directory of the process".to_owned(),
        |directory| directory.display().to_string(),
    );
    let mut process = Command::new(program);
    process.args(args).stdin(Stdio::null());
    if let Some(directory) = directory {
        process.current_dir(directory);
    }
    let outcome = match process.output() {
        Ok(output) => {
            let stdout = String::from_utf8_lossy(&output.stdout).into_owned();
            if output.status.success() {
                Outcome {
                    is_error: false,
                    text: stdout,
                }
            } else {
                let stderr = String::from_utf8_lossy(&output.stderr);
                Outcome {
                    is_error: true,
                    text: format!(
                        "{} {command} in {place} ended with {}: {}{stdout}",
                        program.display(),
                        output.status,
                        stderr
                    ),
                }
            }
        }
        Err(error) => Outcome {
            is_error: true,
            text: format!("{} {command} did not start: {error}", program.display()),
        },
    };
    say(format_args!(
        "acp-fake-agent-air-ide;command={};cwd={};isError={}",
        marker(&command),
        marker(&place),
        outcome.is_error
    ));
    outcome
}

#[cfg(test)]
mod tests;
