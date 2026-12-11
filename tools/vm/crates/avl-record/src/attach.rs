//! One attachment: a file the lane wrote under the trace root, moved into the bundle.
//!
//! # A PNG
//!
//! The IDE attaches the paint of its windows after each step as a PNG. In a scenario with a video, the stills are
//! lossy, and a PNG becomes a lossy AVIF picture through a writer of its own, which is about a fifth of the size. In a
//! scenario without a video, the stills are lossless, and the PNG stays a PNG: a lossless WebP of the encoder that the
//! recorder links is larger than the PNG of the IDE. A PNG with the same bytes as the previous PNG attachment gets no
//! file of its own, and its record names the file of the previous one.
//!
//! The lane sends the pictures of a part in a burst, right before the snapshot at the end of the part. So the command
//! loop does not decode a PNG: it reads the file, compares it with the previous one, checks its header and queues it.
//! The encoders of the writer decode it.

use std::ffi::OsStr;
use std::fs;
use std::io;
use std::io::Cursor;
use std::path::{Component, Path};
use std::time::SystemTime;

use anyhow::Context;
use avl_trace::bundle::{ATTACH_DIR, StillEncoding, attach_path, bundle_file};
use avl_trace::otlp::{KeyValue, attr, event};
use avl_trace::protocol::AttachCommand;

use crate::bundle::copy_into_place;
use crate::scenario::Scenario;
use crate::{lock, unix_ms};

/// The source of an `air.trace.error` about an attachment the recorder could not keep.
const ERROR_SOURCE_ATTACH: &str = "attach";

/// The extension of an attachment whose lane file has none the bundle can keep.
const UNKNOWN_EXTENSION: &str = "bin";

/// Bounds the extension the bundle keeps, so a lane file name cannot make the bundle path long.
const MAX_EXTENSION_CHARS: usize = 16;

/// The media type of a PNG attachment, which a scenario with a video keeps as an AVIF picture.
const MIME_PNG: &str = "image/png";

/// The previous PNG attachment that the bundle keeps, as a PNG or as an AVIF picture.
pub(crate) struct KeptPng {
    pub(crate) document: Vec<u8>,
    /// The bundle file that holds it.
    pub(crate) file: String,
    /// Whether the file is a picture of the attachment writer.
    pub(crate) picture: bool,
}

impl Scenario {
    /// Moves the lane's file into the bundle as [attach_path] and records an [event::ATTACHMENT] on its span.
    ///
    /// In a scenario with a video, a PNG becomes an AVIF picture instead, see [Scenario::attach_picture]. The record then
    /// names `image/avif` and the picture's file. A PNG with the same bytes as the previous PNG attachment is not moved,
    /// and the record names the file and the media type of the previous one.
    ///
    /// A span this scenario never opened, or a file outside `root`, is a lane mistake, and the answer says why. A file
    /// the recorder cannot move is evidence loss: an `air.trace.error` on the span says so, and the bundle has no
    /// record of the attachment.
    pub(crate) fn attach(&mut self, command: &AttachCommand, root: &Path, at: SystemTime) -> Result<(), String> {
        if !self.opened.contains(&command.span) {
            return Err(format!(
                "the attachment {:?} names the span {}, which this scenario never opened",
                command.name, command.span
            ));
        }
        let file = Path::new(&command.file);
        let inside = file.is_absolute() && file.starts_with(root) && !file.components().any(|component| component == Component::ParentDir);
        if !inside {
            return Err(format!(
                "the attachment {:?} names {}, which is not under the trace root {}",
                command.name,
                command.file,
                root.display()
            ));
        }
        self.attachments += 1;
        let name = attach_path(self.attachments, &extension_of(file));
        let at_ms = unix_ms(at);
        let png = is_png(&command.mime);
        let document = if png { read_regular_file(file).ok() } else { None };
        if let (Some(document), Some(previous)) = (&document, &self.previous_png)
            && *document == previous.document
        {
            let (file_of_previous, picture) = (previous.file.clone(), previous.picture);
            if let Err(error) = fs::remove_file(file) {
                let message = format!(
                    "{file_of_previous}: the bundle holds the same PNG, and {} stays: {error}",
                    command.file
                );
                self.writer.trace_error_on(command.span, ERROR_SOURCE_ATTACH, &message, at_ms);
            }
            let mime = if picture {
                if let Some(pictures) = &self.attachment_pictures {
                    pictures.count_repeat();
                }
                StillEncoding::Lossy.mime()
            } else {
                &command.mime
            };
            self.record_attachment(command, mime, &file_of_previous, at_ms);
            return Ok(());
        }
        if let Some(document) = document.as_ref()
            && let Some(picture) = self.attach_picture(command, file, document, &name, at)
        {
            self.record_attachment(command, StillEncoding::Lossy.mime(), &picture, at_ms);
            self.previous_png = Some(KeptPng {
                document: document.clone(),
                file: picture,
                picture: true,
            });
            return Ok(());
        }
        match move_file(file, &bundle_file(&self.dir, &name)) {
            Err(error) => {
                let message = format!("{name}: cannot move {} into the bundle: {error}", command.file);
                self.writer.trace_error_on(command.span, ERROR_SOURCE_ATTACH, &message, at_ms);
                if png {
                    self.previous_png = None;
                }
                return Ok(());
            }
            Ok(Some(error)) => {
                let message = format!("{name}: the copy is in the bundle, and {} stays: {error}", command.file);
                self.writer.trace_error_on(command.span, ERROR_SOURCE_ATTACH, &message, at_ms);
            }
            Ok(None) => {}
        }
        if png {
            self.previous_png = document.map(|document| KeptPng {
                document,
                file: name.clone(),
                picture: false,
            });
        }
        self.record_attachment(command, &command.mime, &name, at_ms);
        Ok(())
    }

