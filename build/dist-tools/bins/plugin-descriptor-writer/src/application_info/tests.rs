// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The cases of the `--application-info` mode.

use std::path::Path;

use appinfo::APPLICATION_INFO_NAMESPACE;

use testkit::{TempDir, read_text, require_absent, write_file};

use crate::application_info::{ApplicationInfoRequest, parse_application_info_request, resolve_application_info};
use crate::test_support::{lines, mode_request, path_string, require_refused_request, run_request, testdata};

fn application_info_request(output: &Path, client: &str, product: &str) -> Vec<String> {
    vec![
        "--application-info".to_owned(),
        format!("--out={}", path_string(output)),
        format!("--client-application-info={}", testdata(&format!("application_info/{client}.xml"))),
        format!(
            "--product-application-info={}",
            testdata(&format!("application_info/{product}.xml"))
        ),
    ]
}

/// The expected files hold the bytes that the Kotlin tool wrote before its removal, without a final newline. The build
/// markers stay in them, because a distribution that Bazel builds stamps no build number.
///
/// The prefixed case finds the elements of the application-info namespace by URI, whatever prefix a file binds to it.
/// Its expected file is the Kotlin output without `branchName`, because only a refused override adds that attribute.
///
/// The two keymap cases have hand-written expected files. The `keymap` element of the frontend follows the host, and a
/// `keymap` of another namespace stays.
#[test]
fn application_info_matches_kotlin() {
    for (name, client, product, want) in [
        ("defaults", "client", "product", "default"),
        ("remove attributes", "client", "sparse-product", "sparse"),
        ("empty attributes", "client", "empty-product", "empty"),
        ("namespace prefixes", "prefixed-client", "prefixed-product", "prefixed"),
        ("keymap", "keymap-client", "keymap-product", "keymap"),
        ("keymap removed", "keymap-client", "product", "keymap-removed"),
    ] {
        let dir = TempDir::new();
        let dir = dir.path();
        let output = dir.join("out").join("application-info.xml");
        let request = application_info_request(&output, client, product);
        assert_eq!(run_request(dir, &request), 0, "{name}");
        assert_eq!(
            read_text(&output),
            read_text(Path::new(&testdata(&format!("application_info/{want}.expected.xml")))),
            "{name}"
        );
    }
}

/// An installer build stamps the build number and the build date of the frontend, as `computeAppInfoXml` does for the
/// client template. The product code is the prefix of the build number of the template, as in
/// `remote-dev/frontend-customization/resources/idea/JetBrainsClientApplicationInfo.xml`.
#[test]
fn application_info_stamps_the_build_number_and_the_build_date() {
    let dir = TempDir::new();
    let dir = dir.path();
    let client = dir.join("client.xml");
    write_file(
        &client,
        format!(
            "<component xmlns=\"{APPLICATION_INFO_NAMESPACE}\">\n  <version major=\"2026\" minor=\"3\" eap=\"true\"/>\n  <build number=\"JBC-__BUILD__\" date=\"__BUILD_DATE__\"/>\n  <names product=\"JetBrainsClient\" fullname=\"JetBrains Client\"/>\n  <note n=\"__BUILD_NUMBER__\"/>\n</component>\n"
        ),
    );
    let build_number = dir.join("build.txt");
    write_file(&build_number, "271.4478");
    let output = dir.join("out.xml");
    let request = |stamps: &[&str]| {
        let mut request = vec![
            "--application-info".to_owned(),
            format!("--out={}", path_string(&output)),
            format!("--client-application-info={}", path_string(&client)),
            format!("--product-application-info={}", testdata("application_info/product.xml")),
        ];
        request.extend(lines(stamps));
        request
    };

    // 2026-12-04T08:59:00Z.
    let stamped = request(&[
        &format!("--build-number={}", path_string(&build_number)),
        "--build-date-seconds=1796374740",
    ]);
    assert_eq!(run_request(dir, &stamped), 0);
    let text = read_text(&output);
    assert!(text.contains("<build number=\"JBC-271.4478\" date=\"202612040859\" "), "{text}");
    assert!(text.contains("<note n=\"JBC-271.4478\" />"), "{text}");

    // A build that sets only the build date keeps the markers of the build number.
    assert_eq!(run_request(dir, &request(&["--build-date-seconds=1796374740"])), 0);
    let text = read_text(&output);
    assert!(text.contains("<build number=\"JBC-__BUILD__\" date=\"202612040859\" "), "{text}");
    assert!(text.contains("<note n=\"__BUILD_NUMBER__\" />"), "{text}");

    // A build without the flags keeps every build marker.
    assert_eq!(run_request(dir, &request(&[])), 0);
    let text = read_text(&output);
    assert!(text.contains("<build number=\"JBC-__BUILD__\" date=\"__BUILD_DATE__\" "), "{text}");
}

