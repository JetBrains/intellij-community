//! The push of the plugin files: the missing digests and the bounded concurrency of the uploads.

use pretty_assertions::assert_eq;

use super::*;

// The push offers the context plugin files and the lane inputs by digest, and uploads only what the guest does not
// hold. The two documents of the fixture are one jar, so their digest is offered once.
#[tokio::test]
async fn push_jars_uploads_only_missing_digests() {
    let (fixture, prep, state) = executing().await;
    let ctx = Ctx::background();
    assert_eq!(push_jars(&ctx, fixture.host.daemon(), &state, &prep, &[]).await.unwrap(), 0);
    let documents = prep.lane_inputs[2].host.sha256.clone();
    let plugin = prep.plugin_files[0].host.sha256.clone();
    let agent = prep.lane_inputs[0].host.sha256.clone();
    let genui = prep.lane_inputs[1].host.sha256.clone();
    fixture.daemon.script().missing = vec![documents.clone()];
    assert_eq!(push_jars(&ctx, fixture.host.daemon(), &state, &prep, &[]).await.unwrap(), 1);
    {
        let script = fixture.daemon.script();
        assert_eq!(script.uploads.len(), 1);
        assert!(script.uploads[0].contains(&documents), "the upload names the digest");
        let body: Value = serde_json::from_slice(&script.jars_body).unwrap();
        assert_eq!(body, json!({ "jars": [plugin, agent, genui, documents] }));
    }
    fixture.daemon.script().missing = vec![plugin.clone()];
    assert_eq!(push_jars(&ctx, fixture.host.daemon(), &state, &prep, &[]).await.unwrap(), 1);
    {
        let script = fixture.daemon.script();
        assert!(
            script.uploads[1].contains(&plugin),
            "a changed plugin file travels by the same push"
        );
    }
    fixture.daemon.script().missing = vec![agent.clone()];
    assert_eq!(push_jars(&ctx, fixture.host.daemon(), &state, &prep, &[]).await.unwrap(), 1);
    assert!(
        fixture.daemon.script().uploads[2].contains(&agent),
        "a changed fake agent travels by the same push"
    );
}

// A plugin file or a lane input whose bytes equal another pushed file is offered and uploaded once. The two documents
// of the fixture are one jar already.
#[tokio::test]
async fn a_digest_that_two_files_share_is_offered_once() {
    let (fixture, mut prep, state) = executing().await;
    prep.plugin_files[0].host = prep.lane_inputs[2].host.clone();
    prep.lane_inputs[0].host = prep.lane_inputs[2].host.clone();
    prep.lane_inputs[1].host = prep.lane_inputs[2].host.clone();
    let sha = prep.lane_inputs[2].host.sha256.clone();
    fixture.daemon.script().missing = vec![sha.clone()];
    assert_eq!(
        push_jars(&Ctx::background(), fixture.host.daemon(), &state, &prep, &[])
            .await
            .unwrap(),
        1
    );
    let body: Value = serde_json::from_slice(&fixture.daemon.script().jars_body).unwrap();
    assert_eq!(body, json!({ "jars": [sha] }));
}

/// A build whose context plugin files are `count` jars of `size` bytes each, every one missing on the guest, written
/// under `directory`. The lane inputs stay, and the guest holds them.
fn missing_plugin_files(fixture: &Fixture, prep: &mut PreparedBuild, directory: &Path, count: usize, size: usize) {
    prep.plugin_files.clear();
    for index in 0..count {
        let content = vec![u8::try_from(index).expect("a small index"); size];
        let path = directory.join(format!("part-{index}.jar"));
        fs::write(&path, &content).unwrap();
        let sha256 = avl_report::digest::sha256_file(&path).unwrap();
        prep.plugin_files.push(PluginFile {
            destination: format!("bridge/lib/part-{index}.jar"),
            host: PathDigest::new(path.to_string_lossy(), sha256),
        });
    }
    fixture.daemon.script().missing = prep.plugin_files.iter().map(|file| file.host.sha256.clone()).collect();
}

/// Waits until the double holds `count` uploads at once, or fails the test after 30 s.
async fn wait_for_uploads_in_flight(fixture: &Fixture, count: usize) {
    let deadline = Instant::now() + Duration::from_secs(30);
    while fixture.daemon.script().uploads_in_flight < count {
        assert!(Instant::now() < deadline, "{count} uploads never ran at once");
        tokio::time::sleep(Duration::from_millis(5)).await;
    }
}

