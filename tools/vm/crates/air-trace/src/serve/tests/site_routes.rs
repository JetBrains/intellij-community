//! The site, the tail of a file and the run route.

use pretty_assertions::assert_eq;

use super::*;

// --- the site ------------------------------------------------------------------------------------------------

#[tokio::test(flavor = "multi_thread")]
async fn the_site_is_served_with_the_single_page_fallback() {
    let scratch = Scratch::default();
    let settings = test_settings(&scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    let site = settings.site_dir.clone().expect("the test names a site");
    let served = start_server(settings).await;
    let html = [("accept", "text/html")];

    let unbuilt = served.get("/air/runs", &html).await;
    assert_eq!(unbuilt.status, StatusCode::OK);
    assert!(unbuilt.text().contains("pnpm build"), "{}", unbuilt.text());

    write_file(&site.join("index.html"), b"<!doctype html><title>air</title>");
    write_file(&site.join("assets").join("app-1234.js"), b"console.log(1)");
    for route in ["/air/", "/air/runs", "/air/runs/trace"] {
        let page = served.get(route, &html).await;
        assert_eq!(page.status, StatusCode::OK, "{route}");
        assert!(page.text().contains("<title>air</title>"), "{route} answered {}", page.text());
    }
    let asset = served.get("/air/assets/app-1234.js", &[]).await;
    assert_eq!((asset.status, asset.text().as_str()), (StatusCode::OK, "console.log(1)"));
    assert!(asset.header(header::CACHE_CONTROL).contains("immutable"), "{:?}", asset.headers);
    let missing = served.get("/air/assets/missing.js", &[]).await;
    assert_eq!(missing.status, StatusCode::NOT_FOUND, "a missing asset");

    let redirect = served.get("/", &[]).await;
    assert_eq!(redirect.status, StatusCode::FOUND);
    assert_eq!(redirect.header(header::LOCATION), "/air/runs");
    let bare = served.get("/air", &[]).await;
    assert_eq!((bare.status, bare.header(header::LOCATION)), (StatusCode::FOUND, "/air/"));
}

// --- tails ---------------------------------------------------------------------------------------------------

/// A tail starts after the last complete line, answers only complete lines, and reads a replaced file again from its
/// start, so `bundle-append` never sends a line twice or half a line.
#[test]
fn a_tail_answers_complete_lines_from_where_the_last_one_ended() {
    let scratch = Scratch::default();
    let path = scratch.dir().join(LOGS_FILE);
    write_file(&path, b"one\ntwo\nhal");
    assert_eq!(events::complete_length(&path), 8);
    assert_eq!(events::complete_length(&scratch.dir().join("missing")), 0);

    let appended = events::read_appended(&path, 4).expect("read the tail");
    assert_eq!(appended.next, 8);
    assert_eq!(appended.lines, vec![b"two".to_vec()]);
    let nothing = events::read_appended(&path, 8).expect("read the tail");
    assert_eq!((nothing.next, nothing.lines.len()), (8, 0), "half a line is not answered");

    write_file(&path, b"new\n");
    let replaced = events::read_appended(&path, 8).expect("read the tail");
    assert_eq!(replaced.next, 4, "a shorter file was replaced");
    assert_eq!(replaced.lines, vec![b"new".to_vec()]);
}

/// A journal line longer than one answer is skipped, so the run page moves on to the records after it. Without the
/// skip, the answer kept `next` at the line's start with `more` false, and the page asked for the same offset for ever.
#[test]
fn the_run_route_moves_past_a_journal_line_longer_than_one_answer() {
    let scratch = Scratch::default();
    let path = scratch.dir().join("journal.ndjson");
    let first = r#"{"event":"first"}"#;
    let last = r#"{"event":"last"}"#;
    let envelope = r#"{"event":"long","pad":""}"#;
    let pad_length = usize::try_from(journals::MAX_RECORDS_READ).unwrap() + 1 - envelope.len();
    let long = format!(r#"{{"event":"long","pad":"{}"}}"#, "a".repeat(pad_length));
    assert_eq!(long.len() as u64, journals::MAX_RECORDS_READ + 1);
    write_file(&path, format!("{first}\n{long}\n{last}\n").as_bytes());
    let size = fs::metadata(&path).unwrap().len();

    let mut records = Vec::new();
    let mut from = 0;
    for _ in 0..4 {
        let answer = journals::read_records(&path, from).expect("read the journal");
        assert!(answer.next > from, "the answer from {from} did not move");
        records.extend(answer.records.iter().map(|record| record.get().to_owned()));
        from = answer.next;
        if !answer.more {
            break;
        }
    }
    assert_eq!(records, [first, last]);
    assert_eq!(from, size, "the page did not reach the end of the journal");

    // A line still being written is waited for, not skipped.
    write_file(&path, br#"{"event":"half"#);
    let partial = journals::read_records(&path, 0).expect("read the journal");
    assert_eq!((partial.next, partial.more, partial.records.len()), (0, false, 0));
}