/// A build number needs the product code of the template, as `ApplicationInfoPropertiesImpl` requires one.
#[test]
fn application_info_refuses_a_build_number_without_a_product_code() {
    let dir = TempDir::new();
    let dir = dir.path();
    let build_number = dir.join("build.txt");
    write_file(&build_number, "271.4478");
    let output = dir.join("out.xml");
    let mut request = application_info_request(&output, "client", "product");
    request.push(format!("--build-number={}", path_string(&build_number)));
    let values: Vec<&str> = request.iter().map(String::as_str).collect();
    let parsed = mode_request(&values).and_then(parse_application_info_request).unwrap();
    let error = resolve_application_info(&parsed).unwrap_err();
    assert!(
        format!("{error:#}").contains("the build number of the client template has no product code"),
        "{error:#}"
    );
    assert_eq!(run_request(dir, &request), 1);
    require_absent(&output);
}

#[test]
fn application_info_request_with_stamps_is_parsed() {
    let parsed = mode_request(&[
        "--application-info",
        "--out=o",
        "--client-application-info=c",
        "--product-application-info=p",
        "--build-number=build.txt",
        "--build-date-seconds=1796374740",
    ])
    .and_then(parse_application_info_request)
    .unwrap();
    assert_eq!(
        parsed,
        ApplicationInfoRequest {
            output: "o".into(),
            client_application_info: "c".into(),
            product_application_info: "p".into(),
            build_number: Some("build.txt".into()),
            build_date_seconds: Some(1_796_374_740),
        }
    );
}

#[test]
fn application_info_request_is_parsed() {
    let parsed = mode_request(&[
        "--out=out/client.xml",
        "--application-info",
        "--client-application-info=a file=1.xml",
        "--product-application-info=product.xml",
    ])
    .and_then(parse_application_info_request)
    .unwrap();
    assert_eq!(
        parsed,
        ApplicationInfoRequest {
            output: "out/client.xml".into(),
            client_application_info: "a file=1.xml".into(),
            product_application_info: "product.xml".into(),
            ..ApplicationInfoRequest::default()
        }
    );
}

#[test]
fn application_info_requires_files() {
    let required = ["--out", "--client-application-info", "--product-application-info"];
    for option in required {
        for value in ["missing", "empty", "valueless"] {
            let mut request = vec!["--application-info".to_owned()];
            for stated in required {
                if stated != option {
                    request.push(format!("{stated}=unused"));
                } else if value == "empty" {
                    request.push(format!("{stated}="));
                } else if value == "valueless" {
                    request.push(stated.to_owned());
                }
            }
            let values: Vec<&str> = request.iter().map(String::as_str).collect();
            let want = if value == "valueless" {
                format!("{option} takes a value")
            } else {
                format!("{option} is required")
            };
            require_refused_request(&format!("{option}/{value}"), &values, parse_application_info_request, &want);
        }
    }
}

#[test]
fn application_info_rejects_invalid_requests() {
    let valid = [
        "--application-info",
        "--out=o",
        "--client-application-info=c",
        "--product-application-info=p",
    ];
    let with = |extra: &'static str| [valid.as_slice(), &[extra]].concat();
    for (request, want) in [
        (
            vec!["--application-info", "--application-info"],
            "--application-info must be specified at most once",
        ),
        (vec!["--application-info", "--embedded-product"], "only one mode flag"),
        (vec!["--application-info=true"], "takes no value"),
        (
            vec!["--application-info", "--out=o", "--out=p"],
            "--out must be specified at most once",
        ),
        (with("--unknown=1"), "unknown option: --unknown"),
        (with("--source=client.xml"), "unknown option: --source"),
        (with("--build-number-file=build.txt"), "unknown option: --build-number-file"),
        (
            with("--build-date-seconds=soon"),
            "--build-date-seconds is not a number of seconds: 'soon'",
        ),
        (with("--product-code=JBC"), "unknown option: --product-code"),
    ] {
        require_refused_request(&format!("{request:?}"), &request, parse_application_info_request, want);
    }
}

