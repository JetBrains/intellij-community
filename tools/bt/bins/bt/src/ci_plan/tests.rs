use bt_core::fake::FakeRuntime;
use pretty_assertions::assert_eq;

use super::*;

/// An agent with `cpus` and the text of its `/proc/meminfo`.
fn agent(cpus: Option<usize>, meminfo: Option<&str>) -> FakeRuntime {
    let fake = FakeRuntime::new([]);
    fake.state().host_cpus = cpus;
    if let Some(meminfo) = meminfo {
        fake.put_absolute("/proc/meminfo", meminfo);
    }
    fake
}

fn plan(fake: &FakeRuntime) -> String {
    let outcome = crate::execute::execute(["ci-plan", "--parameter", "testFlags"], fake).unwrap();
    assert_eq!(outcome.exit_code, exit::GREEN);
    outcome.text
}

#[test]
fn an_agent_with_enough_memory_gets_the_jobs_of_its_cpus() {
    let fake = agent(Some(4), Some("MemTotal:       32309248 kB\nMemFree:          1024 kB\n"));
    assert_eq!(
        plan(&fake),
        "3 test jobs: 4 CPUs, 31552 MiB of memory\n##teamcity[setParameter name='testFlags' value='--local_test_jobs=3']"
    );
}

#[test]
fn an_agent_whose_memory_is_unknown_keeps_two_jobs() {
    assert_eq!(
        plan(&agent(Some(4), None)),
        "2 test jobs: 4 CPUs, unknown MiB of memory\n##teamcity[setParameter name='testFlags' value='--local_test_jobs=2']"
    );
    assert_eq!(memory_mib(&agent(None, Some("MemTotal: many kB\n"))), None);
}

#[test]
fn the_memory_limits_the_jobs_and_two_jobs_always_run() {
    for (cpus, memory_mib, expected) in [
        (4, 9_000, 2),
        // the agents with 16 GiB of memory: two test JVMs and the Bazel server take up to 13 GiB of it
        (4, 15_788, 2),
        (4, 31_552, 3),
        (2, 31_552, 2),
        (16, 31_552, 8),
        (16, 128_000, 12),
    ] {
        assert_eq!(test_jobs(Some(cpus), Some(memory_mib)), expected, "{cpus} CPUs, {memory_mib} MiB");
    }
    assert_eq!(test_jobs(None, Some(31_552)), 2);
}
