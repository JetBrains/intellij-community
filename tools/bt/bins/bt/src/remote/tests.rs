use std::ffi::OsString;

use pretty_assertions::assert_eq;

use super::fake::{FakeLink, RecordedRun, host_refused};
use super::*;
use crate::execute::execute_with;
use bt_core::fake::{FakeRuntime, REPO_ROOT, area_files, refusal};
use bt_core::result::RunStatus;

const COMMIT: &str = "0123456789abcdef0123456789abcdef01234567";

/// A green payload as the host writes it with `--json`.
const PAYLOAD: &str = r#"{"status":"PASS","exitCode":0,"durationMs":5,"cachedTargets":0,"ranTargets":1,"targets":[],"failures":[],"flaky":[],"shardTimeouts":[],"errors":[],"shardAdvice":[],"degraded":false}"#;

/// An ultimate checkout with `bt.json`.
fn checkout() -> FakeRuntime {
    let fake = FakeRuntime::new([("community/MODULE.bazel", "")]);
    for (path, text) in area_files() {
        fake.put(&path, &text);
    }
    fake
}

/// HEAD of the fake checkout.
const HEAD: &str = "89abcdef0123456789abcdef0123456789abcdef";

/// A link whose run ends with `code`, `stdout` and the fetched files.
fn link_ending(code: i32, stdout: &str, fetched: &[&str]) -> FakeLink {
    link_answering(HostOutcome {
        code,
        stdout: stdout.to_owned(),
        fetched: fetched.iter().map(|path| (*path).to_owned()).collect(),
    })
}

fn link_answering(ran: HostOutcome) -> FakeLink {
    let link = FakeLink::default();
    link.answer_run(Ok(ran));
    link
}

fn outcome(argv: &[&str], fake: &FakeRuntime, link: &FakeLink) -> Outcome {
    execute_with(argv, fake, link).unwrap_or_else(|failure| panic!("{argv:?} refused: {failure:?}"))
}

#[test]
fn the_flags_of_the_host_stay_here_and_the_rest_goes_to_the_host() {
    let argv: Vec<OsString> = ["--host", "studio", "FooTest", "--json", "--", "--host", "x"]
        .into_iter()
        .map(OsString::from)
        .collect();
    assert_eq!(host_args(&argv), ["FooTest", "--json", "--", "--host", "x"]);

    let after: Vec<OsString> = ["--lane", "fast", "--host=studio"].into_iter().map(OsString::from).collect();
    assert_eq!(host_args(&after), ["--lane", "fast"]);
}

/// Each code of bt keeps its meaning; an interrupt, a refusal of brd-host and an unknown code are infrastructure.
#[test]
fn the_exit_code_of_the_host_maps_one_to_one() {
    for code in [0, 2, 3, 4, 5, 6] {
        assert_eq!(i32::from(local_exit(code)), code);
    }
    for code in [1, 7, 75, 130, 255, -1] {
        assert_eq!(local_exit(code), exit::INFRA, "{code}");
    }
}

#[test]
fn a_run_goes_to_brd_host_with_the_wrapper_and_answers_its_payload() {
    let fake = checkout();
    let link = link_ending(0, &format!("{PAYLOAD}\n"), &[]);
    let answer = outcome(&["AgentLaunchTokensTest", "--host", "studio", "--json"], &fake, &link);
    assert_eq!(answer.exit_code, exit::GREEN);
    assert_eq!(answer.json.map(|payload| payload.ran_targets), Some(1));
    assert_eq!(answer.text, "");
    assert_eq!(
        link.runs(),
        [RecordedRun {
            alias: "studio".to_owned(),
            checkout: REPO_ROOT.into(),
            command: ["./community/tools/bt.cmd", "AgentLaunchTokensTest", "--json"]
                .map(str::to_owned)
                .to_vec(),
            fetch: vec!["out/bt-runs".to_owned()],
        }]
    );
    assert!(
        fake.spawned().is_empty(),
        "bt starts no child of its runtime for a run: {:#?}",
        fake.spawned()
    );
    assert_eq!(fake.state().stderr, ["> studio: bt AgentLaunchTokensTest --json"]);
}

/// brd-host writes the steps of the run to the stderr itself, so bt adds no line of them. Under `--json` the stdout
/// stays the one payload of the host.
#[test]
fn the_payload_stays_alone_on_the_stdout() {
    let fake = checkout();
    let link = link_ending(0, &format!("{PAYLOAD}\n"), &[]);
    let answer = execute_with(["AgentLaunchTokensTest", "--host", "studio", "--json"], &fake, &link);
    assert_eq!(fake.state().stderr, ["> studio: bt AgentLaunchTokensTest --json"]);
    let (mut stdout, mut stderr) = (Vec::new(), Vec::new());
    assert_eq!(crate::cli::report(answer, &mut stdout, &mut stderr), exit::GREEN);
    let stdout = String::from_utf8(stdout).expect("UTF-8");
    assert_eq!(stdout.lines().count(), 1, "{stdout}");
    assert_eq!(
        serde_json::from_str::<serde_json::Value>(&stdout).expect("one JSON payload"),
        serde_json::from_str::<serde_json::Value>(PAYLOAD).expect("the payload of the host")
    );
    assert!(stderr.is_empty(), "{}", String::from_utf8_lossy(&stderr));
}

