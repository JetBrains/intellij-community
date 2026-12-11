//! The tail of a run log and its read from the middle of a character.

use std::fs;
use std::path::PathBuf;

use pretty_assertions::assert_eq;

use super::{last_complete_lines, read_log_suffix};
use crate::supervisor::log;

fn log_with(content: &[u8]) -> (tempfile::TempDir, PathBuf) {
    let directory = tempfile::tempdir().unwrap();
    let path = directory.path().join("run.log");
    fs::write(&path, content).unwrap();
    (directory, path)
}

#[test]
fn a_log_tail_keeps_the_last_complete_lines() {
    let (_directory, path) = log_with(b"one\r\ntwo\nthree\nfragment");
    let (raw, truncated) = read_log_suffix(&path, Some(2)).unwrap();
    assert!(!truncated);
    assert_eq!(last_complete_lines(&raw, 2), ("two\nthree\n".to_owned(), true));
    // A tail longer than the log is the whole log, and says it is complete.
    assert_eq!(last_complete_lines(&raw, 50), ("one\ntwo\nthree\n".to_owned(), false));
    // A log with no newline yet has no complete line.
    assert_eq!(last_complete_lines("partial", 5), (String::new(), false));
    // An absent log is an empty one.
    assert_eq!(
        read_log_suffix(&path.with_file_name("absent.log"), None).unwrap(),
        (String::new(), false)
    );
}

/// Reading backwards stops once the tail is covered, and the front of the oldest chunk read can land inside a
/// multi-byte character; its continuation bytes are trimmed rather than decoded into garbage.
#[test]
fn a_log_read_from_the_middle_starts_on_a_character() {
    let mut content = Vec::new();
    // 70 KiB of three-byte characters, then two lines: more than one 64 KiB chunk, so the read starts mid-file.
    while content.len() < 70 * 1024 {
        content.extend_from_slice("€".as_bytes());
    }
    content.extend_from_slice(b"\nlast one\nlast two\n");
    let (_directory, path) = log_with(&content);
    let (raw, truncated) = read_log_suffix(&path, Some(1)).unwrap();
    assert!(truncated);
    assert!(raw.starts_with('€'), "the read did not start on a character boundary");
    assert!(!raw.contains('\u{fffd}'));
    assert_eq!(last_complete_lines(&raw, 1).0, "last two\n");

    // Without a tail the reply is capped at 1 MiB.
    let big = vec![b'x'; usize::try_from(log::MAX_LOG_RESPONSE_BYTES).unwrap() + 10];
    let (_directory, path) = log_with(&big);
    let (raw, truncated) = read_log_suffix(&path, None).unwrap();
    assert!(truncated);
    assert_eq!(raw.len() as u64, log::MAX_LOG_RESPONSE_BYTES);
}

#[test]
fn invalid_utf8_from_a_child_is_replaced_rather_than_refused() {
    let (_directory, path) = log_with(b"ok \xff\xfe bytes\n");
    let (raw, _) = read_log_suffix(&path, None).unwrap();
    assert_eq!(raw, "ok \u{fffd}\u{fffd} bytes\n");
}
