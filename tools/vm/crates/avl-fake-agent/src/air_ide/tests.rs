use std::ffi::OsStr;

use super::*;

#[cfg(unix)]
#[test]
fn a_run_that_exits_with_0_answers_its_output_and_another_answers_an_error_with_its_output() {
    use pretty_assertions::assert_eq;

    let shell = OsStr::new("sh");
    let script = |text: &str| ["-c".to_owned(), text.to_owned()];
    assert_eq!(
        run(shell, &script("printf '{\"viewId\":\"v1\"}'"), None),
        Outcome {
            is_error: false,
            text: r#"{"viewId":"v1"}"#.to_owned()
        }
    );
    let failed = run(shell, &script("echo refused >&2; echo partial; exit 2"), None);
    assert!(failed.is_error);
    assert!(
        failed.text.contains("refused") && failed.text.contains("partial"),
        "{}",
        failed.text
    );
}

#[test]
fn a_program_that_does_not_exist_answers_an_error() {
    let missing = run(OsStr::new("acp-fake-agent-no-such-program"), &["ui".to_owned()], None);
    assert!(missing.is_error);
    assert!(missing.text.contains("did not start"), "{}", missing.text);
}

#[cfg(unix)]
#[test]
fn a_run_starts_in_the_directory_that_it_is_given() {
    let name = format!("acp-fake-agent-air-ide-{}", std::process::id());
    let directory = std::env::temp_dir().join(&name);
    std::fs::create_dir_all(&directory).unwrap();
    let outcome = run(OsStr::new("sh"), &["-c".to_owned(), "pwd -P".to_owned()], Some(&directory));
    std::fs::remove_dir(&directory).unwrap();
    assert!(!outcome.is_error, "{}", outcome.text);
    assert!(outcome.text.trim_end().ends_with(&format!("/{name}")), "{}", outcome.text);
}

#[test]
fn the_session_directory_is_the_cwd_of_the_last_request_that_opens_a_session() {
    let directory = SessionDirectory::default();
    assert_eq!(directory.get(), None);
    directory.observe(r#"{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"cwd":"/ignored"}}"#);
    assert_eq!(directory.get(), None);
    directory.observe(r#"{"jsonrpc":"2.0","id":2,"method":"session/new","params":{"cwd":"/work/a","mcpServers":[]}}"#);
    assert_eq!(directory.get(), Some(PathBuf::from("/work/a")));
    directory.observe(r#"{"jsonrpc":"2.0","id":3,"method":"session/prompt","params":{"sessionId":"s","cwd":"/x"}}"#);
    assert_eq!(directory.get(), Some(PathBuf::from("/work/a")));
    directory.observe(r#"{"jsonrpc":"2.0","id":4,"method":"session/load","params":{"sessionId":"s","cwd":"/work/b"}}"#);
    assert_eq!(directory.get(), Some(PathBuf::from("/work/b")));
    directory.observe(r#"{"jsonrpc":"2.0","id":5,"result":{"sessionId":"session/new"}}"#);
    assert_eq!(directory.get(), Some(PathBuf::from("/work/b")));
}
