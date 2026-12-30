//! The command line: clap parses it, and the help is the curated text agents already know.

use std::ffi::OsString;

use bt_core::lanes::TestOutput;
use bt_core::selector::is_target_pattern;
use bt_core::{AREAS_FILE, Areas, Refusal, exit, fail_usage};
use clap::Parser;
use clap::error::{ContextKind, ContextValue, ErrorKind};

/// The help text, kept from the tool's first version so a caller reading either sees one tool. `{lanes}` is where
/// [`usage`] lists the lanes of the areas.
const USAGE: &str = r#"Agent-friendly wrapper over `bazel test`.

Usage:
  bt <selector>... [--affected [--base <rev>]] [options] [-- <raw bazel args>...]
  bt --lane <name> [options] [-- <raw bazel args>...]
  bt --lane <name> --affected [--base <rev>] [options] [-- <raw bazel args>...]
  bt --module <jps module> [options] [-- <raw bazel args>...]
  bt build <pattern>... [options] [-- <raw bazel args>...]   (see bt build --help)
  bt shards --write <pattern>... [--fresh] [--dry-run]       (see bt shards --help)
  bt ci-plan --parameter <name>                              (see bt ci-plan --help)

Selectors (one, or several labels, patterns or directories):
  ClassName                  bare simple name, in the whole repository; the pinned accio
                             (community/tools/accio.cmd) gives the label and the FQN
  ClassName#method           bare simple name plus a single test method
  a.b.c.ClassName[#method]   fully-qualified name, for a simple name of several classes
  community/platform/util    directory; every test target under it, as //<dir>/..., or as
                             @community//<rest>/... for community/<rest> in the ultimate root
  //pkg:target               explicit label, no resolution (works outside every area); in the
                             ultimate root, //community/<rest> runs as @community//<rest>
  @repo//pkg:target          explicit label of another repository, such as @community, the same way
  //pkg/...                  wildcard pattern; a filter may not be combined with it
  //a:test //b:test          several labels, patterns or directories in one run (with -k, no filter);
                             explicit labels keep their tags, while patterns and directories add
                             the wildcard guards below
  --module <jps module>      the module's jps_test target, from .idea/modules.xml and accio;
                             refused when the module is neither in
                             community/build/bazel-migrated-test-modules.txt nor inside an area;
                             a class runs under the same rule
  A package is no selector: pass --module <jps module> --filter <package>.

To validate a change, run --lane <name> --affected with a lane of the list below rather than a
directory: a subtree misses the modules that depend on the one you changed. --affected runs every
target of the lane that depends on a changed path, and Bazel reports a selected target whose inputs
did not change as cached. A full lane run is for an explicit request, another machine and CI.

--affected works with --lane <name> or with any labels, target patterns or directories. It takes the
changed paths since the merge base of HEAD and master (or --base <rev>): the commits, the index, the
work tree and the untracked files. One `bazel query --output=label` gives the test targets that
depend on them. A file of the Bazel configuration (MODULE.bazel, .bazelrc, a .bzl, Cargo.toml, a
lock file), the lane table and its toolchain paths (for a lane run), a package that came or went,
and a path in no package select the whole scope. A test target that reads the checkout outside the
sandbox runs when its row in the lane table names a changed path (or on every change without a row).
No reached target is exit 0 and runs nothing. --dry-run runs the query and prints the changed paths,
selected targets and commands.

A run covering several targets (a directory or a //pkg/... pattern) gets
--build_tests_only and the integration tag exclusions of the areas, so it cannot accidentally launch a real IDE;
pass "-- --test_tag_filters=..." to override. The digest's cost line reports what actually ran.

Each target runs in the shards of the shard_count of its BUILD.bazel, or in one shard without it.
After a run of all classes, a `shards` line names each target whose class times want more shards,
and the shard_count to set.

{lanes}
Options:
  --filter <value>         filter for one explicit label or --module (alias: --test_filter);
                           takes a class, FQN#method, dotted package, or libtest filter
                           (mod::test, mod::, or snake_case); no wildcard, no regex, no list
  --unsharded              run each target in one shard, whatever its shard_count
                           (alias: --shards 1; a class or libtest filter always runs unsharded)
  --max-failures <n>       failures rendered in full before collapsing to one-liners (default 3)
  --test-env <NAME>        forward a host env var into the test sandbox (repeatable;
                           alias: --test_env)
  --no-cache               --cache_test_results=no (alias: --nocache_test_results)
  --test_output <mode>     Bazel --test_output mode: summary, errors, all, or streamed;
                           all and streamed stream output live to stderr
  --enforce-time-budget    exit 3 when a class exceeds a lane's class-time budget
                           (advisory by default)
  --affected               with --lane, patterns or directories: run only the test targets that the
                           changed paths reach
  --base <rev>             with --affected: compare with the merge base of HEAD and <rev> (default
                           master); bt --host names the merge base of this checkout to the host
  --json                   emit one JSON object on stdout and nothing else
  --dry-run                print the resolved label, filter, and argv; run nothing
  --verbose                stream bazel's output live to stderr
  --host <ssh alias>       run the working tree, local changes included, on that machine through
                           brd-host of Branch Deck: send the missing git objects, check the tree out in
                           a host slot that the machine lends to this run only, run the same command,
                           stream its output, copy back the kept logs of out/bt-runs; Ctrl+C cancels
                           the run there; `brd install` puts brd-host into ~/.local/bin, and
                           `brd-host setup <alias>` readies the machine
  --help

Examples:
  bt FileUtilLightTest
  bt 'FileUtilLightTest#isAncestor'
  bt community/platform/util
  bt community/platform/util --affected
  bt //community/tools/bt:bt_test //community/tools/bt:bt-clippy
  bt --lane <name> --affected
  bt --lane <name> --affected --dry-run
  bt --lane <name>
  bt --host <ssh alias> --lane <name>
  bt //community/platform/util:util-tests_test --filter com.intellij.openapi.util.io.FileUtilLightTest
  bt --module intellij.platform.util.tests --filter com.intellij.openapi.util.io.FileUtilLightTest

Exit codes: 0 green, 2 usage, 3 tests failed, 4 zero tests executed,
            5 build failure before tests, 6 infrastructure."#;

/// The help text of `bt build`.
const BUILD_USAGE: &str = r"Agent-friendly wrapper over `bazel build`.

Usage:
  bt build <pattern>... [options] [-- <raw bazel args>...]

Builds the target patterns with -k and the UI of bazel silenced, and answers one digest: BUILD OK,
or BUILD FAILED with the build errors.

Patterns:
  //pkg:target   //pkg/...   @repo//pkg/...

bt runs every pattern in the checkout root, whatever the working directory. In the ultimate root,
//community/<rest> runs as @community//<rest>, because bazel ignores the community directory there.
A // pattern whose directory is not in the checkout is refused. A green build of bazel that built no
target, or that dropped a pattern under an ignored directory, is BUILD EMPTY and records nothing.

Options:
  --json                   emit one JSON object on stdout and nothing else
  --dry-run                print the argv; run nothing
  --verbose                stream bazel's output live to stderr
  --host <ssh alias>       build the working tree on that machine, as bt --host does
  --help

Examples:
  bt build //community/platform/util/...
  bt build //community/platform/util:util //community/platform/core-api/...

Exit codes: 0 green, 2 usage, 4 no target built, 5 build failure, 6 infrastructure.";

/// The verb of `bt build`, the first argument.
pub(crate) const BUILD_VERB: &str = "build";

/// The help text of `bt shards`.
const SHARDS_USAGE: &str = r#"Runs test targets and records the shares of their heavy test classes.

Usage:
  bt shards --write <pattern>... [--fresh] [--dry-run]

bt runs the test targets that the patterns name, as a bt run without a filter and without the test
cache (--cache_test_results=no): every shard runs again under one load, so a write costs the whole
test time of its targets. Then it writes <target name>.class-weights.tsv beside the BUILD.bazel of
each target that ran in more than one shard: one row per heavy top-level class, its share of the
class time of the target in percent with two decimals, a tab and the binary class name, sorted by
the name. A share and not seconds, because seconds scale with the load of the machine. Nested
classes count in their top-level class.

A class enters at 2.5 % of an even shard: 2.5 / K percent for K shards. The threshold applies to the
share before rounding, so a row can show less, such as 0.31 for 2.5 / 8. A row keeps its value while
the new share stays within a factor of 1.5. A row leaves when its class is gone from the run, or
when its share falls below the entry share divided by 1.5. When the rows would sum to more than
100 %, every row comes from the run. An unchanged file is not written again.

Each target gets one line, by label: the file, `skip` for a target without class time, or `refuse`
with the reason, such as a shard that timed out, wrote no report, or did not run, or a file on the
disk that is no valid table. For a pattern, one line counts the targets of one shard. A failed test
does not stop the file, but the command exits with the code of the failed run. A run that bazel
ended without a verdict, such as after an interrupt, writes no file. A new file needs
class_weights = "<file name>" in the jps_test call of the target, which the line names.

The command takes no --filter, no --shards and no --host: each would give other shares, or put the
files on another machine.

Patterns:
  //pkg:target   //pkg:all   //pkg/...   @community//pkg:target

Options:
  --write                  write the files (required)
  --fresh                  ignore the files on the disk; each row comes from the run alone
  --dry-run                run the targets and say what would be written; write nothing
  --help

Exit codes: the code of the run (0 green, 3 tests failed, 4 no tests, 5 build failure, 6
infrastructure), and at least 3 when a target was refused; 2 for a usage error."#;

/// The verb of `bt shards`, the first argument.
pub(crate) const SHARDS_VERB: &str = "shards";

/// The help text of `bt ci-plan`.
const CI_PLAN_USAGE: &str = r"Chooses the number of concurrent test jobs for a TeamCity build.

Usage:
  bt ci-plan --parameter <name>

A step of a TeamCity build runs the command before the step that runs bazel test. bt reads the CPUs and the
memory of the agent, and sets the configuration parameter <name> to --local_test_jobs=<n> with a
setParameter message. An agent with little memory, or of unknown memory, gets 2 jobs. bt reads the
memory only on Linux.

Options:
  --parameter <name>       the configuration parameter with the flags of the test step (required)
  --help

Exit codes: 0 green, 2 usage.";

/// The verb of `bt ci-plan`, the first argument.
pub(crate) const CI_PLAN_VERB: &str = "ci-plan";

/// The column a lane's description starts at, and the width it wraps at.
const LANE_COLUMN: usize = 13;
const HELP_WIDTH: usize = 100;

/// The help text, with the lanes of every area.
pub(crate) fn usage(areas: &Areas) -> String {
    USAGE.replace("{lanes}", &lanes_text(areas))
}

/// One block per area: its lanes in declared order, each with its description wrapped under it.
fn lanes_text(areas: &Areas) -> String {
    if areas.is_empty() {
        return format!("Lanes: none, because {AREAS_FILE} names no area.\n");
    }
    let mut blocks = Vec::new();
    for area in areas.iter() {
        let mut text = format!("Lanes of {}:\n", area.dir());
        for lane in area.lanes().iter() {
            let name = format!("  {}", lane.name);
            let words: Vec<&str> = lane.description.as_deref().unwrap_or_default().split_whitespace().collect();
            let mut line = if name.len() < LANE_COLUMN {
                format!("{name:<LANE_COLUMN$}")
            } else {
                text.push_str(&name);
                text.push('\n');
                " ".repeat(LANE_COLUMN)
            };
            let mut empty = true;
            for word in words {
                if !empty && line.len() + 1 + word.len() > HELP_WIDTH {
                    text.push_str(line.trim_end());
                    text.push('\n');
                    line = " ".repeat(LANE_COLUMN);
                    empty = true;
                }
                if !empty {
                    line.push(' ');
                }
                line.push_str(word);
                empty = false;
            }
            text.push_str(line.trim_end());
            text.push('\n');
        }
        blocks.push(text);
    }
    blocks.join("\n")
}

/// One parsed invocation.
///
/// clap enforces what used to be hand-written: `--lane`, `--filter`, `--shards` and `--max-failures` may appear
/// once, `--test-env` repeats, a repeated boolean flag is harmless, and a count is checked before any work starts,
/// so a typo does not surface after a five-minute build. A value that looks like another long flag is a missing
/// value (`--lane --json` is a typo, and adopting `--json` as the lane name would report an unknown lane instead of
/// the real mistake), while a single-dash value is left alone, because a bazel-style `-k` can legitimately be one.
/// Everything after `--` is bazel's, verbatim and unexamined.
#[derive(Clone, Debug, Default, PartialEq, Eq, Parser)]
#[command(name = "bt", disable_version_flag = true, arg_required_else_help = true)]
#[expect(clippy::struct_excessive_bools, reason = "clap derives one boolean field per independent CLI flag")]
pub(crate) struct Args {
    /// One selector, or several labels, target patterns or directories.
    #[arg(value_name = "SELECTOR", conflicts_with_all = ["lane", "module"])]
    pub(crate) selectors: Vec<String>,
    #[arg(long, allow_hyphen_values = true, value_parser = flag_value)]
    pub(crate) lane: Option<String>,
    /// A JPS module name. It is a selector of its own, so it takes the place of positional selectors and of `--lane`.
    #[arg(long, allow_hyphen_values = true, value_parser = flag_value, conflicts_with_all = ["selectors", "lane"])]
    pub(crate) module: Option<String>,
    /// `--filter ''` is a caller asking for an empty filter, a different invocation from no `--filter`.
    #[arg(long, alias = "test_filter", allow_hyphen_values = true, value_parser = flag_value)]
    pub(crate) filter: Option<String>,
    /// Run each target in one shard, whatever its `shard_count`.
    #[arg(long, overrides_with = "unsharded")]
    pub(crate) unsharded: bool,
    /// Only 1, see [`one_shard`]. Prefer `--unsharded`.
    #[arg(long, allow_hyphen_values = true, value_parser = one_shard)]
    pub(crate) shards: Option<u32>,
    #[arg(long, default_value_t = 3, allow_hyphen_values = true, value_parser = count_parser(100))]
    pub(crate) max_failures: u32,
    /// Runs each test this many times without the test cache, for a flaky test, and counts the failed runs of each.
    #[arg(long, value_name = "N", allow_hyphen_values = true, value_parser = count_parser(1000))]
    pub(crate) runs: Option<u32>,
    #[arg(
        long = "test-env",
        alias = "test_env",
        value_name = "NAME",
        allow_hyphen_values = true,
        value_parser = flag_value
    )]
    pub(crate) test_env: Vec<String>,
    #[arg(long, alias = "nocache_test_results", overrides_with = "no_cache")]
    pub(crate) no_cache: bool,
    /// Bazel `--test_output` mode (`summary`, `errors`, `all`, or `streamed`).
    #[arg(
        long = "test_output",
        alias = "test-output",
        value_name = "MODE",
        allow_hyphen_values = true,
        value_parser = test_output_value
    )]
    pub(crate) test_output: Option<TestOutput>,
    /// Fail with exit 3 when a class exceeds a lane's configured class-time budget.
    #[arg(long, overrides_with = "enforce_time_budget")]
    pub(crate) enforce_time_budget: bool,
    /// Runs only the targets of the lane or patterns that the changed paths reach, see [`bt_core::affected_targets`].
    #[arg(long, overrides_with = "affected", conflicts_with_all = ["module", "filter"])]
    pub(crate) affected: bool,
    /// The revision whose merge base with HEAD the changed paths of `--affected` are compared with.
    #[arg(long, value_name = "REV", allow_hyphen_values = true, value_parser = flag_value, requires = "affected")]
    pub(crate) base: Option<String>,
    #[command(flatten)]
    pub(crate) shared: SharedFlags,
    #[arg(last = true)]
    pub(crate) passthrough: Vec<String>,
}

