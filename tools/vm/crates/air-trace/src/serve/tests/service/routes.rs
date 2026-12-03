//! The routes that the site reads, against the recorded transcript.

use super::*;

// --- the contract with the site ------------------------------------------------------------------------------

/// The transcript of the routes the docs site reads, a file of the trace testdata: each request, its status, the
/// headers the site relies on and the shape of its answer, then the first frame of the event stream and a
/// `bundle-append`. The site's `src/trace/runJournal.test.ts` reads the same file. `UPDATE_EXPECT=1` rewrites it.
const SERVE_TRANSCRIPT: &str = "serve-transcript.json";

/// The headers a transcript keeps. An `ETag` and a `Last-Modified` change from one run to the next.
const TRANSCRIPT_HEADERS: [&str; 5] = ["accept-ranges", "cache-control", "content-range", "content-type", "x-air-trace"];

/// The shape of a JSON value: the type name of a scalar, the shape of each field of an object, and the shapes of the
/// elements of an array merged into one.
fn shape(value: &Value) -> Value {
    match value {
        Value::Null => json!("null"),
        Value::Bool(_) => json!("boolean"),
        Value::Number(_) => json!("number"),
        Value::String(_) => json!("string"),
        Value::Array(items) => Value::Array(items.iter().map(shape).reduce(merge).into_iter().collect()),
        Value::Object(fields) => Value::Object(fields.iter().map(|(name, value)| (name.clone(), shape(value))).collect()),
    }
}

/// Two shapes as one: the fields of both objects, the merged elements of both arrays, and otherwise both shapes as
/// `{"oneOf": [...]}` in a fixed order.
fn merge(left: Value, right: Value) -> Value {
    match (left, right) {
        (left, right) if left == right => left,
        (Value::Object(mut left), Value::Object(right)) if !left.contains_key("oneOf") && !right.contains_key("oneOf") => {
            for (name, value) in right {
                let merged = match left.remove(&name) {
                    Some(existing) => merge(existing, value),
                    None => value,
                };
                left.insert(name, merged);
            }
            Value::Object(left)
        }
        (Value::Array(left), Value::Array(right)) => Value::Array(left.into_iter().chain(right).reduce(merge).into_iter().collect()),
        (left, right) => {
            let alternatives = |value: Value| match value {
                Value::Object(mut fields) if fields.contains_key("oneOf") => match fields.remove("oneOf") {
                    Some(Value::Array(items)) => items,
                    _ => Vec::new(),
                },
                other => vec![other],
            };
            let mut all: Vec<Value> = alternatives(left).into_iter().chain(alternatives(right)).collect();
            all.sort_by_key(Value::to_string);
            all.dedup();
            json!({ "oneOf": all })
        }
    }
}

/// One answer of the transcript: the request as the site sends it, the status, the kept headers, and the shape of a
/// whole JSON body or the size of any other body, a range of a JSON Lines file included.
fn transcribed(request: &str, answer: &Answer) -> Value {
    let headers: serde_json::Map<String, Value> = TRANSCRIPT_HEADERS
        .iter()
        .filter_map(|name| {
            let value = answer.headers.get(*name)?.to_str().ok()?;
            // The size of a golden bundle file is the recorder's to change, not the server's.
            let value = match value.split_once('/') {
                Some((range, _)) if *name == "content-range" => format!("{range}/<size>"),
                _ => value.to_owned(),
            };
            Some(((*name).to_owned(), json!(value)))
        })
        .collect();
    let body = if answer.status != StatusCode::PARTIAL_CONTENT && answer.header(header::CONTENT_TYPE).starts_with("application/json") {
        shape(&answer.json())
    } else {
        json!(format!("{} bytes", answer.body.len()))
    };
    json!({ "request": request, "status": answer.status.as_u16(), "headers": headers, "body": body })
}

/// One frame of the event stream in the transcript: its name and the shape of its data.
fn transcribed_frame(frame: &SseEvent) -> Value {
    let data: Value = serde_json::from_str(&frame.data).unwrap_or_else(|error| panic!("{} carried {}: {error}", frame.name, frame.data));
    json!({ "event": frame.name, "data": shape(&data) })
}

