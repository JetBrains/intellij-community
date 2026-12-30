use std::time::Duration;

use super::check_and_digest;
use crate::storage::MAX_UPLOAD_SIZE;
use crate::test_support::{Fake, LOG, Script, error, ok, status};

const WAIT: Duration = Duration::from_hours(5);
const SUBMISSIONS: &str = "/notary/v2/submissions";
const UPLOAD: &str = "/storage/prod/id-1";

#[test]
fn an_accepted_file_gets_the_log() {
    let fake = Fake::start(Script::default());
    fake.notarize(WAIT).unwrap();
    let log = fake.log().unwrap();
    let expected = "{\n  \"logFormatVersion\": 1,\n  \"jobId\": \"id-1\",\n  \"status\": \"Accepted\",\n  \"issues\": null\n}\n";
    assert_eq!(log, expected);
    assert_eq!(fake.sleeps(), [60]);
}

#[test]
fn a_refused_file_is_an_error_with_the_log() {
    for refusal in ["Invalid", "Rejected"] {
        let fake = Fake::start(Script {
            poll: vec![ok(&status(refusal))],
            log: vec![ok(r#"{"issues":[{"path":"a.dylib","message":"The binary is not signed."}]}"#)],
            ..Script::default()
        });
        let text = fake.failure(WAIT);
        let start = format!("the submission id-1: Apple refused the file with the status {refusal}:\n{{");
        assert!(text.starts_with(&start), "{text}");
        assert!(text.contains("The binary is not signed."), "{text}");
        assert!(fake.log().unwrap().contains("a.dylib"));
    }
}

/// The refusal is the answer that the build needs, so a lost log does not hide it.
#[test]
fn a_refused_file_without_a_log_is_still_refused() {
    let fake = Fake::start(Script {
        poll: vec![ok(&status("Invalid"))],
        log: vec![(403, "no".to_owned())],
        ..Script::default()
    });
    let text = fake.failure(WAIT);
    assert!(text.contains("Apple refused the file with the status Invalid:"), "{text}");
    assert!(text.contains("cannot download the log: status 403 Forbidden"), "{text}");
    assert_eq!(fake.log(), None);
}

#[test]
fn a_wait_without_a_decision_ends() {
    let fake = Fake::start(Script {
        poll: vec![ok(&status("In Progress"))],
        ..Script::default()
    });
    assert_eq!(fake.failure(Duration::ZERO), "the submission id-1: Apple gave no decision in 0 s");
    assert_eq!(fake.log(), None);
}

#[test]
fn a_wait_that_ends_states_the_last_failed_poll() {
    let fake = Fake::start(Script {
        poll: vec![error(503, "busy")],
        ..Script::default()
    });
    assert_eq!(
        fake.failure(Duration::ZERO),
        "the submission id-1: Apple gave no decision in 0 s, and the last poll failed: \
         cannot read the submission status: status 503 Service Unavailable: THE_CODE busy"
    );
}

#[test]
fn a_transient_failure_repeats_only_its_step() {
    let fake = Fake::start(Script {
        submit: vec![error(500, "again"), ok(&crate::test_support::new_submission("id-1", "bucket"))],
        upload: vec![(503, String::new()), (500, String::new()), ok("")],
        ..Script::default()
    });
    fake.notarize(WAIT).unwrap();
    assert_eq!(fake.count(SUBMISSIONS), 2);
    assert_eq!(fake.count(UPLOAD), 3);
    assert_eq!(fake.sleeps(), [5, 5, 25, 60]);
}

#[test]
fn an_upload_that_never_succeeds_ends() {
    let fake = Fake::start(Script {
        upload: vec![(503, "<Error><Code>SlowDown</Code></Error>".to_owned())],
        ..Script::default()
    });
    assert_eq!(
        fake.failure(WAIT),
        "the submission id-1: service unavailable after 4 attempts: \
         cannot upload the file: status 503 Service Unavailable: SlowDown"
    );
    assert_eq!(fake.count(UPLOAD), 4);
    assert_eq!(fake.sleeps(), [5, 25, 125]);
}

#[test]
fn failed_polls_start_no_new_upload() {
    let mut poll = vec![error(500, "again"); 6];
    poll.extend(vec![error(401, "refused"); 4]);
    poll.push(ok(&status("In Progress")));
    poll.extend(vec![error(404, "refused"); 4]);
    poll.push(ok(&status("Accepted")));
    let polls = poll.len();
    let fake = Fake::start(Script { poll, ..Script::default() });
    fake.notarize(WAIT).unwrap();
    assert_eq!(fake.count(UPLOAD), 1);
    assert_eq!(fake.sleeps(), vec![60; polls - 1]);
}

#[test]
fn a_service_that_refuses_every_poll_ends_the_wait() {
    let fake = Fake::start(Script {
        poll: vec![error(403, "refused")],
        ..Script::default()
    });
    assert_eq!(
        fake.failure(WAIT),
        "the submission id-1: cannot read the submission status: status 403 Forbidden: THE_CODE refused"
    );
    assert_eq!(fake.sleeps(), [60; 4]);
}

#[test]
fn a_log_that_appears_late_is_read() {
    let fake = Fake::start(Script {
        log: vec![(404, String::new()), ok(LOG)],
        ..Script::default()
    });
    fake.notarize(WAIT).unwrap();
    assert!(fake.log().is_some());
    assert_eq!(fake.sleeps(), [60, 5]);
}

#[test]
fn a_file_above_the_limit_of_one_upload_is_refused() {
    let dir = testkit::TempDir::new();
    let path = dir.path().join("large.sit");
    // A sparse file.
    std::fs::File::create(&path).unwrap().set_len(MAX_UPLOAD_SIZE + 1).unwrap();
    testkit::require_error(
        check_and_digest(&path),
        "the file has 5368709121 bytes, and the tool uploads at most 5368709120",
    );
}

#[test]
fn the_digest_is_the_sha256_of_the_whole_file() {
    let dir = testkit::TempDir::new();
    let path = dir.path().join("a.sit");
    testkit::write_file(&path, "abc");
    assert_eq!(
        check_and_digest(&path).unwrap(),
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    );
}