/// The flags of a test run and of `bt build`.
#[derive(Clone, Debug, Default, PartialEq, Eq, clap::Args)]
pub(crate) struct SharedFlags {
    #[arg(long, overrides_with = "json")]
    pub(crate) json: bool,
    #[arg(long, overrides_with = "dry_run")]
    pub(crate) dry_run: bool,
    #[arg(long, overrides_with = "verbose")]
    pub(crate) verbose: bool,
    /// An ssh alias: the command goes to that machine.
    #[arg(long, allow_hyphen_values = true, value_parser = flag_value)]
    pub(crate) host: Option<String>,
}

/// One parsed invocation of `bt build`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Parser)]
#[command(name = "bt build", disable_version_flag = true, arg_required_else_help = true)]
pub(crate) struct BuildArgs {
    /// The target patterns, as bazel takes them.
    #[arg(required = true, value_parser = target_pattern)]
    pub(crate) patterns: Vec<String>,
    #[command(flatten)]
    pub(crate) shared: SharedFlags,
    #[arg(last = true)]
    pub(crate) passthrough: Vec<String>,
}

/// One parsed invocation of `bt shards`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Parser)]
#[command(name = "bt shards", disable_version_flag = true, arg_required_else_help = true)]
pub(crate) struct ShardsArgs {
    /// The only action: write the file of each target. It is a flag, so a later action does not change the meaning of
    /// a command line.
    #[arg(long, required = true)]
    pub(crate) write: bool,
    #[arg(long, overrides_with = "dry_run")]
    pub(crate) dry_run: bool,
    /// Ignore the file on the disk, so each row comes from the run alone.
    #[arg(long, overrides_with = "fresh")]
    pub(crate) fresh: bool,
    /// Taken only to refuse it with its reason, see [`crate::shards::execute_shards`].
    #[arg(long, hide = true, allow_hyphen_values = true)]
    pub(crate) filter: Option<String>,
    /// Taken only to refuse it with its reason.
    #[arg(long, hide = true, allow_hyphen_values = true)]
    pub(crate) shards: Option<String>,
    /// Taken only to refuse it with its reason.
    #[arg(long, hide = true, allow_hyphen_values = true)]
    pub(crate) host: Option<String>,
    /// The labels and the patterns of the targets, as bazel takes them.
    #[arg(required = true, value_parser = target_pattern)]
    pub(crate) patterns: Vec<String>,
}