// Every route the site reads answers what the transcript holds: the site's test reads the same file, so a change of a
// path, a header or a field on either side fails a test.
#[tokio::test(flavor = "multi_thread")]
async fn the_routes_answer_what_the_site_reads() {
    let fixture = new_fixture();
    let runs_dir = fixture.scratch.dir();
    write_journal(
        &runs_dir,
        "run-1",
        &[run_started("run-1", "run", &["flow-x"]), Progress::Note("leasing".to_owned())],
    );
    let mut settings = test_settings(&fixture.scratch, fixture_roots(&fixture));
    settings.runs_dirs = vec![local_runs(&runs_dir)];
    let manifest = fixture.manifest.clone();
    settings.resolve = Arc::new(move |_: &Path, input: crate::plan::Input| {
        if input.text == "nothing" {
            anyhow::bail!("nothing maps nothing");
        }
        Ok(plan_of(&manifest))
    });
    let served = start_server(settings).await;
    let runs = served.list_runs().await;
    let directory = str_of(&scenario_by(&runs, |scenario| scenario["runId"] == "run-dir")["url"]).to_owned();
    let zipped = str_of(&scenario_by(&runs, is_zip)["url"]).to_owned();
    let json_post = |body: &str| {
        request(
            Method::POST,
            PLAN_ROUTE,
            &[("content-type", "application/json")],
            Body::from(body.to_owned()),
        )
    };
    let file_post = request(
        Method::POST,
        &format!("{PLAN_ROUTE}?fileName=flow-x.txt"),
        &[("content-type", "application/octet-stream")],
        Body::from("flow text"),
    );

    let routes = vec![
        transcribed(&format!("GET {RUNS_ROUTE}"), &served.get(RUNS_ROUTE, &[]).await),
        transcribed(
            &format!("GET {RUN_ROUTE}<runId>?from=0"),
            &served.get(&format!("{RUN_ROUTE}run-1?from=0"), &[]).await,
        ),
        transcribed(&format!("GET {BUNDLE_ROUTE}<directory id>/"), &served.get(&directory, &[]).await),
        transcribed(
            &format!("GET {BUNDLE_ROUTE}<directory id>/{MANIFEST_FILE}"),
            &served.get(&format!("{directory}{MANIFEST_FILE}"), &[]).await,
        ),
        transcribed(
            &format!("GET {BUNDLE_ROUTE}<directory id>/{SPANS_FILE} Range: bytes=0-9"),
            &served.get(&format!("{directory}{SPANS_FILE}"), &[("range", "bytes=0-9")]).await,
        ),
        transcribed(&format!("GET {BUNDLE_ROUTE}<zip id>/"), &served.get(&zipped, &[]).await),
        transcribed(
            &format!(
                "GET {BUNDLE_ROUTE}<zip id>/{} Range: bytes=0-3",
                snap_image_path(1, StillEncoding::Lossless)
            ),
            &served
                .get(
                    &format!("{zipped}{}", snap_image_path(1, StillEncoding::Lossless)),
                    &[("range", "bytes=0-3")],
                )
                .await,
        ),
        transcribed(
            &format!("POST {PLAN_ROUTE} {{text}}"),
            &served.send(json_post(r#"{"text":"flow-x"}"#)).await,
        ),
        transcribed(
            &format!("POST {PLAN_ROUTE}?fileName=<name> application/octet-stream"),
            &served.send(file_post).await,
        ),
        transcribed(
            &format!("POST {PLAN_ROUTE} {{text}} refused"),
            &served.send(json_post(r#"{"text":"nothing"}"#)).await,
        ),
    ];

    let mut events = served.subscribe().await;
    let opened = transcribed(&format!("GET {EVENTS_ROUTE}"), &events.opened);
    let ready = transcribed_frame(events.ready.as_ref().expect("the stream opened with ready"));
    let mut logs = fs::OpenOptions::new()
        .append(true)
        .open(fixture.running_dir.join(LOGS_FILE))
        .expect("open the running bundle's logs");
    logs.write_all(b"{\"appended\":1}\n").expect("append");
    drop(logs);
    let appended = transcribed_frame(&events.wait_for(&["bundle-append"]).await);

    let transcript = json!({ "routes": routes, "events": { "opened": opened, "frames": [ready, appended] } });
    let text = serde_json::to_string_pretty(&transcript).expect("the transcript encodes") + "\n";
    let path = std::path::absolute(avl_testkit::traces::path(SERVE_TRANSCRIPT)).expect("an absolute path");
    expect_test::expect_file![path].assert_eq(&text);
}
