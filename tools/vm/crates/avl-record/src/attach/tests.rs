use std::fs;
use std::path::Path;

use avl_trace::bundle::{MANIFEST_FILE, PARTIAL_SUFFIX, attach_path, bundle_file};
use avl_trace::otlp::{LogRecord, attr, event, lookup_str, span_id};
use avl_trace::protocol::{Command, encode_command};
use pretty_assertions::assert_eq;

use super::*;
use crate::Options;
use crate::capture::Frame;
use crate::stills::{ATTACHMENT_QUEUE_DEPTH, Writer};
use crate::tests::harness::*;
use crate::video::Recording;

const SCENARIO: &str = r#"{"op":"scenario","name":"example","testClass":"AirExampleUiTest","lane":"UI"}"#;
const SPAN: &str = r#"{"op":"span","id":1,"kind":"journey","key":"journey:open","title":"Open the chat"}"#;
const END: &str = r#"{"op":"end","id":1,"status":"passed"}"#;
const DONE: &str = r#"{"op":"done","status":"passed"}"#;

fn attach_line(name: &str, mime: &str, file: &Path, span: u32) -> String {
    let command = Command::Attach(AttachCommand {
        name: name.to_owned(),
        mime: mime.to_owned(),
        file: file.to_string_lossy().into_owned(),
        span,
    });
    String::from_utf8(encode_command(&command).unwrap()).unwrap()
}

fn events(dir: &Path, name: &str) -> Vec<LogRecord> {
    records(dir).into_iter().filter(|record| record.event_name == name).collect()
}

/// Each `air.attachment` record as its span, title, media type and file.
fn attachments(dir: &Path) -> Vec<(String, String, String, String)> {
    events(dir, event::ATTACHMENT)
        .iter()
        .map(|record| {
            let text = |key| lookup_str(&record.attributes, key).unwrap_or_default().to_owned();
            (
                record.span_id.clone(),
                text(attr::ATTACHMENT_NAME),
                text(attr::ATTACHMENT_MIME),
                text(attr::ATTACHMENT_FILE),
            )
        })
        .collect()
}

fn want(rows: &[(u32, &str, &str, &str)]) -> Vec<(String, String, String, String)> {
    rows.iter()
        .map(|(span, name, mime, file)| (span_id(*span), (*name).to_owned(), (*mime).to_owned(), (*file).to_owned()))
        .collect()
}

/// A PNG of 4 x 3 pixels, each of them the RGB `pixel`.
fn png_of(pixel: [u8; 3]) -> Vec<u8> {
    let mut document = Vec::new();
    let mut encoder = png::Encoder::new(&mut document, 4, 3);
    encoder.set_color(png::ColorType::Rgb);
    let mut writer = encoder.write_header().unwrap();
    writer.write_image_data(&pixel.repeat(4 * 3)).unwrap();
    writer.finish().unwrap();
    document
}

/// The width and the height of an AVIF file, after a check of its brand. The `ispe` box names them.
fn avif_size(document: &[u8]) -> (u32, u32) {
    assert_eq!(&document[4..12], b"ftypavif", "the picture is not AVIF");
    let at = document.windows(4).position(|window| window == b"ispe").expect("an ispe box");
    let field = |offset: usize| u32::from_be_bytes(document[at + offset..at + offset + 4].try_into().unwrap());
    (field(8), field(12))
}

/// The names of the files in the `attach/` directory of the bundle, sorted.
fn attach_files(bundle: &Path) -> Vec<String> {
    let mut names: Vec<String> = fs::read_dir(bundle.join(ATTACH_DIR))
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    names.sort();
    names
}

/// The options of the harness with a video that takes no frame, so the stills are lossy.
fn options_with_video(h: &Harness) -> Options {
    let mut options = h.options();
    options.video = Box::new(ScreenVideo(|_: &Path| -> anyhow::Result<Box<dyn Recording>> {
        Ok(Box::new(ScreenRecording {
            frames: 0,
            first_frame_ms: 0,
        }))
    }));
    options
}

