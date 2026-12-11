//! The run secret: its stdin, its removal and its refusal in the report.

use pretty_assertions::assert_eq;

use super::*;

// --- the run secrets ---------------------------------------------------------------------------------------------

const SECRET: &str = "central-login-export-0123456789abcdef";

/// One `--test-env AIR_LIVE_CENTRAL_LOGIN=@<file>`, read the way `run` reads it.
fn login_secret(directory: &Path) -> RunSecrets {
    let path = directory.join("login");
    std::fs::write(&path, format!("{SECRET}\n")).unwrap();
    let file = RunSecretFile {
        name: "AIR_LIVE_CENTRAL_LOGIN".to_owned(),
        source: SecretSource::File(path),
    };
    RunSecrets::read(&[file], &ScriptedStdin::default()).unwrap()
}

/// The guest line that writes the secret file, and the one that removes it, as positions in the channel's calls.
fn secret_write_and_removal(fixture: &Fixture) -> (usize, usize) {
    let directory = &fixture.settings.vm_run_secrets;
    let lines = fixture.channel().lines();
    let position = |fragment: &str| {
        lines
            .iter()
            .position(|line| line.contains(fragment))
            .unwrap_or_else(|| panic!("no {fragment:?} in {lines:#?}"))
    };
    let made = position(&format!(
        "umask 077 && /bin/mkdir -p \"$1\" && /bin/chmod 700 \"$1\" sh {directory}"
    ));
    let written = position(&format!("umask 077 && exec cat > \"$1\" sh {directory}/AIR_LIVE_CENTRAL_LOGIN"));
    let removed = position(&format!("/bin/rm -f -- {directory}/AIR_LIVE_CENTRAL_LOGIN"));
    assert!(made < written && written < removed, "{lines:#?}");
    // The removal outlives an interrupt: the service would signal a child it spawned after the first signal.
    assert!(fixture.channel().calls()[removed].options.survives_interrupt(), "{lines:#?}");
    (written, removed)
}

// The secret reaches the guest on stdin only, before the run, and is removed after it; no argv carries it.
#[tokio::test]
async fn a_run_secret_travels_on_stdin_and_is_removed_after_the_run() {
    let (fixture, _, _) = iteration_fixture("it-60").await;
    let directory = tempfile::tempdir().unwrap();
    let attempt = run_iteration_with(&fixture, &Ctx::background(), false, &login_secret(directory.path())).await;
    assert_eq!(report_of(&attempt).status, Status::Passed);
    assert!(fixture.daemon.saw_request("POST /run"));
    let (written, _) = secret_write_and_removal(&fixture);
    let calls = fixture.channel().calls();
    assert_eq!(calls[written].options.stdin.as_deref(), Some(format!("{SECRET}\n").as_bytes()));
    for call in &calls {
        assert!(!call.line().contains(SECRET), "{}", call.line());
    }
    let said = fixture.stdout.text() + &fixture.stderr.text();
    assert!(said.contains("run secrets: AIR_LIVE_CENTRAL_LOGIN"), "{said}");
    assert!(!said.contains(SECRET), "{said}");
    assert!(
        !said.contains(&directory.path().display().to_string()),
        "the phase line names no file: {said}"
    );
}

// A run that fails still removes the secret: here the stream ends before it names its iteration.
#[tokio::test]
async fn a_failed_run_still_removes_its_secret() {
    let (fixture, _, _) = iteration_fixture("it-61").await;
    fixture.script_run(Vec::new());
    let directory = tempfile::tempdir().unwrap();
    let attempt = run_iteration_with(&fixture, &Ctx::background(), false, &login_secret(directory.path())).await;
    assert_eq!(error_of(&attempt).code, "daemon_run_failed");
    secret_write_and_removal(&fixture);
}

// An interrupt after the write still removes the secret, under a context the interrupt does not cancel.
#[tokio::test]
async fn an_interrupted_run_still_removes_its_secret() {
    let (fixture, _, _) = iteration_fixture("it-62").await;
    let token = CancellationToken::new();
    let cancel = token.clone();
    fixture.on(
        "sh",
        handler(move |argv, _| {
            if argv.iter().any(|word| word.contains("exec cat")) {
                cancel.cancel();
            }
            Ok(avl_host_testkit::said(""))
        }),
    );
    let directory = tempfile::tempdir().unwrap();
    let attempt = run_iteration_with(&fixture, &Ctx::new(token), false, &login_secret(directory.path())).await;
    assert_eq!(error_of(&attempt).code, "run_interrupted");
    secret_write_and_removal(&fixture);
}

// A secret that reaches a fetched artifact refuses the run, green or not, and the artifact is moved aside.
#[tokio::test]
async fn a_secret_in_the_report_refuses_the_run_and_withholds_the_report() {
    let (fixture, _, _) = iteration_fixture("it-63").await;
    let leaked: Vec<String> = passing_run_lines("it-63")
        .into_iter()
        .map(|line| line.replace("\"works\"", &format!("\"{SECRET}\"")))
        .collect();
    fixture.script_run(leaked);
    let directory = tempfile::tempdir().unwrap();
    let attempt = run_iteration_with(&fixture, &Ctx::background(), false, &login_secret(directory.path())).await;
    let error = error_of(&attempt);
    assert_eq!((error.code.as_ref(), error.exit), ("secret_in_artifact", Exit::FAILURE));
    assert!(attempt.report.is_none(), "a report that holds a secret is not answered");
    assert!(error.message.contains("AIR_LIVE_CENTRAL_LOGIN"), "{}", error.message);
    let rendered = format!("{} {:?}", error.message, error.details());
    assert!(!rendered.contains(SECRET), "{rendered}");
    let withheld = fixture.settings.worker_dir(&fixture.worker).join("withheld");
    let moved: Vec<_> = std::fs::read_dir(&withheld).unwrap().map(|entry| entry.unwrap().path()).collect();
    assert_eq!(moved.len(), 1, "{moved:?}");
    assert!(moved[0].to_string_lossy().ends_with("-it-63.json"), "{}", moved[0].display());
    secret_write_and_removal(&fixture);
}

// Without a secret nothing is written, removed or scanned: `shard` and `flake` pass none.
#[tokio::test]
async fn no_secret_touches_no_secret_directory() {
    let (fixture, _, _) = iteration_fixture("it-64").await;
    let attempt = run_warm_iteration(&fixture, false).await;
    report_of(&attempt);
    let directory = &fixture.settings.vm_run_secrets;
    assert_eq!(fixture.channel().calls_containing(directory), Vec::<String>::new());
}
