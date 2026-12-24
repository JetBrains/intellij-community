use std::time::Duration;

use codesign::is_transient_failure;

use crate::signing::next_pause;
use crate::test_support::{ACCOUNT_TOKEN, Fake, LINK_SECRET, SIGNED, Script, error, ok, task};

const LONG: Duration = Duration::from_mins(30);
const NO_WAIT: Duration = Duration::ZERO;

/// The error text, after the check that it states no secret.
fn failure(fake: &Fake, max_wait: Duration) -> String {
    let text = format!("{:#}", fake.sign(b"content", max_wait).unwrap_err());
    for secret in [ACCOUNT_TOKEN, "access-1", "access-2", LINK_SECRET, "link-secret"] {
        assert!(!text.contains(secret), "{text}");
    }
    assert_eq!(fake.outputs(), Vec::<String>::new());
    text
}

/// The service can rename the file. The caller reads the name that it sent.
#[test]
fn a_signed_file_keeps_its_name() {
    let fake = Fake::start(Script::default());
    fake.sign(b"content", LONG).unwrap();
    assert_eq!(fake.outputs(), ["probe.exe"]);
    assert_eq!(testkit::read_bytes(fake.dir.path().join("signed/probe.exe")), SIGNED);
    assert_eq!(*fake.sleeps.lock().unwrap(), [Duration::from_secs(1)]);
}

#[test]
fn an_upload_is_repeated_when_the_service_is_down() {
    let fake = Fake::start(Script {
        upload: vec![
            (502, "<html>502 Bad Gateway</html>".to_owned()),
            error(429, "slow down"),
            ok(&task(0)),
        ],
        poll: vec![ok(&task(2))],
        ..Script::default()
    });
    fake.sign(b"content", LONG).unwrap();
    assert_eq!(fake.count("/api/v1/put-task"), 3);
    assert_eq!(*fake.sleeps.lock().unwrap(), [Duration::from_secs(10), Duration::from_secs(20)]);
}

#[test]
fn an_upload_ends_after_three_attempts() {
    let fake = Fake::start(Script {
        upload: vec![error(503, "no pods")],
        ..Script::default()
    });
    let text = failure(&fake, LONG);
    assert_eq!(
        text,
        "service unavailable after 3 attempts: cannot upload the file: status 503 Service Unavailable: no pods"
    );
    assert!(is_transient_failure(&text));
    assert_eq!(fake.count("/api/v1/put-task"), 3);
}

#[test]
fn a_refused_request_is_not_repeated() {
    for status in [400, 401, 403, 404] {
        let refused = || vec![error(status, "refused")];
        for script in [
            Script {
                login: refused(),
                ..Script::default()
            },
            Script {
                upload: refused(),
                ..Script::default()
            },
        ] {
            let fake = Fake::start(script);
            let text = failure(&fake, LONG);
            assert!(text.contains(&format!("status {status} ")), "{text}");
            assert!(!is_transient_failure(&text), "{text}");
            assert!(fake.count("/auth") == 1 && fake.count("/api/v1/put-task") <= 1);
            assert!(fake.sleeps.lock().unwrap().is_empty());
        }
    }
}

/// Nothing listens on the port after the drop of the server.
#[test]
fn a_refused_connection_is_transient_for_the_caller() {
    let fake = Fake::start(Script::default());
    let mut service = fake.service();
    let request = fake.upload_request(b"content");
    let signed = fake.dir.path().join("signed");
    drop(fake.server);
    let timing = crate::signing::Timing {
        max_wait: LONG,
        sleep: &|_| {},
    };
    let text = format!("{:#}", crate::signing::sign(&mut service, &request, &signed, &timing).unwrap_err());
    assert!(is_transient_failure(&text), "{text}");
}

#[test]
fn a_failed_poll_starts_no_new_upload() {
    let fake = Fake::start(Script {
        poll: vec![
            error(502, "down"),
            error(400, "no database"),
            error(400, "no database"),
            ok(&task(1)),
            ok(&task(2)),
        ],
        ..Script::default()
    });
    fake.sign(b"content", LONG).unwrap();
    assert_eq!(fake.count("/api/v1/put-task"), 1);
    assert_eq!(fake.count("/api/v1/get-task/task-1"), 5);
}

