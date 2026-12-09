// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use crate::pattern::Pattern;

fn matches(pattern: &str, name: &str) -> bool {
    Pattern::parse(pattern).unwrap().matches(name)
}

#[test]
fn a_star_pattern_matches_from_the_start_and_crosses_slashes() {
    assert!(matches("*.md", "package/README.md"));
    assert!(matches("*.md", "package/docs/a/CHANGELOG.md"));
    assert!(!matches("*.md", "package/README.mdx"));
    assert!(!matches("*.md", "package/index.js"));
}

#[test]
fn a_literal_pattern_matches_a_whole_element_at_any_depth() {
    assert!(matches("Makefile", "package/Makefile"));
    assert!(matches("Makefile", "package/build/Makefile"));
    assert!(!matches("Makefile", "package/Makefile.am"));
    assert!(!matches("Makefile", "package/GNUMakefile"));
    assert!(matches("docs", "package/docs/a.js"));
}

#[test]
fn a_pattern_with_a_star_inside_matches_dot_files() {
    assert!(matches(".*ignore", "package/.npmignore"));
    assert!(matches(".*ignore", "package/sub/.gitignore"));
    assert!(!matches(".*ignore", "package/npmignore"));
}

#[test]
fn a_question_mark_matches_one_character() {
    assert!(matches("a?c", "package/abc"));
    assert!(!matches("a?c", "package/ac"));
}

#[test]
fn a_slash_pattern_anchors_at_the_start() {
    assert!(!matches("/package/a", "package/a"));
    assert!(matches("package/a", "package/a/b"));
}

#[test]
fn an_unsupported_pattern_is_refused() {
    for text in ["", "[ab]", "a\\b", "^a", "a$"] {
        let error = Pattern::parse(text).err().unwrap();
        assert!(format!("{error:#}").contains("is not supported"), "{text}");
    }
}