/// A failed run answers the code of the host, and its kept logs that came back are named once per run directory.
#[test]
fn a_failed_run_answers_the_host_code_and_names_the_copied_logs() {
    let digest = "FAIL  1 of 3 tests failed\nkept   out/bt-runs/0000000002000  (the logs of each failed shard)\n";
    let fake = checkout();
    let link = link_ending(
        3,
        digest,
        &[
            "out/bt-runs/0000000002000/shard-1/idea.log",
            "out/bt-runs/0000000002000/shard-2/idea.log",
        ],
    );
    let answer = outcome(&["--host", "studio", "FooTest"], &fake, &link);
    assert_eq!(answer.exit_code, exit::TEST_FAILED);
    assert!(answer.text.starts_with("FAIL  1 of 3"), "{}", answer.text);
    let local = format!("{REPO_ROOT}/out/bt-runs/0000000002000");
    assert!(
        answer.text.ends_with(&format!(
            "kept   out/bt-runs/0000000002000  (the logs of each failed shard)\ncopied {local}  (the kept logs of the run on studio)"
        )),
        "{}",
        answer.text
    );
}

/// A refusal on the host writes no digest: the host printed it on the stderr, and the code stays the host's.
#[test]
fn a_refusal_on_the_host_keeps_its_code() {
    let fake = checkout();
    let link = link_ending(2, "", &[]);
    let failure = refusal(execute_with(["--host", "studio", "--json", "NoSuchTest"], &fake, &link));
    assert_eq!((failure.code.as_ref(), failure.exit), ("host_run_failed", exit::USAGE));
}