/// No rule states the four override options. So this mode refuses each of them as an unknown option.
#[test]
fn application_info_refuses_the_overrides() {
    for option in [
        "--eap-override=true",
        "--version-suffix-override=Preview",
        "--nightly",
        "--branch-name=feature",
    ] {
        let dir = TempDir::new();
        let dir = dir.path();
        let output = dir.join("out.xml");
        let mut request = application_info_request(&output, "client", "product");
        request.push(option.to_owned());
        let values: Vec<&str> = request.iter().map(String::as_str).collect();
        let error = mode_request(&values).and_then(parse_application_info_request).unwrap_err();
        let name = option.split('=').next().unwrap_or(option);
        assert!(
            format!("{error:#}").contains(&format!("unknown option: {name}")),
            "{option}: {error:#}"
        );
        assert_eq!(run_request(dir, &request), 1, "{option}");
        require_absent(&output);
    }
}

#[test]
fn application_info_rejects_invalid_inputs() {
    let valid = format!("<component xmlns=\"{APPLICATION_INFO_NAMESPACE}\"><names fullname=\"Product\" /><version /><build /></component>");
    // (name, the input that changes, its content, whether it is missing, what the error says)
    let mut cases: Vec<(String, &str, String, bool, String)> = vec![
        ("missing client".into(), "client", String::new(), true, "client.xml".into()),
        ("missing product".into(), "product", String::new(), true, "product.xml".into()),
        (
            "no product name".into(),
            "product",
            valid.replace(" fullname=\"Product\"", ""),
            false,
            "no product name".into(),
        ),
        (
            "qualified product name".into(),
            "product",
            valid.replace("fullname=\"Product\"", "xmlns:p=\"urn:other\" p:fullname=\"Product\""),
            false,
            "the declaration xmlns:p below the root element is not supported".into(),
        ),
    ];
    for input in ["client", "product"] {
        let mut invalid: Vec<(String, String)> = vec![
            ("unclosed".into(), valid.strip_suffix("</component>").unwrap().to_owned()),
            ("mismatched".into(), valid.replace("</component>", "</invalid>")),
            ("second root".into(), format!("{valid}{valid}")),
            ("empty".into(), String::new()),
            (
                "no namespace".into(),
                valid.replace(&format!(" xmlns=\"{APPLICATION_INFO_NAMESPACE}\""), ""),
            ),
            ("wrong namespace".into(), valid.replace(APPLICATION_INFO_NAMESPACE, "urn:other")),
        ];
        for (child, content) in [
            ("names", "<names fullname=\"Product\" />"),
            ("version", "<version />"),
            ("build", "<build />"),
        ] {
            invalid.push((format!("missing {child}"), valid.replace(content, "")));
            invalid.push((format!("duplicate {child}"), valid.replace(content, &content.repeat(2))));
            invalid.push((
                format!("nested {child}"),
                valid.replace(content, &format!("<wrapper>{content}</wrapper>")),
            ));
            invalid.push((
                format!("unqualified {child}"),
                valid.replace(content, &format!("<{child} xmlns=\"\" />")),
            ));
            invalid.push((
                format!("duplicate prefixed {child}"),
                valid.replace(
                    content,
                    &format!("{content}<app:{child} xmlns:app=\"{APPLICATION_INFO_NAMESPACE}\" />"),
                ),
            ));
        }
        for (name, content) in invalid {
            cases.push((format!("{name}/{input}"), input, content, false, format!("{input}.xml")));
        }
    }
    for (name, changed, content, missing, want) in cases {
        let dir = TempDir::new();
        let dir = dir.path();
        let file = |input: &str| dir.join(format!("{input}.xml"));
        for (input, default) in [("client", valid.as_str()), ("product", valid.as_str())] {
            if input != changed {
                write_file(file(input), default);
            } else if !missing {
                write_file(file(input), &content);
            }
        }
        let output = dir.join("out.xml");
        let request = vec![
            "--application-info".to_owned(),
            format!("--out={}", path_string(&output)),
            format!("--client-application-info={}", path_string(&file("client"))),
            format!("--product-application-info={}", path_string(&file("product"))),
        ];
        let values: Vec<&str> = request.iter().map(String::as_str).collect();
        let parsed = mode_request(&values).and_then(parse_application_info_request).unwrap();
        match resolve_application_info(&parsed) {
            Ok(text) => panic!("{name}: the resolution did not fail:\n{text}"),
            Err(error) => assert!(format!("{error:#}").contains(&want), "{name}: {error:#} does not say {want:?}"),
        }
        assert_eq!(run_request(dir, &request), 1, "{name}");
        require_absent(&output);
    }
}

#[test]
fn application_info_output_failure() {
    let dir = TempDir::new();
    let file = dir.path().join("file");
    write_file(&file, "not a directory");
    let request = application_info_request(&file.join("out.xml"), "client", "product");
    assert_eq!(run_request(dir.path(), &request), 1);
}
