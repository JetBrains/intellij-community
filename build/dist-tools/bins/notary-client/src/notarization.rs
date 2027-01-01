//! The notarization of a file in two parts, with a retry for each step: the submission with the upload, and the wait for
//! Apple with the log. Apple needs only the identifier of the submission for the second part.

use std::fs::{self, File};
use std::io::{ErrorKind, Read as _};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use anyhow::{Context as _, Result, anyhow, bail};
use aws_lc_rs::digest::{Context as DigestContext, SHA256};
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::service::{Failure, Service, Status, is_submission_id};
use crate::storage::{MAX_UPLOAD_SIZE, hex};

/// The pauses between the attempts of one step, so each one has four attempts. A new run of the tool uploads the whole
/// file again and waits again, so a step outlasts a short failure of Apple.
const RETRY_DELAYS: [Duration; 3] = [Duration::from_secs(5), Duration::from_secs(25), Duration::from_secs(125)];

/// The refused polls in a row that end the wait. The service can refuse one valid request, and the wait is long.
const MAX_REFUSED_POLLS: usize = 5;

/// The file to notarize and its name at Apple.
#[derive(Debug)]
pub(crate) struct Archive {
    pub(crate) file: PathBuf,
    pub(crate) name: String,
}

/// An uploaded file: the identifier of its submission and its digest. It holds no secret, so a build publishes it.
#[derive(Debug, Deserialize, Serialize)]
pub(crate) struct Submission {
    pub(crate) id: String,
    sha256: String,
}

impl Submission {
    pub(crate) fn read(path: &Path) -> Result<Self> {
        let text = fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
        let submission: Self =
            serde_json::from_str(&text).with_context(|| format!("{} is no submission of `notary-client submit`", path.display()))?;
        if !is_submission_id(&submission.id) {
            bail!("{} has the submission identifier {:?}", path.display(), submission.id);
        }
        Ok(submission)
    }

    pub(crate) fn write(&self, path: &Path) -> Result<()> {
        write_file(path, &format!("{}\n", serde_json::to_string_pretty(self)?))
    }
}

/// The wait for Apple, and the sleep, which a test replaces.
pub(crate) struct Timing<'a> {
    pub(crate) max_wait: Duration,
    pub(crate) poll_period: Duration,
    pub(crate) sleep: &'a dyn Fn(Duration),
}

/// Creates the submission and uploads the file. Apple then starts its check.
pub(crate) fn submit(service: &Service, archive: &Archive, timing: &Timing<'_>) -> Result<Submission> {
    let sha256 = check_and_digest(&archive.file)?;
    let new = with_retries(timing, || service.submit(&archive.name, &sha256))?;
    with_retries(timing, || service.upload(&new.location, &archive.file, &sha256)).with_context(|| format!("the submission {}", new.id))?;
    Ok(Submission { id: new.id, sha256 })
}

/// Waits for the decision of Apple and writes the log. Every other status than an accepted one is an error. Another
/// call for the same submission gives the same result.
pub(crate) fn wait(service: &Service, submission: &Submission, log_file: &Path, timing: &Timing<'_>) -> Result<()> {
    let id = submission.id.as_str();
    let result = wait_for_status(service, id, timing).and_then(|status| {
        let log = download_log(service, id, log_file, timing);
        match status {
            Status::Accepted => log.map(drop),
            Status::InProgress | Status::Invalid | Status::Rejected => {
                let log = log.unwrap_or_else(|error| format!("{error:#}"));
                bail!("Apple refused the file with the status {status:?}:\n{log}")
            }
        }
    });
    result.with_context(|| format!("the submission {id}"))
}

