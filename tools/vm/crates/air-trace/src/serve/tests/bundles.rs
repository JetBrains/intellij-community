//! The runs list and the files of a bundle: a zip entry, a zip inside a zip, a directory bundle and the traversal refusal.

use pretty_assertions::assert_eq;

use super::*;

/// The file the example's last snapshot names, which is the bundle's thumbnail.
fn example_last_picture() -> String {
    let logs = example_file(LOGS_FILE);
    let mut picture = None;
    for line in logs.split(|byte| *byte == b'\n').filter(|line| !line.is_empty()) {
        let data = decode_logs_line(line).expect("a golden log line decodes");
        for record in data
            .resource_logs
            .iter()
            .flat_map(|resource| &resource.scope_logs)
            .flat_map(|scope| &scope.log_records)
        {
            if record.event_name == event::SNAPSHOT {
                picture = lookup_str(&record.attributes, attr::SNAPSHOT_IMAGE).map(str::to_owned);
            }
        }
    }
    picture.expect("the example's last snapshot names a picture")
}

// --- the listing ---------------------------------------------------------------------------------------------

#[tokio::test(flavor = "multi_thread")]
async fn runs_list_directory_and_zip_bundles_grouped_by_run() {
    let fixture = new_fixture();
    let served = start_server(test_settings(&fixture.scratch, fixture_roots(&fixture))).await;
    let runs = served.list_runs().await;
    let manifest = &fixture.manifest;

    let roots = runs["roots"].as_array().expect("roots is a list");
    assert_eq!(roots.len(), 2, "{runs}");
    assert_eq!(
        (&roots[0]["exists"], &roots[0]["bundles"], &roots[1]["bundles"]),
        (&json!(true), &json!(3), &json!(1)),
        "3 bundles in the directory root and 1 in the zip root"
    );
    let run_ids: BTreeSet<&str> = runs["runs"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|run| str_of(&run["runId"]))
        .collect();
    assert_eq!(run_ids, BTreeSet::from([manifest.run_id.as_str(), "run-dir", "run-stale"]));

    let zipped = scenario_by(&runs, is_zip);
    let want_entry = format!(
        "{ROOT_DIR_NAME}/{}/",
        bundle_path(&manifest.run_id, &manifest.test_class, &manifest.scenario)
    );
    assert_eq!(zipped["source"]["path"], json!(real(&fixture.zip_path).to_string_lossy()));
    assert_eq!(zipped["source"]["entry"], json!(want_entry));
    assert_eq!(zipped["status"], "passed");
    assert_eq!(zipped["flow"], json!(manifest.flow));
    assert_eq!((&zipped["lane"], &zipped["launcher"]), (&json!("UI"), &json!("daemon")));
    assert_eq!(zipped["startedAt"], json!(manifest.started_at));
    assert_eq!(zipped["durationMs"], json!(manifest.duration_ms));
    assert_eq!(zipped["thumbnail"], json!(example_last_picture()));
    assert_eq!(zipped["hasVideo"], json!(false));
    assert_eq!(zipped["capture"]["source"], "x11");
    let id = str_of(&zipped["id"]);
    assert_eq!(id.len(), 20, "the id is ten bytes of hex");
    assert_eq!(zipped["url"], json!(format!("/__air/bundle/{id}/")));

    let failed = scenario_by(&runs, |scenario| scenario["runId"] == "run-dir");
    assert_eq!(
        (&failed["status"], &failed["source"]["kind"], &failed["thumbnail"]),
        (&json!("failed"), &json!("dir"), &json!(example_last_picture()))
    );

    // The running bundle's run id, scenario and start come from its first log line.
    let running = scenario_by(&runs, |scenario| scenario["testClass"] == "AirLiveTest");
    assert_eq!(running["status"], "running");
    assert_eq!(running["runId"], json!(manifest.run_id));
    assert_eq!(running["scenario"], json!(manifest.scenario));
    assert_eq!(running["lane"], "UI");
    assert_eq!(running["startedAt"], json!(manifest.started_at));
    // With nothing to read, the stale bundle's names come from its path.
    let stale = scenario_by(&runs, |scenario| scenario["runId"] == "run-stale");
    assert_eq!(
        (&stale["status"], &stale["testClass"], &stale["scenario"]),
        (&json!("truncated"), &json!("AirStaleTest"), &json!("stale-scenario"))
    );

    for run in runs["runs"].as_array().into_iter().flatten() {
        let run_id = str_of(&run["runId"]);
        let want = match run_id {
            "run-dir" => "failed",
            "run-stale" => "truncated",
            _ => "running",
        };
        assert_eq!(run["status"], want, "run {run_id}");
    }

    // The same bundle at the same place keeps its id across servers.
    let other = start_server(test_settings(&fixture.scratch, fixture_roots(&fixture))).await;
    let again = scenario_by(&other.list_runs().await, is_zip);
    assert_eq!(again["id"], zipped["id"]);
}

