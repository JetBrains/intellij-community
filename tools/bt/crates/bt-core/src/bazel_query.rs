//! One `bazel query` of `bt`, and its answer.

use std::collections::BTreeSet;
use std::ffi::OsString;

use refusal::Refusal;

use crate::exit::fail_infra;
use crate::lanes::bazel_command;
use crate::runtime::{Heartbeat, Runtime, SpawnResult};

/// The exit code of a `--keep_going` query that answered in part.
const QUERY_PARTIAL: i32 = 3;

/// How many lines of the output of a failed query a refusal shows.
const QUERY_TAIL_LINES: usize = 20;

/// What to ask.
#[derive(Debug)]
pub struct Query<'a> {
    /// The flag of `bt` that asks, for the refusals.
    pub flag: &'a str,
    pub expression: &'a str,
    /// The output form, and `--keep_going` for a query that can answer in part.
    pub options: &'a [&'a str],
}

/// The answer of one query.
#[derive(Debug)]
pub struct QueryAnswer {
    pub command: Vec<OsString>,
    /// The lines of the output, sorted, each once.
    pub lines: Vec<String>,
    /// The `ERROR:` lines of a `--keep_going` query that answered in part.
    pub errors: Vec<String>,
}

/// Runs the query through the files of `--query_file` and `--output_file`, so neither a long expression nor the answer
/// passes the command line or the captured output. A query that fails is a refusal with exit 6.
pub fn run_query(runtime: &dyn Runtime, query: &Query<'_>, heartbeat: Option<Heartbeat<'_>>) -> Result<QueryAnswer, Refusal> {
    let flag = query.flag;
    let expression_file = runtime.temp_file("bt-query-expression");
    let output_file = runtime.temp_file("bt-query-answer");
    let answer = (|| {
        runtime.write_text_file(&expression_file, query.expression).map_err(|error| {
            fail_infra(format!(
                "cannot write the query of {flag} to {}: {error}",
                expression_file.display()
            ))
        })?;
        let args: Vec<String> = ["query", "--noshow_progress", "--curses=no", "--color=no"]
            .iter()
            .chain(query.options)
            .map(|argument| (*argument).to_owned())
            .chain([
                format!("--output_file={}", output_file.display()),
                format!("--query_file={}", expression_file.display()),
            ])
            .collect();
        let command = bazel_command(runtime.repo_root(), runtime.platform(), &args);
        let SpawnResult { exit_code, output } = runtime.spawn(&command, heartbeat);
        if exit_code != 0 && exit_code != QUERY_PARTIAL {
            return Err(fail_infra(format!(
                "the bazel query of {flag} exited with {exit_code}:\n{}",
                last_lines(&output, QUERY_TAIL_LINES)
            )));
        }
        let errors: Vec<String> = output
            .lines()
            .filter(|line| line.starts_with("ERROR: "))
            .map(str::to_owned)
            .collect();
        let lines: Vec<String> = runtime
            .read_lines(&output_file)
            .map(|line| line.trim().to_owned())
            .filter(|line| !line.is_empty())
            .collect::<BTreeSet<_>>()
            .into_iter()
            .collect();
        Ok(QueryAnswer { command, lines, errors })
    })();
    // The files are ours, whatever the answer.
    let _ = runtime.remove(&expression_file);
    let _ = runtime.remove(&output_file);
    answer
}

/// The last `count` lines of a text.
fn last_lines(text: &str, count: usize) -> String {
    let lines: Vec<&str> = text.lines().collect();
    lines[lines.len().saturating_sub(count)..].join("\n")
}