/// One parsed invocation of `bt ci-plan`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Parser)]
#[command(name = "bt ci-plan", disable_version_flag = true, arg_required_else_help = true)]
pub(crate) struct CiPlanArgs {
    /// The configuration parameter of TeamCity that holds the flags of the test step.
    #[arg(long, value_name = "NAME", allow_hyphen_values = true, value_parser = flag_value)]
    pub(crate) parameter: String,
}

/// A target pattern: a label or a pattern from the root of a repository. A relative pattern resolves against the
/// working directory of bazel, which is the checkout root, so it is refused as the likely typo of a selector.
fn target_pattern(value: &str) -> Result<String, String> {
    if is_target_pattern(value) {
        return Ok(value.to_owned());
    }
    Err(format!("a target pattern starts with // or @, and {value} does not"))
}

/// A flag's value, refused when it is another long flag (or the `--` separator) rather than a value.
fn flag_value(value: &str) -> Result<String, String> {
    if value.starts_with("--") {
        return Err(format!("a value is required, and {value} is not one"));
    }
    Ok(value.to_owned())
}

/// Parses `--test_output <mode>`, rejecting a missing value disguised as another long flag first.
fn test_output_value(value: &str) -> Result<TestOutput, String> {
    flag_value(value)?;
    TestOutput::parse(value)
}