/// The lane's file leaves the run's directory and becomes the bundle's, numbered in the order it arrived, and its
/// record sits on the span the lane named. In a scenario without a video, a PNG keeps its bytes and its media type.
#[test]
fn an_attachment_moves_into_the_bundle_and_is_recorded_on_its_span() {
    let h = Harness::new();
    let lane_dir = h.root.join("run-1").join("attach");
    fs::create_dir_all(&lane_dir).unwrap();
    let (table, picture) = (lane_dir.join("1.TXT"), lane_dir.join("2"));
    fs::write(&table, "class count\n").unwrap();
    fs::write(&picture, [0x89, b'P', b'N', b'G']).unwrap();
    let mut session = h.session(h.options());
    let (first, second) = (
        attach_line("Start-up classes", "text/plain", &table, 1),
        attach_line("The chat", "image/png", &picture, 0),
    );
    h.feed(&mut session, &[&h.hello(false), SCENARIO, SPAN, &first, END, &second, DONE]);

    let bundle = h.example_bundle();
    assert_eq!(
        fs::read_to_string(bundle_file(&bundle, &attach_path(1, "txt"))).unwrap(),
        "class count\n"
    );
    assert_eq!(
        fs::read(bundle_file(&bundle, &attach_path(2, "bin"))).unwrap(),
        [0x89, b'P', b'N', b'G']
    );
    assert!(!table.exists() && !picture.exists(), "the lane's files stay in the run's directory");
    assert_eq!(
        attachments(&bundle),
        want(&[
            (1, "Start-up classes", "text/plain", "attach/0001.txt"),
            (0, "The chat", "image/png", "attach/0002.bin"),
        ])
    );
    assert_eq!(trace_errors(&bundle), Vec::<String>::new());
}

/// In a scenario with a video, a PNG becomes a lossy AVIF picture of the same size, and its record names `image/avif`.
/// The lane file is removed, and the bundle keeps no PNG.
#[test]
fn a_png_attachment_becomes_a_lossy_avif_picture_in_a_scenario_with_a_video() {
    let h = Harness::new();
    let lane_dir = h.root.join("run-1").join("attach");
    fs::create_dir_all(&lane_dir).unwrap();
    let picture = lane_dir.join("1.png");
    let paint = fs::read(record_testdata("ide/editor.png")).unwrap();
    fs::write(&picture, &paint).unwrap();
    let mut session = h.session(options_with_video(&h));
    let line = attach_line("after open", "image/png", &picture, 1);
    h.feed(&mut session, &[&h.hello(false), SCENARIO, SPAN, &line, END, DONE]);

    let bundle = h.example_bundle();
    let mut frame = Frame::default();
    frame.set_png(&paint, SystemTime::UNIX_EPOCH).unwrap();
    let size = avif_size(&fs::read(bundle.join(ATTACH_DIR).join("0001.avif")).unwrap());
    assert_eq!(size, (u32::try_from(frame.width).unwrap(), u32::try_from(frame.height).unwrap()));
    assert_eq!(attach_files(&bundle), ["0001.avif"]);
    assert!(!picture.exists(), "the lane's file stays in the run's directory");
    assert_eq!(attachments(&bundle), want(&[(1, "after open", "image/avif", "attach/0001.avif")]));
    assert_eq!(trace_errors(&bundle), Vec::<String>::new());
}

