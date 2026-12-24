use pretty_assertions::assert_eq;

use super::*;

#[test]
fn a_value_escapes_as_teamcity_reads_it() {
    assert_eq!(escape("a|b'c[d]e\nf\rg\u{85}h\u{2028}i\u{2029}"), "a||b|'c|[d|]e|nf|rg|xh|li|p");
}

#[test]
fn a_character_outside_ascii_is_its_utf_16_units() {
    assert_eq!(escape("é → 😀"), "|0x00e9 |0x2192 |0xd83d|0xde00");
}

#[test]
fn a_metadata_entry_names_its_test_its_kind_and_its_value() {
    let mut out = Vec::new();
    test_metadata(&mut out, "a.B.c[1]", ValueKind::Artifact, "Logs", "logs.zip!/test.log").unwrap();
    test_metadata(&mut out, "a.B.c", ValueKind::Text, "Code Owner", "The Team").unwrap();
    assert_eq!(
        String::from_utf8(out).unwrap(),
        "##teamcity[testMetadata testName='a.B.c|[1|]' type='artifact' name='Logs' value='logs.zip!/test.log']\n\
         ##teamcity[testMetadata testName='a.B.c' type='text' name='Code Owner' value='The Team']\n"
    );
}
