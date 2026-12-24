//! The signing of one file: the upload, the wait for the task and the download, with a retry for the upload and one for
//! the download.

use std::fs;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use anyhow::{Context as _, Result, anyhow, bail};

use crate::service::{Failure, Service, Task, TaskState};

/// The pauses between the attempts of an upload or of a download, so each one has three attempts. The `codesign` crate
/// repeats the whole run too, so more attempts here would multiply the uploads to a service that is down.
const RETRY_DELAYS: [Duration; 2] = [Duration::from_secs(10), Duration::from_secs(20)];

/// The refused polls in a row that end the wait. The service answers 400 also when it cannot read its database, so one
/// refusal is no proof.
const MAX_REFUSED_POLLS: usize = 3;

/// The file to sign, with the query parameters of its task.
#[derive(Debug)]
pub(crate) struct UploadRequest {
    pub(crate) file: PathBuf,
    pub(crate) name: String,
    pub(crate) content_type: String,
    pub(crate) extensions: Vec<(String, String)>,
}

/// The wait for a task, and the sleep, which a test replaces.
pub(crate) struct Timing<'a> {
    pub(crate) max_wait: Duration,
    pub(crate) sleep: &'a dyn Fn(Duration),
}

/// Signs the file and writes the result to `<signed_files_dir>/<name>`, which appears only as a complete file.
pub(crate) fn sign(service: &mut Service, request: &UploadRequest, signed_files_dir: &Path, timing: &Timing<'_>) -> Result<()> {
    let task = with_retries(timing, || {
        service.login()?;
        service.put_task(request, timing.max_wait)
    })?;
    wait_for_task(service, task.id.as_str(), timing)?;

    let signed = signed_files_dir.join(&request.name);
    let partial = signed_files_dir.join(format!("{}.part", request.name));
    let result = with_retries(timing, || service.download(&task.id, &partial))
        .and_then(|()| fs::rename(&partial, &signed).with_context(|| format!("cannot write {}", signed.display())));
    if result.is_err() {
        let _ = fs::remove_file(&partial);
    }
    result
}

/// Runs `call` again after a transient failure. The last one becomes an error that the `codesign` crate retries.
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

/// Polls the task until it ends. A failed poll starts no new upload: the service still signs the file. The wait is the
/// wall clock time, so a slow poll counts too.
fn wait_for_task(service: &mut Service, id: &str, timing: &Timing<'_>) -> Result<()> {
    let start = Instant::now();
    let mut pause = Duration::ZERO;
    let mut failed_polls = 0_usize;
    let mut refused_in_a_row = 0;
    loop {
        match service.get_task(id) {
            Ok(Task {
                state: TaskState::Finished,
                ..
            }) => return Ok(()),
            Ok(Task {
                state: TaskState::Failed,
                agent_response_message,
                ..
            }) => {
                bail!("the signing task {id} failed: {agent_response_message}")
            }
            Ok(Task {
                state: TaskState::Pending, ..
            }) => refused_in_a_row = 0,
            Err(Failure::Transient(_)) => {
                failed_polls += 1;
                refused_in_a_row = 0;
            }
            Err(Failure::Permanent(error)) => {
                failed_polls += 1;
                refused_in_a_row += 1;
                if refused_in_a_row == MAX_REFUSED_POLLS {
                    return Err(error.context(format!("the signing task {id}")));
                }
            }
        }
        let spent = start.elapsed();
        if spent >= timing.max_wait {
            // The count and no cause: the text of a cause can start a new upload in the `codesign` crate.
            return Err(anyhow!(
                "the signing task {id} did not end within {} s, and {failed_polls} polls failed",
                timing.max_wait.as_secs()
            ));
        }
        pause = next_pause(spent, pause, timing.max_wait);
        (timing.sleep)(pause);
    }
}

/// The pause before the next poll: about 10 % of the spent time in the first 2 minutes, 5 % up to 7 minutes and 2.5 %
/// later, from 1 s to 1 minute. It never gets shorter, except that the last poll is at `max_wait`.
fn next_pause(spent: Duration, previous: Duration, max_wait: Duration) -> Duration {
    let divisor = match spent.as_secs() {
        0..120 => 10,
        120..420 => 20,
        _ => 40,
    };
    (spent / divisor)
        .clamp(Duration::from_secs(1), Duration::from_mins(1))
        .max(previous)
        .min(max_wait.saturating_sub(spent))
}

#[cfg(test)]
mod tests;