/// Waits for each submission file, and writes its log as `notarize-<name>.log`, where the submission file is
/// `<name>.json`. Apple checks the files at the same time, so one wait after the other takes as long as the longest one.
/// A refused file does not stop the wait for the other ones, and the error states each of them.
pub(crate) fn wait_for_all(service: &Service, files: &[PathBuf], log_directory: &Path, timing: &Timing<'_>) -> Result<()> {
    let wait_for = |file: &PathBuf| {
        let submission = Submission::read(file)?;
        let name = file.file_stem().with_context(|| format!("{} has no name", file.display()))?;
        let log_file = log_directory.join(format!("notarize-{}.log", name.display()));
        wait(service, &submission, &log_file, timing).with_context(|| name.display().to_string())
    };
    let failures: Vec<String> = files
        .iter()
        .filter_map(|file| wait_for(file).err())
        .map(|error| format!("{error:#}"))
        .collect();
    if failures.is_empty() {
        return Ok(());
    }
    bail!("{}", failures.join("\n"))
}

/// The SHA-256 digest of a file that one request can upload.
fn check_and_digest(path: &Path) -> Result<String> {
    let mut file = File::open(path).context("cannot read the file to notarize")?;
    let size = file.metadata()?.len();
    if size > MAX_UPLOAD_SIZE {
        bail!("the file has {size} bytes, and the tool uploads at most {MAX_UPLOAD_SIZE}");
    }
    let mut context = DigestContext::new(&SHA256);
    let mut buffer = vec![0; 1024 * 1024];
    loop {
        match file.read(&mut buffer) {
            Ok(0) => return Ok(hex(context.finish().as_ref())),
            Ok(count) => context.update(&buffer[..count]),
            Err(error) if error.kind() == ErrorKind::Interrupted => {}
            Err(error) => return Err(anyhow!(error).context("cannot read the file to notarize")),
        }
    }
}

/// Runs `call` again after a transient failure.
fn with_retries<T>(timing: &Timing<'_>, mut call: impl FnMut() -> Result<T, Failure>) -> Result<T> {
    let mut delays = RETRY_DELAYS.iter();
    loop {
        match call() {
            Ok(value) => return Ok(value),
            Err(Failure::Permanent(error)) => return Err(error),
            Err(Failure::Transient(error)) => match delays.next() {
                Some(delay) => (timing.sleep)(*delay),
                None => return Err(error.context(format!("service unavailable after {} attempts", RETRY_DELAYS.len() + 1))),
            },
        }
    }
}

/// Polls the submission until it ends. A failed poll starts no new upload: Apple still checks the file. The wait is the
/// wall clock time, so a slow poll counts too.
fn wait_for_status(service: &Service, id: &str, timing: &Timing<'_>) -> Result<Status> {
    let start = Instant::now();
    let mut refused_in_a_row = 0;
    let mut last_failure = String::new();
    loop {
        match service.status(id) {
            Ok(Status::InProgress) => {
                refused_in_a_row = 0;
                last_failure.clear();
            }
            Ok(status @ (Status::Accepted | Status::Invalid | Status::Rejected)) => return Ok(status),
            Err(Failure::Transient(error)) => {
                refused_in_a_row = 0;
                last_failure = format!(", and the last poll failed: {error:#}");
            }
            Err(Failure::Permanent(error)) => {
                refused_in_a_row += 1;
                if refused_in_a_row == MAX_REFUSED_POLLS {
                    return Err(error);
                }
                last_failure = format!(", and the last poll failed: {error:#}");
            }
        }
        if start.elapsed() >= timing.max_wait {
            bail!("Apple gave no decision in {} s{last_failure}", timing.max_wait.as_secs());
        }
        (timing.sleep)(timing.poll_period);
    }
}

/// Writes the log of Apple and returns its text. The log can appear later than the status, so a refused request is
/// repeated too.
fn download_log(service: &Service, id: &str, path: &Path, timing: &Timing<'_>) -> Result<String> {
    let log: Value = with_retries(timing, || {
        service.log(id).map_err(|failure| Failure::Transient(failure.into_error()))
    })?;
    let text = format!("{log:#}\n");
    write_file(path, &text)?;
    Ok(text)
}

/// Writes the file and creates its directory.
fn write_file(path: &Path, text: &str) -> Result<()> {
    if let Some(directory) = path.parent() {
        fs::create_dir_all(directory).with_context(|| format!("cannot create {}", directory.display()))?;
    }
    fs::write(path, text).with_context(|| format!("cannot write {}", path.display()))
}

#[cfg(test)]
mod tests;
