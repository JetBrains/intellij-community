//! A fake of the signing service, and the values that the tests of several modules share.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use testkit::http::{Answer, Request, Server};

use crate::service::{Account, Service};
use crate::signing::{Timing, UploadRequest, sign};

pub(crate) const ACCOUNT_TOKEN: &str = "account-secret";
/// The query of the signed link, which no error can state.
pub(crate) const LINK_SECRET: &str = "X-Amz-Signature=link-secret";
pub(crate) const SIGNED: &[u8] = b"signed content";

/// The answers of the service in the order of the requests of one kind. The last answer repeats.
pub(crate) struct Script {
    pub(crate) login: Vec<(u16, String)>,
    pub(crate) upload: Vec<(u16, String)>,
    pub(crate) poll: Vec<(u16, String)>,
    pub(crate) link: Vec<(u16, String)>,
    pub(crate) download: Vec<(u16, String)>,
    /// The bytes that each download announces and does not send.
    pub(crate) missing: usize,
}

impl Default for Script {
    fn default() -> Self {
        Self {
            login: vec![ok(r#"{"token":"access-1"}"#), ok(r#"{"token":"access-2"}"#)],
            upload: vec![ok(&task(0))],
            poll: vec![ok(&task(1)), ok(&task(2))],
            link: Vec::new(),
            download: vec![(200, String::from_utf8(SIGNED.to_vec()).unwrap())],
            missing: 0,
        }
    }
}

pub(crate) fn ok(body: &str) -> (u16, String) {
    (200, body.to_owned())
}

pub(crate) fn error(status: u16, text: &str) -> (u16, String) {
    (status, format!(r#"{{"status":"error","error":"{text}"}}"#))
}

/// The task as the service writes it, with fields that the client does not read.
pub(crate) fn task(state: u8) -> String {
    format!(r#"{{"id":"task-1","file_name":"renamed.exe","state":{state},"agent_response_message":"the agent text","extensions":{{}}}}"#)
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
            let link = format!(r#"{{"url":"{}/storage/file?{LINK_SECRET}"}}"#, known_host.lock().unwrap());
            let links = if script.link.is_empty() { &vec![ok(&link)] } else { &script.link };
            let (kind, answers) = match request.path.as_str() {
                "/auth" => (0, &script.login),
                "/api/v1/put-task" | "/api/v1/gpg/put-task" => (1, &script.upload),
                "/api/v1/get-task/task-1" => (2, &script.poll),
                "/api/v1/get-artifact-url/task-1" => (3, links),
                "/storage/file" => (4, &script.download),
                path => panic!("unexpected request {path}"),
            };
            let index = counters[kind].fetch_add(1, Ordering::SeqCst).min(answers.len() - 1);
            let (status, body) = &answers[index];
            let mut answer = Answer::new(*status, body.as_bytes());
            if kind == 4 {
                answer.missing = script.missing;
            }
            answer
        });
        *host.lock().unwrap() = server.url();
        Self {
            server,
            sleeps: Mutex::default(),
            dir: testkit::TempDir::new(),
        }
    }

    pub(crate) fn service(&self) -> Service {
        let account = Account {
            name: "robot".to_owned(),
            token: ACCOUNT_TOKEN.to_owned(),
        };
        Service::new(&self.server.url(), account)
    }

    /// Signs a file with `content`, and records the pauses in place of a sleep.
    pub(crate) fn sign(&self, content: &[u8], max_wait: Duration) -> anyhow::Result<()> {
        let request = self.upload_request(content);
        let timing = Timing {
            max_wait,
            sleep: &|pause| self.sleeps.lock().unwrap().push(pause),
        };
        sign(&mut self.service(), &request, &self.dir.path().join("signed"), &timing)
    }

    pub(crate) fn upload_request(&self, content: &[u8]) -> UploadRequest {
        let file = self.dir.path().join("probe.exe");
        testkit::write_file(&file, content);
        UploadRequest {
            file,
            name: "probe.exe".to_owned(),
            content_type: "application/x-exe".to_owned(),
            extensions: vec![("jsign_replace".to_owned(), "true".to_owned())],
        }
    }

    /// The names of the files in the output directory.
    pub(crate) fn outputs(&self) -> Vec<String> {
        let entries = std::fs::read_dir(self.dir.path().join("signed"));
        entries
            .into_iter()
            .flatten()
            .map(|entry| entry.unwrap().file_name().into_string().unwrap())
            .collect()
    }

    pub(crate) fn count(&self, path: &str) -> usize {
        self.server.requests().iter().filter(|request| request.path == path).count()
    }
}