/// Two PNG attachments of the same picture, one after the other, are one file: both records name the file of the
/// first. Another picture after them gets a file of its own. This holds for an AVIF picture and for a kept PNG.
#[test]
fn equal_consecutive_png_attachments_name_one_file() {
    for (video, extension, mime) in [(true, "avif", "image/avif"), (false, "png", "image/png")] {
        let h = Harness::new();
        let lane_dir = h.root.join("run-1").join("attach");
        fs::create_dir_all(&lane_dir).unwrap();
        let files = ["1.png", "2.png", "3.png"].map(|name| lane_dir.join(name));
        fs::write(&files[0], png_of([0x10, 0x20, 0x30])).unwrap();
        fs::write(&files[1], png_of([0x10, 0x20, 0x30])).unwrap();
        fs::write(&files[2], png_of([0x40, 0x50, 0x60])).unwrap();
        let mut session = h.session(if video { options_with_video(&h) } else { h.options() });
        let lines = [
            attach_line("after open", "image/png", &files[0], 1),
            attach_line("after type", "image/png", &files[1], 1),
            attach_line("after send", "image/png", &files[2], 1),
        ];
        h.feed(
            &mut session,
            &[&h.hello(false), SCENARIO, SPAN, &lines[0], &lines[1], &lines[2], END, DONE],
        );

        let bundle = h.example_bundle();
        let (first, third) = (format!("attach/0001.{extension}"), format!("attach/0003.{extension}"));
        assert_eq!(
            attachments(&bundle),
            want(&[
                (1, "after open", mime, &first),
                (1, "after type", mime, &first),
                (1, "after send", mime, &third),
            ]),
            "a video: {video}"
        );
        assert_eq!(attach_files(&bundle), [format!("0001.{extension}"), format!("0003.{extension}")]);
        assert!(files.iter().all(|file| !file.exists()), "a lane file stays in the run's directory");
        assert_eq!(trace_errors(&bundle), Vec::<String>::new());
    }
}

/// In a scenario with a video, a PNG that does not decode moves into the bundle as it is, with its media type. One
/// `air.trace.error` says why it is no AVIF picture.
#[test]
fn a_png_that_does_not_decode_is_kept_as_it_is_and_recorded() {
    let h = Harness::new();
    let lane_dir = h.root.join("run-1").join("attach");
    fs::create_dir_all(&lane_dir).unwrap();
    let broken = lane_dir.join("1.png");
    fs::write(&broken, [0x89, b'P', b'N', b'G']).unwrap();
    let mut session = h.session(options_with_video(&h));
    let line = attach_line("The chat", "image/png", &broken, 1);
    h.feed(&mut session, &[&h.hello(false), SCENARIO, SPAN, &line, END, DONE]);

    let bundle = h.example_bundle();
    assert_eq!(
        fs::read(bundle_file(&bundle, &attach_path(1, "png"))).unwrap(),
        [0x89, b'P', b'N', b'G']
    );
    assert!(!broken.exists(), "the lane's file stays in the run's directory");
    assert_eq!(attachments(&bundle), want(&[(1, "The chat", "image/png", "attach/0001.png")]));
    let errors = events(&bundle, event::TRACE_ERROR);
    assert_eq!(errors.len(), 1, "{:?}", trace_errors(&bundle));
    assert_eq!(errors[0].span_id, span_id(1));
    assert!(
        trace_errors(&bundle)[0]
            .starts_with("attach: attach/0001.png: the attachment stays a PNG and is no AVIF picture: the PNG does not decode: "),
        "{:?}",
        trace_errors(&bundle)
    );
}

/// In a scenario with a video, a PNG whose header decodes is queued, and its record names the AVIF picture at once. The
/// encoders decode the rest, so a PNG that breaks after its header has no picture, and the `air.trace.error` of the
/// writer names the file.
#[test]
fn a_png_that_breaks_after_its_header_names_a_picture_that_the_writer_reports() {
    let h = Harness::new();
    let lane_dir = h.root.join("run-1").join("attach");
    fs::create_dir_all(&lane_dir).unwrap();
    let broken = lane_dir.join("1.png");
    let document = png_of([0x10, 0x20, 0x30]);
    fs::write(&broken, &document[..document.len() - 20]).unwrap();
    let mut session = h.session(options_with_video(&h));
    let line = attach_line("The chat", "image/png", &broken, 1);
    h.feed(&mut session, &[&h.hello(false), SCENARIO, SPAN, &line, END, DONE]);

    let bundle = h.example_bundle();
    assert!(!broken.exists(), "the lane's file stays in the run's directory");
    assert_eq!(attachments(&bundle), want(&[(1, "The chat", "image/avif", "attach/0001.avif")]));
    assert!(!bundle.join(ATTACH_DIR).join("0001.avif").exists(), "a picture of a broken PNG");
    let errors = events(&bundle, event::TRACE_ERROR);
    assert_eq!(errors.len(), 1, "{:?}", trace_errors(&bundle));
    assert_eq!(errors[0].span_id, span_id(1));
    assert!(
        trace_errors(&bundle)[0].starts_with("still: attach/0001.avif: the PNG does not decode: "),
        "{:?}",
        trace_errors(&bundle)
    );
}

