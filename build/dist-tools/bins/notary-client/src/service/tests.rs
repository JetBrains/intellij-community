use std::time::Duration;

use serde_json::{Value, json};

use crate::test_support::{CONTENT, Fake, SECRETS, Script, error, new_submission, ok};

const WAIT: Duration = Duration::from_hours(5);

#[test]
fn the_requests_have_the_form_of_the_api() {
    let fake = Fake::start(Script::default());
    fake.notarize(WAIT).unwrap();
    let requests = fake.server.requests();
    let sent: Vec<String> = requests
        .iter()
        .map(|request| format!("{} {}", request.method, request.path))
        .collect();
    assert_eq!(
        sent,
        [
            "POST /notary/v2/submissions",
            "PUT /storage/prod/id-1",
            "GET /notary/v2/submissions/id-1",
            "GET /notary/v2/submissions/id-1",
            "GET /notary/v2/submissions/id-1/logs",
            "GET /log",
        ]
    );

    let digest = "c8d18c54d108f4f0237eb4e1c4473cfd3dbd267afe97c2d967003bda0f546e08";
    let body: Value = serde_json::from_slice(&requests[0].body).unwrap();
    assert_eq!(body, json!({"submissionName": "probe.zip", "sha256": digest, "notifications": []}));
    assert_eq!(requests[0].header("content-type"), Some("application/json"));

    assert_eq!(requests[1].body, CONTENT);
    assert_eq!(requests[1].header("content-length"), Some("11"));
    assert_eq!(requests[1].header("transfer-encoding"), None);
    assert_eq!(requests[1].header("x-amz-content-sha256"), Some(digest));
    assert_eq!(requests[1].header("x-amz-security-token"), Some(SECRETS[1]));

    for (index, request) in requests.iter().enumerate() {
        let authorization = request.header("authorization").unwrap_or_default();
        let expected = match index {
            1 => "AWS4-HMAC-SHA256 Credential=AKID/",
            5 => "",
            _ => "Bearer ",
        };
        assert!(
            authorization.starts_with(expected) && authorization.is_empty() == expected.is_empty(),
            "{index}"
        );
    }
}

#[test]
fn an_error_of_the_api_states_its_detail() {
    let fake = Fake::start(Script {
        submit: vec![error(403, "The agreement is not signed")],
        ..Script::default()
    });
    assert_eq!(
        fake.failure(WAIT),
        "cannot create the submission: status 403 Forbidden: THE_CODE The agreement is not signed"
    );
    assert_eq!(fake.server.requests().len(), 1);
}

#[test]
fn an_unexpected_answer_is_not_repeated_in_the_error() {
    let fake = Fake::start(Script {
        submit: vec![ok(&format!(r#"{{"data":{{"secret":"{}"}}}}"#, SECRETS[0]))],
        ..Script::default()
    });
    assert_eq!(
        fake.failure(WAIT),
        "cannot create the submission: the notary service returned an unexpected answer"
    );
}

#[test]
fn a_submission_identifier_that_changes_the_url_is_refused() {
    let fake = Fake::start(Script {
        submit: vec![ok(&new_submission("../id", "bucket"))],
        ..Script::default()
    });
    assert_eq!(
        fake.failure(WAIT),
        "cannot create the submission: the notary service returned the submission identifier \"../id\""
    );
}

#[test]
fn a_refused_upload_states_only_the_code_of_the_storage() {
    let answer = format!("<Error><Code>AccessDenied</Code><Token>{}</Token></Error>", SECRETS[1]);
    let fake = Fake::start(Script {
        upload: vec![(403, answer)],
        ..Script::default()
    });
    assert_eq!(
        fake.failure(WAIT),
        "the submission id-1: cannot upload the file: status 403 Forbidden: AccessDenied"
    );
}