    /// Queues the PNG `document` of the lane's `file` for the attachment writer as the lossy AVIF picture
    /// `attach/NNNN.avif`, and answers the file that holds the picture. The writer follows the rules of a snapshot's
    /// still: off the lane's path and the lossless fallback.
    ///
    /// `None` keeps the lane file as the PNG `kept`. A scenario without a video has no attachment writer. A PNG whose
    /// header does not decode, or a picture that the full queue refuses, gets an `air.trace.error` on the span. A PNG
    /// that fails to decode after its header gets the `air.trace.error` of the writer, and the record names a file that
    /// is not on disk.
    fn attach_picture(&self, command: &AttachCommand, file: &Path, document: &[u8], kept: &str, at: SystemTime) -> Option<String> {
        let pictures = self.attachment_pictures.as_ref()?;
        let name = attach_path(self.attachments, StillEncoding::Lossy.extension());
        let directory = bundle_file(&self.dir, ATTACH_DIR);
        let queued = png::Decoder::new(Cursor::new(document))
            .read_info()
            .map(drop)
            .context("the PNG does not decode")
            .and_then(|()| fs::create_dir_all(&directory).with_context(|| format!("cannot create {}", directory.display())))
            .and_then(|()| {
                lock(&self.still_spans).insert(name.clone(), command.span);
                pictures.submit_png(name.clone(), document.to_vec(), at)
            });
        let at_ms = unix_ms(at);
        match queued {
            Ok(()) => {
                if let Err(error) = fs::remove_file(file) {
                    let message = format!("{name}: the picture is queued, and {} stays: {error}", command.file);
                    self.writer.trace_error_on(command.span, ERROR_SOURCE_ATTACH, &message, at_ms);
                }
                Some(name)
            }
            Err(error) => {
                lock(&self.still_spans).remove(&name);
                let message = format!("{kept}: the attachment stays a PNG and is no AVIF picture: {error:#}");
                self.writer.trace_error_on(command.span, ERROR_SOURCE_ATTACH, &message, at_ms);
                None
            }
        }
    }

    fn record_attachment(&self, command: &AttachCommand, mime: &str, file: &str, at_ms: i64) {
        self.emit(
            event::ATTACHMENT,
            command.span,
            at_ms,
            vec![
                KeyValue::string(attr::ATTACHMENT_NAME, &command.name),
                KeyValue::string(attr::ATTACHMENT_MIME, mime),
                KeyValue::string(attr::ATTACHMENT_FILE, file),
            ],
        );
    }
}

/// Whether the media type is `image/png`, without its parameters and in any case.
fn is_png(mime: &str) -> bool {
    mime.split(';')
        .next()
        .is_some_and(|essence| essence.trim().eq_ignore_ascii_case(MIME_PNG))
}

/// The bytes of a regular file. A symbolic link or a directory is refused, as [move_file] refuses it.
fn read_regular_file(file: &Path) -> io::Result<Vec<u8>> {
    if !fs::symlink_metadata(file)?.is_file() {
        return Err(io::Error::other("it is not a regular file"));
    }
    fs::read(file)
}

/// The lane file's extension in lowercase, or [UNKNOWN_EXTENSION] when it has none of ASCII letters and digits.
fn extension_of(file: &Path) -> String {
    file.extension()
        .and_then(OsStr::to_str)
        .filter(|extension| {
            !extension.is_empty() && extension.len() <= MAX_EXTENSION_CHARS && extension.chars().all(|char| char.is_ascii_alphanumeric())
        })
        .map_or_else(|| UNKNOWN_EXTENSION.to_owned(), str::to_ascii_lowercase)
}

/// Moves a regular file to `to`, and answers the error of a lane file that stays behind.
///
/// A rename is the move on one file system. Across two, the rename fails, so [copy_into_place] copies the file, and
/// the lane file is removed. The copy is then the attachment even when the removal fails, which is the error answered.
fn move_file(from: &Path, to: &Path) -> io::Result<Option<io::Error>> {
    if !fs::symlink_metadata(from)?.is_file() {
        return Err(io::Error::other("it is not a regular file"));
    }
    if let Some(parent) = to.parent() {
        fs::create_dir_all(parent)?;
    }
    if fs::rename(from, to).is_ok() {
        return Ok(None);
    }
    copy_into_place(from, to)?;
    Ok(fs::remove_file(from).err())
}

#[cfg(test)]
mod tests;