/// The controller's pulled zips are found by their glob alone, and a match that links out of the runtime root is
/// not served.
#[tokio::test(flavor = "multi_thread")]
async fn the_vm_reports_root_finds_pulled_iteration_zips() {
    let fixture = new_fixture();
    let runtime_root = fixture.scratch.dir();
    let workers = runtime_root.join("workers");
    let traces = workers.join("air-linux-1").join("reports").join("run-1").join("traces");
    write_file(&traces.join("iter-1.zip"), &fs::read(&fixture.zip_path).expect("read the zip"));
    write_file(&workers.join("air-linux-1").join("tart.log"), b"not walked");
    #[cfg(unix)]
    std::os::unix::fs::symlink(&fixture.zip_path, traces.join("linked.zip")).expect("link a zip");
    let roots = default_roots(None, Ok(&runtime_root));
    let kinds: Vec<RootKind> = roots.iter().map(|root| root.kind).collect();
    assert_eq!(kinds, vec![RootKind::VmReports, RootKind::VmRuns], "without a checkout");
    let served = start_server(test_settings(&fixture.scratch, roots)).await;
    let runs = served.list_runs().await;
    assert_eq!(runs["roots"][0]["bundles"], 1, "the one pulled zip: {runs}");
    let found = scenario_by(&runs, |_| true);
    assert_eq!(found["source"]["path"], json!(real(&traces).join("iter-1.zip").to_string_lossy()));
}

/// A root reached through a link, like `out/bazel-testlogs`, keeps its last directory while the link is gone, which
/// is what Bazel does to that link between builds; a link that names another directory moves the root.
#[cfg(unix)]
#[tokio::test(flavor = "multi_thread")]
async fn a_root_keeps_its_directory_while_its_link_is_gone() {
    let fixture = new_fixture();
    let link = fixture.scratch.dir().join("bazel-testlogs");
    std::os::unix::fs::symlink(&fixture.zip_root, &link).expect("link the root");
    let served = start_server(test_settings(&fixture.scratch, vec![Root::new(RootKind::BazelTestlogs, &link)])).await;
    let before = served.list_runs().await;
    assert_eq!(before["runs"].as_array().map(Vec::len), Some(1), "{before}");
    fs::remove_file(&link).expect("remove the link");
    served.scan().await;
    let during = served.list_runs().await;
    assert_eq!(during["runs"], before["runs"], "with the link gone");
    assert_eq!(during["generation"], before["generation"]);
    assert_eq!(during["roots"][0]["exists"], true);
    std::os::unix::fs::symlink(fixture.scratch.dir(), &link).expect("link another directory");
    served.scan().await;
    let after = served.list_runs().await;
    assert_eq!(after["runs"], json!([]), "a link to another directory still lists the old runs");
}

// --- serving files -------------------------------------------------------------------------------------------