/// How many relays the push opened into the guest: one for each new connection of the pool.
fn relays(fixture: &Fixture) -> usize {
    fixture.channel().calls_containing("relay ").len()
}

const MIB: usize = 1 << 20;

// One connection for each 8 MiB of jars begun, from one to four, so a push of at most 8 MiB opens no relay more.
#[test]
fn the_upload_concurrency_follows_the_bytes() {
    let step = BYTES_PER_UPLOAD_CONNECTION;
    for (bytes, expected) in [
        (0, 1),
        (1, 1),
        (step, 1),
        (step + 1, 2),
        (2 * step, 2),
        (2 * step + 1, 3),
        (3 * step + 1, MAX_PARALLEL_UPLOADS),
        (u64::MAX, MAX_PARALLEL_UPLOADS),
    ] {
        assert_eq!(upload_concurrency(bytes), expected, "{bytes} bytes");
    }
}

// A push of at most 8 MiB uploads over the one connection the `/jars` query opened: one relay in all.
#[tokio::test]
async fn a_small_push_opens_no_relay_more() {
    let (fixture, mut prep, state) = executing().await;
    let directory = tempfile::tempdir().unwrap();
    missing_plugin_files(&fixture, &mut prep, directory.path(), 4, 64 * 1024);
    let pushed = push_jars(&Ctx::background(), fixture.host.daemon(), &state, &prep, &[]).await;
    assert_eq!(pushed.unwrap(), 4);
    assert_eq!(relays(&fixture), 1, "{:?}", fixture.channel().lines());
    assert_eq!(fixture.daemon.script().uploads.len(), 4);
}

// 15 MiB of jars travel two at a time over two relays, and every missing jar arrives. The answer is a count, so the
// order in which the uploads end changes nothing in it.
#[tokio::test]
async fn the_plugin_files_upload_with_a_bounded_concurrency() {
    let (fixture, mut prep, state) = executing().await;
    let directory = tempfile::tempdir().unwrap();
    missing_plugin_files(&fixture, &mut prep, directory.path(), 3, 5 * MIB);
    let hold = CancellationToken::new();
    fixture.daemon.script().upload_hold = Some(hold.clone());
    let ctx = Ctx::background();
    let push = push_jars(&ctx, fixture.host.daemon(), &state, &prep, &[]);
    let release = async {
        wait_for_uploads_in_flight(&fixture, 2).await;
        hold.cancel();
    };
    let (pushed, ()) = tokio::join!(push, release);
    assert_eq!(pushed.unwrap(), 3);
    assert_eq!(fixture.daemon.script().max_uploads_in_flight, 2);
    assert_eq!(relays(&fixture), 2, "{:?}", fixture.channel().lines());
    let mut uploaded: Vec<String> = fixture.daemon.script().uploads.clone();
    uploaded.sort();
    let mut expected: Vec<String> = prep
        .plugin_files
        .iter()
        .map(|file| wire::upload_jar(&file.host.sha256).path.into_owned())
        .collect();
    expected.sort();
    assert_eq!(uploaded, expected);
}

// The first upload that fails ends the push with its own refusal, and the uploads still in flight end with it: the
// double holds them open, so a push that waited for them would never return.
#[tokio::test]
async fn a_failed_upload_ends_the_others_and_keeps_its_refusal() {
    let (fixture, mut prep, state) = executing().await;
    let directory = tempfile::tempdir().unwrap();
    missing_plugin_files(&fixture, &mut prep, directory.path(), 2, 8 * MIB);
    let refused = prep.plugin_files[1].host.clone();
    {
        let mut script = fixture.daemon.script();
        script.upload_hold = Some(CancellationToken::new());
        script.upload_refused = Some((refused.sha256.clone(), 500));
    }
    let ctx = Ctx::background();
    let push = push_jars(&ctx, fixture.host.daemon(), &state, &prep, &[]);
    let refusal = tokio::time::timeout(Duration::from_secs(60), push)
        .await
        .expect("the push waited for the uploads that were still in flight")
        .expect_err("a refused upload was accepted");
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("daemon_push_failed", Exit::SOFTWARE));
    assert_eq!(refusal.message, format!("uploading {} returned 500", refused.path));
}