/// A PNG that the full queue of the writer refuses moves into the bundle as it is, at once. One `air.trace.error` says
/// why it is no AVIF picture.
#[test]
fn a_png_that_the_full_queue_cannot_take_is_kept_as_it_is_and_recorded() {
    let h = Harness::new();
    let lane_dir = h.root.join("run-1").join("attach");
    fs::create_dir_all(&lane_dir).unwrap();
    let files: Vec<_> = (1..=ATTACHMENT_QUEUE_DEPTH + 1)
        .map(|ordinal| lane_dir.join(format!("{ordinal}.png")))
        .collect();
    let documents: Vec<Vec<u8>> = (0_u8..).zip(&files).map(|(shade, _)| png_of([shade, shade, shade])).collect();
    for (file, document) in files.iter().zip(&documents) {
        fs::write(file, document).unwrap();
    }
    let mut session = h.session(options_with_video(&h));
    h.feed(&mut session, &[&h.hello(false), SCENARIO, SPAN]);
    session.scenario.as_mut().expect("the scenario is open").attachment_pictures = Some(Writer::parked(ATTACHMENT_QUEUE_DEPTH));
    let lines: Vec<String> = files.iter().map(|file| attach_line("a step", "image/png", file, 1)).collect();
    h.feed(&mut session, &lines.iter().map(String::as_str).collect::<Vec<_>>());
    h.feed(&mut session, &[END, DONE]);

    let bundle = h.example_bundle();
    let last = ATTACHMENT_QUEUE_DEPTH + 1;
    let files: Vec<String> = attachments(&bundle)
        .into_iter()
        .map(|(_, _, mime, file)| format!("{mime} {file}"))
        .collect();
    let mut want_files: Vec<String> = (1..last).map(|ordinal| format!("image/avif attach/{ordinal:04}.avif")).collect();
    want_files.push(format!("image/png attach/{last:04}.png"));
    assert_eq!(files, want_files);
    assert_eq!(
        fs::read(bundle.join(ATTACH_DIR).join(format!("{last:04}.png"))).unwrap(),
        documents[ATTACHMENT_QUEUE_DEPTH]
    );
    assert_eq!(
        trace_errors(&bundle),
        [format!(
            "attach: attach/{last:04}.png: the attachment stays a PNG and is no AVIF picture: the picture encoders are \
             {ATTACHMENT_QUEUE_DEPTH} pictures behind"
        )]
    );
}

/// The `done` ack does not wait for the encoders of the attachment pictures. A thread of the session closes the bundle
/// after them, and the end of the session waits for that thread.
#[test]
fn the_done_ack_does_not_wait_for_the_attachment_pictures() {
    let h = Harness::new();
    let lane_dir = h.root.join("run-1").join("attach");
    fs::create_dir_all(&lane_dir).unwrap();
    let picture = lane_dir.join("1.png");
    fs::write(&picture, png_of([0x10, 0x20, 0x30])).unwrap();
    let mut session = h.session(options_with_video(&h));
    h.feed(&mut session, &[&h.hello(false), SCENARIO, SPAN]);
    let bundle = h.example_bundle();
    let (open, gate) = crossbeam_channel::bounded(1);
    session.scenario.as_mut().expect("the scenario is open").attachment_pictures = Some(Writer::gated(&bundle, gate));
    let line = attach_line("after open", "image/png", &picture, 1);
    h.feed_unsettled(&mut session, &[&line, END, DONE]);

    let done = h.ack_lines().last().cloned().expect("an ack");
    assert_eq!((done["ok"] == true, done["line"].as_u64()), (true, Some(6)), "{done}");
    assert!(
        !bundle.join(MANIFEST_FILE).exists(),
        "the bundle closed before its picture was written"
    );
    open.send(()).unwrap();
    session.close("the test ended");
    assert_eq!(attach_files(&bundle), ["0001.avif"]);
    assert!(bundle.join(MANIFEST_FILE).is_file(), "the end of the session left the bundle open");
}