#[tokio::test(flavor = "multi_thread")]
async fn a_stored_zip_entry_is_served_in_ranges() {
    let fixture = new_fixture();
    let served = start_server(test_settings(&fixture.scratch, fixture_roots(&fixture))).await;
    let zipped = scenario_by(&served.list_runs().await, is_zip);
    let original = example_file(&snap_image_path(1, StillEncoding::Lossless));
    let url = format!("{}{}", str_of(&zipped["url"]), snap_image_path(1, StillEncoding::Lossless));

    let answer = served.get(&url, &[("range", "bytes=0-11")]).await;
    assert_eq!(answer.status, StatusCode::PARTIAL_CONTENT, "{}", answer.text());
    assert_eq!(answer.header(header::CONTENT_RANGE), format!("bytes 0-11/{}", original.len()));
    assert_eq!(answer.body, original[..12]);
    assert_eq!((&answer.body[..4], &answer.body[8..12]), (&b"RIFF"[..], &b"WEBP"[..]));
    assert_eq!(answer.header(header::CONTENT_TYPE), "image/webp");

    let open = served.get(&url, &[("range", "bytes=100-")]).await;
    assert_eq!(open.status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(open.body, original[100..], "an open range");
    let etag = open.header(header::ETAG).to_owned();
    let revalidated = served.get(&url, &[("if-none-match", &etag)]).await;
    assert_eq!(revalidated.status, StatusCode::NOT_MODIFIED, "a revalidation with the entry's tag");
}

#[tokio::test(flavor = "multi_thread")]
async fn a_deflated_zip_entry_is_served_whole_and_in_ranges_through_the_cache() {
    let fixture = new_fixture();
    let settings = test_settings(&fixture.scratch, fixture_roots(&fixture));
    let cache = settings.cache_dir.clone();
    let served = start_server(settings).await;
    let zipped = scenario_by(&served.list_runs().await, is_zip);
    let base = str_of(&zipped["url"]).to_owned();

    let spans = example_file(SPANS_FILE);
    let whole = served.get(&format!("{base}{SPANS_FILE}"), &[]).await;
    assert_eq!(whole.status, StatusCode::OK, "{}", whole.text());
    assert_eq!(whole.body, spans);
    assert_eq!(whole.header(header::CONTENT_LENGTH), spans.len().to_string());
    let cached = || fs::read_dir(&cache).map_or(0, Iterator::count);
    assert_eq!(cached(), 0, "a whole read filled the inflate cache");

    let logs = example_file(LOGS_FILE);
    let ranged = served.get(&format!("{base}{LOGS_FILE}"), &[("range", "bytes=10-19")]).await;
    assert_eq!(ranged.status, StatusCode::PARTIAL_CONTENT, "{}", ranged.text());
    assert_eq!(ranged.body, logs[10..20]);
    assert_eq!(cached(), 1, "a ranged read leaves the zip's one cache directory");
}

/// TeamCity's `bazel.logs.zip` holds Bazel's `outputs.zip`, deflated. The inner zip is extracted into the cache once,
/// and its entries are served from there: a stored one in place, a deflated one through the inflate cache.
#[tokio::test(flavor = "multi_thread")]
async fn a_zip_inside_a_zip_is_served_from_its_extraction() {
    let fixture = new_fixture();
    let outer = fixture.scratch.dir().join("bazel.logs.zip");
    let mut writer = zip::ZipWriter::new(File::create(&outer).expect("create the outer zip"));
    let inner_entry = "abc/execroot/_main/bazel-out/k8-fastbuild/testlogs/ui/ui_lane_test/test.outputs/outputs.zip";
    writer
        .start_file(inner_entry, zip::write::SimpleFileOptions::default())
        .expect("start the inner zip");
    io::copy(&mut File::open(&fixture.zip_path).expect("open outputs.zip"), &mut writer).expect("copy outputs.zip");
    writer.finish().expect("finish the outer zip");
    let settings = test_settings(&fixture.scratch, vec![Root::new(RootKind::Flag, &outer)]);
    let cache = settings.cache_dir.clone();
    let served = start_server(settings).await;

    let listed = served.list_runs().await;
    let scenario = scenario_by(&listed, is_zip);
    assert_eq!(
        scenario["source"]["path"],
        format!("{}!/{inner_entry}", real(&outer).to_string_lossy())
    );
    assert_eq!(fs::read_dir(&cache).map_or(0, Iterator::count), 1, "the extraction is in the cache");
    let base = str_of(&scenario["url"]).to_owned();
    let original = example_file(&snap_image_path(1, StillEncoding::Lossless));
    let image = served
        .get(
            &format!("{base}{}", snap_image_path(1, StillEncoding::Lossless)),
            &[("range", "bytes=0-11")],
        )
        .await;
    assert_eq!(image.status, StatusCode::PARTIAL_CONTENT, "{}", image.text());
    assert_eq!(image.body, original[..12]);
    let logs = served.get(&format!("{base}{LOGS_FILE}"), &[("range", "bytes=10-19")]).await;
    assert_eq!(logs.status, StatusCode::PARTIAL_CONTENT, "{}", logs.text());
    assert_eq!(logs.body, example_file(LOGS_FILE)[10..20]);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_directory_bundle_file_is_served() {
    let fixture = new_fixture();
    let served = start_server(test_settings(&fixture.scratch, fixture_roots(&fixture))).await;
    let failed = scenario_by(&served.list_runs().await, |scenario| scenario["runId"] == "run-dir");
    let url = format!("{}{}", str_of(&failed["url"]), snap_tree_path(3));
    let answer = served.get(&url, &[("range", "bytes=0-0")]).await;
    assert_eq!(answer.status, StatusCode::PARTIAL_CONTENT, "{}", answer.text());
    assert_eq!(answer.text(), "{");
    assert_eq!(answer.header(header::CONTENT_TYPE), "application/json; charset=utf-8");

    let listing = served.get(&format!("/__air/bundle/{}", str_of(&failed["id"])), &[]).await;
    assert_eq!(listing.status, StatusCode::OK, "{}", listing.text());
    let paths: Vec<String> = listing.json()["files"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|file| str_of(&file["path"]).to_owned())
        .collect();
    for want in [MANIFEST_FILE, SPANS_FILE, IDEA_LOG_FILE, &example_last_picture()] {
        assert!(paths.iter().any(|path| path == want), "the listing lacks {want}: {paths:?}");
    }
}

/// Nothing outside the roots is served: not by `..` in a bundle path, spelled or escaped, not by a symbolic link
/// inside a bundle, and not to a request addressed to another host.
#[tokio::test(flavor = "multi_thread")]
async fn traversal_is_refused() {
    let fixture = new_fixture();
    let outside = fixture.scratch.dir();
    let secret = outside.join("secret.txt");
    write_file(&secret, b"secret");
    // A symbolic link needs a privilege on Windows, so the link case is Unix only.
    #[cfg(unix)]
    std::os::unix::fs::symlink(&secret, fixture.failed_dir.join("escape.txt")).expect("link out of the bundle");

    let served = start_server(test_settings(&fixture.scratch, fixture_roots(&fixture))).await;
    let failed = scenario_by(&served.list_runs().await, |scenario| scenario["runId"] == "run-dir");
    let base = str_of(&failed["url"]);
    let mut targets = vec![
        format!("{base}../../../../../../../../etc/passwd"),
        format!("{base}snap/%2e%2e/%2e%2e/%2e%2e/%2e%2e/etc/passwd"),
        format!("{base}snap/..%2f..%2f..%2fetc%2fpasswd"),
    ];
    if cfg!(unix) {
        targets.push(format!("{base}escape.txt"));
    }
    for target in targets {
        let answer = served.get(&target, &[]).await;
        assert_eq!(answer.status, StatusCode::FORBIDDEN, "{target} answered {}", answer.text());
    }
    let elsewhere = served.get(RUNS_ROUTE, &[("host", "attacker.example:7357")]).await;
    assert_eq!(elsewhere.status, StatusCode::FORBIDDEN, "a request addressed to another host");
    let cross_site = served.get(RUNS_ROUTE, &[("sec-fetch-site", "cross-site")]).await;
    assert_eq!(cross_site.status, StatusCode::FORBIDDEN, "a cross-site request");
    for answer in [&elsewhere, &cross_site] {
        assert_eq!(answer.header(header::HeaderName::from_static("x-air-trace")), "serve");
    }
}
