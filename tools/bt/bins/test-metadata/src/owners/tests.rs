use pretty_assertions::assert_eq;

use super::*;

fn owners() -> Owners {
    Owners::parse("{\"fqn\":\"pkg.Test\",\"owner\":\"Team\",\"path\":\"x\"}\n\nno row\n{\"fqn\":\"pkg.Other\",\"owner\":\"Other Team\"}\n")
}

#[test]
fn a_nested_class_has_the_owner_of_its_top_level_class() {
    let owners = owners();
    assert_eq!(owners.of_class("pkg.Test"), Some("Team"));
    assert_eq!(owners.of_class("pkg.Test$Inner$Deep"), Some("Team"));
    assert_eq!(owners.of_class("pkg.Unknown$Inner"), None);
    assert_eq!(owners.of_class("pkg.Test.method"), None);
}

#[test]
fn a_broken_line_does_not_drop_the_rows_after_it() {
    assert_eq!(owners().of_class("pkg.Other"), Some("Other Team"));
}

#[test]
fn a_suite_name_starts_with_its_class() {
    let owners = owners();
    assert_eq!(owners.of_suite("pkg.Test"), Some("Team"));
    assert_eq!(owners.of_suite("pkg.Test$Inner[MONOLITH].SPLIT"), Some("Team"));
    assert_eq!(owners.of_suite("All: pkg.Test.case"), Some("Team"));
    assert_eq!(owners.of_suite("pkg.Unknown"), None);
    assert_eq!(owners.of_suite(""), None);
}
