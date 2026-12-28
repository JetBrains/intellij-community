// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::require_error;

use super::html_text;

#[test]
fn the_text_has_no_tags_and_single_spaces() {
    let html = "<!-- 3.1 -->\n<head>\n  <meta charset=\"UTF-8\">\n</head>\n<h1>User  Agreement</h1><p>\n  (\"<strong>EAP</strong>\")\n  \
                <a href=\"https://example.com\">link</a>.</p><ol><li>One</li><li>Two</li></ol>";
    assert_eq!(html_text(html).unwrap(), "User Agreement (\"EAP\") link. One Two");
}

#[test]
fn an_agreement_that_the_tool_cannot_read_fails() {
    require_error(
        html_text("a &amp; b"),
        "the text has a character reference, which the tool does not decode",
    );
    require_error(html_text("a <b"), "a tag has no end: \"b\"");
    require_error(html_text("<p></p>"), "the text is empty");
}