#[test]
fn a_refused_poll_ends_the_wait_at_the_third_one() {
    let fake = Fake::start(Script {
        poll: vec![error(404, "no task")],
        ..Script::default()
    });
    assert_eq!(
        failure(&fake, LONG),
        "the signing task task-1: cannot read the task state: status 404 Not Found: no task"
    );
    assert_eq!(fake.count("/api/v1/get-task/task-1"), 3);
}

#[test]
fn a_failed_task_states_the_text_of_the_agent() {
    let fake = Fake::start(Script {
        poll: vec![ok(&task(3))],
        ..Script::default()
    });
    assert_eq!(failure(&fake, LONG), "the signing task task-1 failed: the agent text");
}

/// The caller must not upload the file again: the service was busy for the whole wait.
#[test]
fn the_end_of_the_wait_is_final_for_the_caller() {
    let fake = Fake::start(Script {
        poll: vec![error(503, "down")],
        ..Script::default()
    });
    let text = failure(&fake, NO_WAIT);
    assert_eq!(text, "the signing task task-1 did not end within 0 s, and 1 polls failed");
    assert!(!is_transient_failure(&text));
}

/// The storage repeats the link in the answer, so the error states the status alone.
#[test]
fn a_refused_download_leaves_no_file() {
    let fake = Fake::start(Script {
        poll: vec![ok(&task(2))],
        download: vec![(403, format!("<Error>{LINK_SECRET}</Error>"))],
        ..Script::default()
    });
    assert_eq!(failure(&fake, LONG), "cannot download the signed file: status 403 Forbidden");
    assert_eq!(fake.count("/storage/file"), 1);
}

#[test]
fn a_download_is_repeated_without_a_new_upload() {
    let fake = Fake::start(Script {
        poll: vec![ok(&task(2))],
        download: vec![error(503, "down"), ok("signed content")],
        ..Script::default()
    });
    fake.sign(b"content", LONG).unwrap();
    assert_eq!(fake.outputs(), ["probe.exe"]);
    assert_eq!(fake.count("/api/v1/put-task"), 1);
    assert_eq!(fake.count("/api/v1/get-artifact-url/task-1"), 2);
}

#[test]
fn a_broken_download_leaves_no_file() {
    let fake = Fake::start(Script {
        poll: vec![ok(&task(2))],
        missing: 10,
        ..Script::default()
    });
    let text = failure(&fake, LONG);
    assert!(
        text.starts_with("service unavailable after 3 attempts: cannot download the signed file: "),
        "{text}"
    );
}

#[test]
fn an_unexpected_answer_is_not_quoted() {
    let fake = Fake::start(Script {
        login: vec![ok(r#"{"token":["access-1"]}"#)],
        ..Script::default()
    });
    assert_eq!(failure(&fake, LONG), "cannot log in: the service returned an unexpected answer");
}

#[test]
fn a_pause_grows_with_the_spent_time() {
    let pause = |spent, previous| next_pause(Duration::from_secs(spent), Duration::from_secs(previous), LONG).as_secs_f64();
    assert!((pause(0, 0) - 1.0).abs() < f64::EPSILON);
    assert!((pause(60, 1) - 6.0).abs() < f64::EPSILON);
    assert!((pause(119, 12) - 12.0).abs() < f64::EPSILON);
    // The divisor doubles at 2 minutes, and the pause does not get shorter.
    assert!((pause(120, 12) - 12.0).abs() < f64::EPSILON);
    assert!((pause(420, 20) - 20.0).abs() < f64::EPSILON);
    assert!((pause(1200, 20) - 30.0).abs() < f64::EPSILON);
    // The last poll is at the end of the wait.
    assert!((pause(1795, 40) - 5.0).abs() < f64::EPSILON);
}