/// A positive count up to `max`, spelled in plain decimal: no sign and no leading zero, so `07` or `+7` is refused
/// as the typo it most likely is.
fn count_parser(max: u32) -> impl Fn(&str) -> Result<u32, String> + Clone + Send + Sync + 'static {
    move |value: &str| {
        let plain = value.starts_with(|first: char| matches!(first, '1'..='9')) && value.bytes().all(|byte| byte.is_ascii_digit());
        if !plain {
            return Err(format!("must be a positive integer, got: {value}"));
        }
        // Parsing fails only on overflow here, and an overflowing count is over the maximum by definition.
        match value.parse::<u32>() {
            Ok(count) if count <= max => Ok(count),
            _ => Err(format!("must be at most {max}")),
        }
    }
}

/// The value of `--shards`: only 1, which runs each target in one shard. The `shard_count` of the `BUILD.bazel` of a
/// target gives each other count, so the refusal names it. clap checks the value before a run starts, also before a
/// `--host` run.
fn one_shard(value: &str) -> Result<u32, String> {
    if value == "1" {
        Ok(1)
    } else {
        Err(format!(
            "--shards takes only 1, which runs each target in one shard; for {value} shards, set shard_count = {value} in the BUILD.bazel of the target"
        ))
    }
}

/// What a command line asks for: a run, or the help text with the status it leaves by.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum Invocation {
    Run(Args),
    Build(BuildArgs),
    Shards(ShardsArgs),
    CiPlan(CiPlanArgs),
    /// `--help` is green; no arguments at all is a usage failure that still prints the help, because the help is
    /// the answer to it.
    Help {
        text: String,
        exit: u8,
    },
}