/// A refusal of brd-host keeps its code under `host_`, and its details give the exit code of brd-host. Each refusal is
/// infrastructure.
#[test]
fn a_refusal_of_brd_host_maps_by_its_meaning() {
    let fake = checkout();
    let link = FakeLink::default();
    link.answer_run(Err(host_refused("unreachable", "no address of studio answers")));
    let failure = refusal(execute_with(["--host", "studio", "--lane", "fast"], &fake, &link));
    assert_eq!((failure.code.as_ref(), failure.exit), ("host_unreachable", exit::INFRA));
    assert_eq!(failure.message, "bt --host studio: no address of studio answers");
    assert_eq!(failure.details_json_text(), Some(r#"{"brd_host_exit":75}"#));

    for code in ["untrusted", "lease_failed", code::NOT_INSTALLED] {
        let link = FakeLink::default();
        link.answer_run(Err(host_refused(code, "said")));
        let failure = refusal(execute_with(["--host", "studio", "--lane", "fast"], &fake, &link));
        assert_eq!(
            (failure.code.as_ref(), failure.exit),
            (format!("host_{code}").as_str(), exit::INFRA)
        );
    }

    let link = FakeLink::default();
    link.answer_run(Err(HostRefusal::new("fetch_failed", 255, "2 files did not come")));
    let failure = refusal(execute_with(["--host", "studio", "--lane", "fast"], &fake, &link));
    assert_eq!((failure.code.as_ref(), failure.exit), ("host_fetch_failed", exit::INFRA));
    assert_eq!(failure.details_json_text(), Some(r#"{"brd_host_exit":255}"#));
}

/// `heavy_timeout` and `superseded` exit 75, as a refusal before the start does, but their run belongs on the host: bt
/// passes them on and runs nothing locally.
#[test]
fn a_refusal_with_the_exit_not_run_never_runs_the_command_here() {
    for code in ["heavy_timeout", "superseded"] {
        let fake = checkout();
        let link = FakeLink::default();
        link.answer_run(Err(host_refused(code, "said")));
        let failure = refusal(execute_with(["--host", "studio", "FooTest"], &fake, &link));
        assert_eq!(
            (failure.code.as_ref(), failure.exit),
            (format!("host_{code}").as_str(), exit::INFRA)
        );
        assert_eq!(link.calls(), ["run studio"], "{code}: one run, and on the host");
        assert!(fake.spawned().is_empty(), "{code}: bt ran something here: {:#?}", fake.spawned());
    }
}

#[test]
fn host_without_a_selector_is_a_usage_failure() {
    let fake = checkout();
    let link = FakeLink::default();
    let failure = refusal(execute_with(["--host", "studio"], &fake, &link));
    assert_eq!(failure.exit, exit::USAGE);
    assert_eq!(link.calls(), Vec::<String>::new());
}

/// A second Ctrl+C stops the follow. bt leaves by its own infrastructure code, and under `--json` it still writes one
/// payload, which says that the run said nothing about the tests.
#[test]
fn a_second_ctrl_c_is_infrastructure_with_a_json_payload() {
    let fake = checkout();
    let link = FakeLink::default();
    link.answer_run(Err(HostRefusal::new(
        code::INTERRUPTED,
        130,
        "a second Ctrl+C stopped the follow of the run 1-2",
    )));
    let answer = outcome(&["--host", "studio", "--json", "FooTest"], &fake, &link);
    assert_eq!(answer.exit_code, exit::INFRA);
    let payload = answer.json.expect("a payload");
    assert_eq!((payload.status, payload.exit_code), (RunStatus::Infra, exit::INFRA));
    assert_eq!(
        payload.errors,
        ["bt --host studio: a second Ctrl+C stopped the follow of the run 1-2"]
    );

    let failure = refusal(execute_with(["--host", "studio", "FooTest"], &fake, &link));
    assert_eq!((failure.code.as_ref(), failure.exit), ("host_interrupted", exit::INFRA));
}

/// A build on the host runs `bt build` there with the patterns of the local command.
#[test]
fn a_build_on_a_host_runs_bt_build_there() {
    let fake = checkout();
    let link = link_ending(0, "BUILD OK  //plugins/sample/...  3.0s\n", &[]);
    outcome(&["build", "//plugins/sample/...", "--host", "studio"], &fake, &link);
    assert_eq!(
        link.runs()[0].command,
        ["./community/tools/bt.cmd", "build", "//plugins/sample/..."]
    );
}

#[test]
fn a_host_behind_names_its_own_code() {
    let fake = checkout();
    let link = FakeLink::default();
    link.answer_run(Err(host_refused("behind", "studio has none of the commits near HEAD")));
    let failure = refusal(execute_with(["--host", "studio", "FooTest"], &fake, &link));
    assert_eq!((failure.code.as_ref(), failure.exit), ("host_behind", exit::INFRA));
}

/// A revision names another commit in a host slot, so an `--affected` run names the merge base of this checkout in
/// place of the base of the caller, before the arguments of bazel.
#[test]
fn an_affected_run_names_the_merge_base_of_the_client_to_the_host() {
    let fake = checkout();
    fake.set_changed("master", HEAD, &[]);
    fake.set_changed("HEAD", COMMIT, &[]);
    let link = link_ending(0, "PASS  1 test\n", &[]);
    outcome(
        &["--host", "studio", "--lane", "fast", "--affected", "--", "--config=x"],
        &fake,
        &link,
    );
    outcome(
        &["--host", "studio", "--lane", "fast", "--affected", "--base", "HEAD"],
        &fake,
        &link,
    );
    outcome(
        &["--host", "studio", "--lane", "fast", "--affected", "--base=HEAD", "--verbose"],
        &fake,
        &link,
    );
    let commands: Vec<Vec<String>> = link.runs().into_iter().map(|run| run.command).collect();
    assert_eq!(
        commands,
        [
            vec![
                "./community/tools/bt.cmd",
                "--lane",
                "fast",
                "--affected",
                "--base",
                HEAD,
                "--",
                "--config=x"
            ],
            vec!["./community/tools/bt.cmd", "--lane", "fast", "--affected", "--base", COMMIT],
            vec![
                "./community/tools/bt.cmd",
                "--lane",
                "fast",
                "--affected",
                "--verbose",
                "--base",
                COMMIT
            ],
        ]
        .map(|command| command.into_iter().map(str::to_owned).collect::<Vec<_>>())
    );
    let refused = refusal(execute_with(
        ["--host", "studio", "--lane", "fast", "--affected", "--base", "gone"],
        &fake,
        &link,
    ));
    assert_eq!(refused.exit, exit::USAGE, "{}", refused.message);
}

/// A `--changed` run names the merge base of this checkout to the host, as an `--affected` run does.
#[test]
fn a_changed_run_names_the_merge_base_of_the_client_to_the_host() {
    let fake = checkout();
    fake.set_changed("master", HEAD, &[]);
    let link = link_ending(0, "PASS  1 test\n", &[]);
    outcome(&["--host", "studio", "--changed"], &fake, &link);
    let commands: Vec<Vec<String>> = link.runs().into_iter().map(|run| run.command).collect();
    assert_eq!(
        commands,
        [vec!["./community/tools/bt.cmd", "--changed", "--base", HEAD]]
            .map(|command| command.into_iter().map(str::to_owned).collect::<Vec<_>>())
    );
}
