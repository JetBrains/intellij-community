//! `bt ci-plan`: the number of test jobs of a TeamCity build, from the CPUs and the memory of its agent.
//!
//! The TeamCity runner starts Bazel itself, because it imports the tests of the run. So this command runs in a step before
//! it, and sets the parameter that holds the flags of the test step.

use std::path::Path;

use bt_core::lanes::{LOCAL_TEST_JOBS_FLAG, default_local_test_jobs};
use bt_core::{Refusal, Runtime, exit, fail_infra, team_city};

use crate::execute::Outcome;
use crate::options::CiPlanArgs;

/// The jobs of an agent with little memory, or of unknown memory. Two test JVMs fit into each agent of a test build.
const MIN_JOBS: usize = 2;

/// The memory that the test jobs leave to the system, the TeamCity agent, the Bazel server and its build actions. The
/// Bazel server alone takes up to 9 GiB for some seconds, and 5 GiB for most of a build of `//plugins/air/...`.
const RESERVED_MIB: usize = 8 * 1024;

/// The memory of one test JVM with `-Xmx2g`: its heap, its metaspace, its code cache and its native memory.
const TEST_JOB_MIB: usize = 2816;

/// Answers the message that sets `args.parameter` to the `--local_test_jobs` of this agent.
pub(crate) fn execute_ci_plan(args: &CiPlanArgs, runtime: &dyn Runtime) -> Result<Outcome, Refusal> {
    let cpus = runtime.host_cpus();
    let memory_mib = memory_mib(runtime);
    let jobs = test_jobs(cpus, memory_mib);

    let known = |value: Option<usize>, unit: &str| value.map_or_else(|| format!("unknown {unit}"), |value| format!("{value} {unit}"));
    let mut text = format!(
        "{jobs} test jobs: {}, {}\n",
        known(cpus, "CPUs"),
        known(memory_mib, "MiB of memory")
    )
    .into_bytes();
    team_city::set_parameter(&mut text, &args.parameter, &format!("{LOCAL_TEST_JOBS_FLAG}={jobs}"))
        .map_err(|error| fail_infra(format!("cannot write the message of TeamCity: {error}")))?;
    Ok(Outcome {
        exit_code: exit::GREEN,
        text: String::from_utf8_lossy(&text).trim_end().to_owned(),
        json: None,
    })
}

/// The jobs that the CPUs and the memory both allow, but at least [`MIN_JOBS`].
fn test_jobs(cpus: Option<usize>, memory_mib: Option<usize>) -> usize {
    let (Some(cpus), Some(memory_mib)) = (cpus, memory_mib) else {
        return MIN_JOBS;
    };
    let in_memory = memory_mib.saturating_sub(RESERVED_MIB) / TEST_JOB_MIB;
    default_local_test_jobs(cpus).min(in_memory).max(MIN_JOBS)
}

/// The physical memory of a Linux host in MiB, or `None` when `/proc/meminfo` does not name it.
fn memory_mib(runtime: &dyn Runtime) -> Option<usize> {
    let meminfo = runtime.read_text_file(Path::new("/proc/meminfo")).ok()?;
    let total = meminfo.lines().find_map(|line| line.strip_prefix("MemTotal:"))?;
    let kib: usize = total.trim().strip_suffix("kB")?.trim().parse().ok()?;
    Some(kib / 1024)
}

#[cfg(test)]
mod tests;
