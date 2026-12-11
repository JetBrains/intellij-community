//! The plan route and its refusal outside a checkout.

use pretty_assertions::assert_eq;

use super::*;

// --- the planner ---------------------------------------------------------------------------------------------

#[tokio::test(flavor = "multi_thread")]
async fn plan_joins_the_resolved_scenarios_with_the_bundles_on_disk() {
    let fixture = new_fixture();
    let mut settings = test_settings(&fixture.scratch, fixture_roots(&fixture));
    let received = Arc::new(Mutex::new(None));
    let manifest = fixture.manifest.clone();
    settings.resolve = {
        let received = Arc::clone(&received);
        Arc::new(move |_: &Path, input: crate::plan::Input| {
            let broken = input.text == "broken";
            *received.lock().expect("the received lock") = Some(input);
            if broken {
                anyhow::bail!("nothing maps broken");
            }
            Ok(plan_of(&manifest))
        })
    };
    let served = start_server(settings).await;
    let received = || received.lock().expect("the received lock").clone().expect("the planner was asked");
    let post = |uri: &str, content_type: &str, body: &str| {
        request(Method::POST, uri, &[("content-type", content_type)], Body::from(body.to_owned()))
    };

    // Text, as the viewer sends what was typed or pasted.
    let answer = served
        .send(post(PLAN_ROUTE, "application/json", r#"{"text":"flow-rename-session"}"#))
        .await;
    assert_eq!(answer.status, StatusCode::OK, "{}", answer.text());
    let input = received();
    assert_eq!(
        (input.text.as_str(), input.file_name.as_str(), input.content.as_slice()),
        ("flow-rename-session", "", &b""[..])
    );
    let result = answer.json();
    assert_eq!(result["classes"].as_array().map(Vec::len), Some(1), "the plan lost its fields");
    assert_eq!(result["scenarios"].as_array().map(Vec::len), Some(1), "the plan lost its fields");
    let mut kinds: Vec<String> = result["existing"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|existing| format!("{}/{}", str_of(&existing["runId"]), str_of(&existing["source"]["kind"])))
        .collect();
    kinds.sort();
    assert_eq!(kinds, vec![format!("{}/zip", fixture.manifest.run_id), "run-dir/dir".to_owned()]);

    // A dropped file, as the viewer sends one: its bytes as the body and its name in the query.
    let raw = served
        .send(post(
            &format!("{PLAN_ROUTE}?fileName=flow-rename%20session.txt"),
            "application/octet-stream",
            "raw flow text",
        ))
        .await;
    assert_eq!(raw.status, StatusCode::OK, "{}", raw.text());
    let input = received();
    assert_eq!(
        (input.file_name.as_str(), input.content.as_slice()),
        ("flow-rename session.txt", &b"raw flow text"[..])
    );
    let nameless = served.send(post(PLAN_ROUTE, "application/octet-stream", "no name")).await;
    assert_eq!(nameless.status, StatusCode::BAD_REQUEST);
    assert!(nameless.text().contains("?fileName="), "{}", nameless.text());
    assert_eq!(nameless.json()["code"], "plan_request_unreadable", "{}", nameless.text());

    // A file in the JSON body, its name and its bytes in base64, is a request no viewer sends any more.
    let unknown = served
        .send(post(
            PLAN_ROUTE,
            "application/json",
            r#"{"fileName":"x.txt","contentBase64":"eA=="}"#,
        ))
        .await;
    assert_eq!(
        unknown.status,
        StatusCode::BAD_REQUEST,
        "an unknown field is refused: {}",
        unknown.text()
    );
    assert_eq!(unknown.json()["code"], "plan_request_unreadable", "{}", unknown.text());
    let refused = served.send(post(PLAN_ROUTE, "application/json", r#"{"text":"broken"}"#)).await;
    assert_eq!(refused.status, StatusCode::UNPROCESSABLE_ENTITY);
    // The site reads `error`; `code` is the half a caller branches on.
    let answer = refused.json();
    assert!(
        answer["error"].as_str().is_some_and(|error| error.contains("nothing maps broken")),
        "{answer}"
    );
    assert_eq!(answer["code"], "plan_failed", "{answer}");
}

/// A server started outside a checkout refuses a plan with `no_checkout`.
#[tokio::test(flavor = "multi_thread")]
async fn plan_outside_a_checkout_is_refused_with_its_code() {
    let scratch = Scratch::default();
    let mut settings = test_settings(&scratch, vec![Root::new(RootKind::Flag, scratch.dir())]);
    settings.repo_root = None;
    let served = start_server(settings).await;
    let answer = served
        .send(request(
            Method::POST,
            PLAN_ROUTE,
            &[("content-type", "application/json")],
            Body::from(r#"{"text":"flow-x"}"#),
        ))
        .await;
    assert_eq!(answer.status, StatusCode::UNPROCESSABLE_ENTITY);
    let refused = answer.json();
    assert_eq!(refused["code"], "no_checkout", "{refused}");
    assert!(
        refused["error"].as_str().is_some_and(|error| error.contains("needs the checkout")),
        "{refused}"
    );
}