/// Parses a command line without the program name. A parse error is a usage refusal carrying clap's message.
pub(crate) fn parse_args<I, T>(argv: I, areas: &Areas) -> Result<Invocation, Refusal>
where
    I: IntoIterator<Item = T>,
    T: Into<OsString> + Clone,
{
    let mut argv = argv.into_iter().map(Into::<OsString>::into).peekable();
    if argv.next_if(|first| first.as_os_str() == BUILD_VERB).is_some() {
        let argv = std::iter::once(OsString::from("bt build")).chain(argv);
        return BuildArgs::try_parse_from(argv).map_or_else(
            |error| help_or_refusal(&error, BUILD_USAGE.to_owned()),
            |args| Ok(Invocation::Build(args)),
        );
    }
    if argv.next_if(|first| first.as_os_str() == SHARDS_VERB).is_some() {
        let argv = std::iter::once(OsString::from("bt shards")).chain(argv);
        return ShardsArgs::try_parse_from(argv).map_or_else(
            |error| help_or_refusal(&error, SHARDS_USAGE.to_owned()),
            |args| Ok(Invocation::Shards(args)),
        );
    }
    if argv.next_if(|first| first.as_os_str() == CI_PLAN_VERB).is_some() {
        let argv = std::iter::once(OsString::from("bt ci-plan")).chain(argv);
        return CiPlanArgs::try_parse_from(argv).map_or_else(
            |error| help_or_refusal(&error, CI_PLAN_USAGE.to_owned()),
            |args| Ok(Invocation::CiPlan(args)),
        );
    }
    let argv = std::iter::once(OsString::from("bt")).chain(argv);
    Args::try_parse_from(argv).map_or_else(|error| help_or_refusal(&error, usage(areas)), |args| Ok(Invocation::Run(args)))
}

