use std::time::Duration;

use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;

use crate::service::{Failure, TaskState};
use crate::test_support::{Fake, Script};

/// The service allocates the buffer of a whole part for an upload without a length.
#[test]
fn an_upload_states_its_length() {
    for content in [b"unsigned content".as_slice(), b""] {
        let fake = Fake::start(Script::default());
        let mut service = fake.service();
        service.login().unwrap();
        let task = service.put_task(&fake.upload_request(content), Duration::from_mins(30)).unwrap();
        assert_eq!(task.id, "task-1");
        assert_eq!(task.state, TaskState::Pending);

        let requests = fake.server.requests();
        let upload = requests.last().unwrap();
        assert_eq!(upload.method, "POST");
        assert_eq!(upload.header("content-length"), Some(content.len().to_string().as_str()));
        assert_eq!(upload.header("transfer-encoding"), None);
        assert_eq!(upload.header("content-type"), Some("application/x-exe"));
        assert_eq!(upload.header("authorization"), Some("Bearer access-1"));
        assert_eq!(upload.body, content);
    }
}

#[test]
fn a_login_sends_the_account() {
    let fake = Fake::start(Script::default());
    fake.service().login().unwrap();
    let requests = fake.server.requests();
    let header = requests[0].header("authorization").unwrap().strip_prefix("Basic ").unwrap();
    assert_eq!(BASE64_STANDARD.decode(header).unwrap(), b"robot:account-secret");
}

/// Go decodes `+` of a query as a space, so Base64 text needs an escape.
#[test]
fn an_upload_encodes_its_parameters() {
    let fake = Fake::start(Script::default());
    let mut request = fake.upload_request(b"content");
    request.name = "my file.exe".to_owned();
    request.extensions = vec![
        ("mac_codesign_identity".to_owned(), "2ZEFAR8TH3".to_owned()),
        ("mac_codesign_entitlements".to_owned(), "H4sI+a/b==".to_owned()),
    ];
    let mut service = fake.service();
    service.login().unwrap();
    service.put_task(&request, Duration::from_millis(1500)).unwrap();
    assert_eq!(
        fake.server.requests().last().unwrap().query,
        "name=my%20file.exe&max_wait_seconds=2&mac_codesign_identity=2ZEFAR8TH3&mac_codesign_entitlements=H4sI%2Ba%2Fb%3D%3D"
    );
}

#[test]
fn a_gpg_key_selects_the_address_of_the_gpg_signatures() {
    let fake = Fake::start(Script::default());
    let mut request = fake.upload_request(b"content");
    let mut service = fake.service();
    service.login().unwrap();
    service.put_task(&request, Duration::from_mins(1)).unwrap();
    request.extensions = vec![("gpg-key-identity".to_owned(), "B46D".to_owned())];
    service.put_task(&request, Duration::from_mins(1)).unwrap();

    let requests = fake.server.requests();
    let uploads: Vec<_> = requests
        .iter()
        .filter(|request| request.method == "POST")
        .map(|request| request.path.as_str())
        .collect();
    assert_eq!(uploads, ["/api/v1/put-task", "/api/v1/gpg/put-task"]);
}

#[test]
fn an_expired_access_token_is_renewed_once() {
    let fake = Fake::start(Script {
        poll: vec![(401, "token is expired".to_owned())],
        ..Script::default()
    });
    let mut service = fake.service();
    service.login().unwrap();
    let Err(Failure::Permanent(error)) = service.get_task("task-1") else {
        panic!("the second 401 is final");
    };
    assert_eq!(
        format!("{error:#}"),
        "cannot read the task state: status 401 Unauthorized: token is expired"
    );
    assert_eq!(fake.count("/auth"), 2);
    let requests = fake.server.requests();
    let tokens: Vec<_> = requests
        .iter()
        .filter(|request| request.path.starts_with("/api"))
        .map(|request| request.header("authorization").unwrap())
        .collect();
    assert_eq!(tokens, ["Bearer access-1", "Bearer access-2"]);
}

#[test]
fn a_task_identifier_that_changes_the_url_is_refused() {
    let fake = Fake::start(Script {
        upload: vec![(200, r#"{"id":"../auth","state":0}"#.to_owned())],
        ..Script::default()
    });
    let result = fake.service().put_task(&fake.upload_request(b"content"), Duration::from_mins(1));
    assert!(
        matches!(&result, Err(Failure::Permanent(error)) if error.to_string().contains("\"../auth\"")),
        "{result:?}"
    );
}

/// The download gets no access token: the link points to a storage, not to the service.
#[test]
fn a_download_sends_no_access_token() {
    let fake = Fake::start(Script::default());
    fake.service().download("task-1", &fake.dir.path().join("out")).unwrap();
    let requests = fake.server.requests();
    assert_eq!(requests.last().unwrap().path, "/storage/file");
    assert_eq!(requests.last().unwrap().header("authorization"), None);
}