/// A file outside the trace root, or a span the scenario never opened, is a lane mistake: a negative ack and a
/// protocol record, and the file stays where it is. A file that is not there is evidence loss and is no refusal.
#[test]
fn an_attachment_outside_the_root_or_its_scenario_is_refused_and_a_lost_one_is_recorded() {
    let h = Harness::new();
    let outside = tempfile::tempdir().unwrap();
    let foreign = outside.path().join("secret.txt");
    fs::write(&foreign, "not the lane's").unwrap();
    let escaping = h.root.join("run-1").join("..").join("..").join("escape.txt");
    let inside = h.root.join("run-1").join("attach").join("1.txt");
    fs::create_dir_all(inside.parent().unwrap()).unwrap();
    fs::write(&inside, "kept").unwrap();
    let missing = h.root.join("run-1").join("attach").join("9.txt");
    let mut session = h.session(h.options());
    let lines = [
        h.hello(false),
        SCENARIO.to_owned(),
        attach_line("foreign", "text/plain", &foreign, 0),
        attach_line("escaping", "text/plain", &escaping, 0),
        attach_line("unopened span", "text/plain", &inside, 7),
        attach_line("missing", "text/plain", &missing, 0),
        DONE.to_owned(),
    ];
    h.feed(&mut session, &lines.iter().map(String::as_str).collect::<Vec<_>>());

    let answered: Vec<(bool, u64)> = h
        .ack_lines()
        .iter()
        .map(|ack| (ack["ok"] == true, ack["line"].as_u64().unwrap()))
        .collect();
    assert_eq!(answered, [(true, 1), (true, 2), (false, 3), (false, 4), (false, 5), (true, 7)]);
    assert_eq!(fs::read_to_string(&foreign).unwrap(), "not the lane's");
    assert_eq!(fs::read_to_string(&inside).unwrap(), "kept");
    let bundle = h.example_bundle();
    assert_eq!(events(&bundle, event::ATTACHMENT), Vec::<LogRecord>::new());
    assert!(!bundle.join(ATTACH_DIR).join("0001.txt").exists());
    let errors = trace_errors(&bundle);
    assert_eq!(errors.len(), 4, "{errors:#?}");
    assert!(
        errors[0].starts_with("protocol: line 3: ") && errors[0].contains("not under the trace root"),
        "{errors:#?}"
    );
    assert!(
        errors[1].starts_with("protocol: line 4: ") && errors[1].contains("not under the trace root"),
        "{errors:#?}"
    );
    assert!(
        errors[2].starts_with("protocol: line 5: ") && errors[2].contains("never opened"),
        "{errors:#?}"
    );
    assert!(errors[3].starts_with("attach: attach/0001.txt: cannot move "), "{errors:#?}");
}

#[test]
fn the_bundle_keeps_a_short_alphanumeric_extension_only() {
    for (file, want) in [
        ("/r/a.webp", "webp"),
        ("/r/a.PNG", "png"),
        ("/r/a.tar.gz", "gz"),
        ("/r/a", "bin"),
        ("/r/a.", "bin"),
        ("/r/a.j-son", "bin"),
        ("/r/a.abcdefghijklmnopq", "bin"),
    ] {
        assert_eq!(extension_of(Path::new(file)), want, "{file}");
    }
}

/// A move whose rename fails takes the copy path. When the copy cannot take the final name either, the lane file
/// stays and no partial file is left.
#[test]
fn a_move_that_cannot_place_the_file_keeps_the_lane_file() {
    let dir = tempfile::tempdir().unwrap();
    let from = dir.path().join("lane.txt");
    fs::write(&from, "evidence").unwrap();
    // A rename onto an existing directory fails on every platform, which is how this test reaches the copy.
    let to = dir.path().join("bundle").join("0001.txt");
    fs::create_dir_all(&to).unwrap();
    assert!(move_file(&from, &to).is_err(), "a move onto a directory succeeded");
    assert_eq!(fs::read_to_string(&from).unwrap(), "evidence", "a failed move lost the lane file");
    let mut partial = to.as_os_str().to_owned();
    partial.push(PARTIAL_SUFFIX);
    assert!(!Path::new(&partial).exists(), "a failed copy left its partial file");
}