/// A parse error of clap as the help it asked for, or as a usage refusal with its message.
fn help_or_refusal(error: &clap::Error, help: String) -> Result<Invocation, Refusal> {
    match error.kind() {
        ErrorKind::DisplayHelp | ErrorKind::DisplayVersion => Ok(Invocation::Help {
            text: help,
            exit: exit::GREEN,
        }),
        ErrorKind::DisplayHelpOnMissingArgumentOrSubcommand => Ok(Invocation::Help {
            text: help,
            exit: exit::USAGE,
        }),
        _ => Err(fail_usage(usage_message(error))),
    }
}

/// clap's message without its `Usage:` tail, its `--help` hint and its `tip:` lines: the curated help is one flag
/// away, the generated usage line would contradict it, and a tip such as "use '-- -k'" is wrong for bt, where
/// everything after `--` goes to bazel. The similar flags of clap stay, without a `tip:`, because they name the fix of
/// a typo such as `--nocache`.
///
/// A second `--filter` is a second filter. bt takes one, so the message tells to pass the classes as selectors, or to
/// give the package of the classes. A class name beside `--module` gets the `--filter` form.
fn usage_message(error: &clap::Error) -> String {
    let rendered = error.render().to_string();
    let message = rendered.split("\n\nUsage:").next().unwrap_or(&rendered);
    let message = message
        .lines()
        .filter(|line| {
            let text = line.trim_start();
            !text.starts_with("tip: ") && !text.starts_with("For more information, try")
        })
        .collect::<Vec<_>>()
        .join("\n");
    let message = message.trim();
    let message = message.strip_prefix("error: ").unwrap_or(message);
    let names = |kind| match error.get(kind) {
        Some(ContextValue::String(name)) => vec![name.as_str()],
        Some(ContextValue::Strings(names)) => names.iter().map(String::as_str).collect(),
        _ => Vec::new(),
    };
    let similar: Vec<String> = names(ContextKind::SuggestedArg).iter().map(|name| format!("'{name}'")).collect();
    let message = match similar.as_slice() {
        [] => message.to_owned(),
        [one] => format!("{message}\n\n  a similar argument exists: {one}"),
        _ => format!("{message}\n\n  similar arguments exist: {}", similar.join(", ")),
    };
    let invalid = names(ContextKind::InvalidArg);
    let conflicting: Vec<&str> = invalid.iter().copied().chain(names(ContextKind::PriorArg)).collect();
    let has_selector = conflicting.iter().any(|name| name.starts_with("[SELECTOR]"));
    match error.kind() {
        ErrorKind::ArgumentConflict if conflicting.iter().any(|name| name.starts_with("--module")) && has_selector => {
            format!(
                "{message}\n--module is the selector of the run. Give a class or a package with --filter: --module <module> \
                 --filter <FQN|package>"
            )
        }
        ErrorKind::ArgumentConflict if conflicting.iter().any(|name| name.starts_with("--lane")) && has_selector => {
            format!("{message}\nA selector and --lane are mutually exclusive")
        }
        ErrorKind::ArgumentConflict
            if !conflicting.is_empty()
                && conflicting
                    .iter()
                    .all(|name| name.starts_with("--filter") || name.starts_with("--test_filter")) =>
        {
            format!(
                "{message}\n--filter takes one class, one Class#method or one package. Pass several classes as selectors, \
                 bt <Class> <Class>..., or give the package of the classes: --filter <package>"
            )
        }
        _ => message,
    }
}

#[cfg(test)]
mod tests;
