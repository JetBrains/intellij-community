//! A fake of the notary service and of its storage, and the values that the tests of several modules share.

use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use aws_lc_rs::rand::SystemRandom;
use aws_lc_rs::signature::{ECDSA_P256_SHA256_FIXED_SIGNING, EcdsaKeyPair};
use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;
use testkit::http::{Answer, Request, Server};

use crate::api_key::ApiKey;
use crate::notarization::{Archive, Submission, Timing, submit, wait, wait_for_all};
use crate::service::Service;

/// The secrets of the answers, which no error can state.
pub(crate) const SECRETS: [&str; 3] = ["storage-secret", "session-secret", "X-Amz-Signature=link-secret"];
pub(crate) const CONTENT: &[u8] = b"the archive";
pub(crate) const LOG: &str = r#"{"logFormatVersion":1,"jobId":"id-1","status":"Accepted","issues":null}"#;

/// The answers of the service in the order of the requests of one kind. The last answer repeats.
pub(crate) struct Script {
    pub(crate) submit: Vec<(u16, String)>,
    pub(crate) upload: Vec<(u16, String)>,
    pub(crate) poll: Vec<(u16, String)>,
    pub(crate) link: Vec<(u16, String)>,
    pub(crate) log: Vec<(u16, String)>,
}

impl Default for Script {
    fn default() -> Self {
        Self {
            submit: vec![ok(&new_submission("id-1", "notary-submissions-prod"))],
            upload: vec![ok("")],
            poll: vec![ok(&status("In Progress")), ok(&status("Accepted"))],
            link: Vec::new(),
            log: vec![ok(LOG)],
        }
    }
}

pub(crate) fn ok(body: &str) -> (u16, String) {
    (200, body.to_owned())
}

pub(crate) fn error(status: u16, detail: &str) -> (u16, String) {
    (
        status,
        format!(r#"{{"errors":[{{"id":"1","status":"{status}","code":"THE_CODE","title":"The title","detail":"{detail}"}}]}}"#),
    )
}

pub(crate) fn status(status: &str) -> String {
    format!(r#"{{"data":{{"id":"id-1","type":"submissions","attributes":{{"status":"{status}","name":"probe.zip"}}}},"meta":{{}}}}"#)
}

pub(crate) fn new_submission(id: &str, bucket: &str) -> String {
    format!(
        r#"{{"data":{{"type":"newSubmissions","id":"{id}","attributes":{{"awsAccessKeyId":"AKID","awsSecretAccessKey":"{}",
        "awsSessionToken":"{}","bucket":"{bucket}","object":"prod/id-1"}}}},"meta":{{}}}}"#,
        SECRETS[0], SECRETS[1]
    )
}

/// The Base64 text of a new private key, as a `.p8` file holds it.
pub(crate) fn private_key() -> String {
    let der = EcdsaKeyPair::generate_pkcs8(&ECDSA_P256_SHA256_FIXED_SIGNING, &SystemRandom::new()).unwrap();
    BASE64_STANDARD.encode(der.as_ref())
}

pub(crate) struct Fake {
    pub(crate) server: Server,
    pub(crate) sleeps: Mutex<Vec<Duration>>,
    pub(crate) dir: testkit::TempDir,
}

impl Fake {
    pub(crate) fn start(script: Script) -> Self {
        let counters: [AtomicUsize; 5] = Default::default();
        let host = Arc::new(Mutex::new(String::new()));
        let known_host = Arc::clone(&host);
        let server = Server::start(move |request: &Request| {
            let link = format!(
                r#"{{"data":{{"id":"id-1","attributes":{{"developerLogUrl":"{}/log?{}"}}}}}}"#,
                known_host.lock().unwrap(),
                SECRETS[2]
            );
            let links = if script.link.is_empty() { &vec![ok(&link)] } else { &script.link };
            let (kind, answers) = match request.path.as_str() {
                "/notary/v2/submissions" => (0, &script.submit),
                "/storage/prod/id-1" => (1, &script.upload),
                "/notary/v2/submissions/id-1" => (2, &script.poll),
                "/notary/v2/submissions/id-1/logs" => (3, links),
                "/log" => (4, &script.log),
                path => panic!("unexpected request {path}"),
            };
            let index = counters[kind].fetch_add(1, Ordering::SeqCst).min(answers.len() - 1);
            let (status, body) = &answers[index];
            Answer::new(*status, body.as_bytes())
        });
        *host.lock().unwrap() = server.url();
        Self {
            server,
            sleeps: Mutex::default(),
            dir: testkit::TempDir::new(),
        }
    }

    /// Notarizes a file.
    pub(crate) fn notarize(&self, max_wait: Duration) -> anyhow::Result<()> {
        let submission = self.submit()?;
        self.call(max_wait, |service, timing| {
            wait(service, &submission, &self.dir.path().join("logs/notarize.log"), timing)
        })
    }

    /// Submits a file and uploads it.
    pub(crate) fn submit(&self) -> anyhow::Result<Submission> {
        let file = self.dir.path().join("probe.sit");
        testkit::write_file(&file, CONTENT);
        let archive = Archive {
            file,
            name: "probe.zip".to_owned(),
        };
        self.call(Duration::ZERO, |service, timing| submit(service, &archive, timing))
    }

    /// Waits for the submission files, and writes the logs to `logs`.
    pub(crate) fn wait_for_all(&self, files: &[PathBuf], max_wait: Duration) -> anyhow::Result<()> {
        self.call(max_wait, |service, timing| {
            wait_for_all(service, files, &self.dir.path().join("logs"), timing)
        })
    }

    /// Calls the client, and records the pauses in place of a sleep.
    fn call<T>(&self, max_wait: Duration, task: impl FnOnce(&Service, &Timing<'_>) -> anyhow::Result<T>) -> anyhow::Result<T> {
        let credentials = self.dir.path().join("credentials");
        testkit::write_file(
            &credentials,
            format!(
                "APPLE_ISSUER_ID=issuer-1\nAPPLE_KEY_ID=key-1\nAPPLE_PRIVATE_KEY={}\n",
                private_key()
            ),
        );
        let service = Service::new(
            &self.server.url(),
            Some(format!("{}/storage", self.server.url())),
            ApiKey::read(&credentials).unwrap(),
        );
        let timing = Timing {
            max_wait,
            poll_period: Duration::from_mins(1),
            sleep: &|pause| self.sleeps.lock().unwrap().push(pause),
        };
        task(&service, &timing)
    }

    /// The text of the failure, without a secret.
    pub(crate) fn failure(&self, max_wait: Duration) -> String {
        let text = format!("{:#}", self.notarize(max_wait).unwrap_err());
        assert!(!SECRETS.iter().any(|secret| text.contains(secret)), "{text}");
        text
    }

    /// The written log, or `None`.
    pub(crate) fn log(&self) -> Option<String> {
        std::fs::read_to_string(self.dir.path().join("logs/notarize.log")).ok()
    }

    pub(crate) fn sleeps(&self) -> Vec<u64> {
        self.sleeps.lock().unwrap().iter().map(Duration::as_secs).collect()
    }

    pub(crate) fn count(&self, path: &str) -> usize {
        self.server.requests().iter().filter(|request| request.path == path).count()
    }
}
