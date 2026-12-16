use super::*;

#[test]
fn an_unexpanded_reference_in_the_pins_is_refused() {
    parse("A=${B}\nB=1\n").unwrap_err();
    let parsed = parse("# comment\nB=1\nA=x${B}y\n").expect("parses");
    assert_eq!(parsed["A"], "x1y");
}

// Each name that this module reads is in the embedded file.
#[test]
fn the_embedded_file_declares_each_pin_that_the_module_reads() {
    assert_ne!(tart_golden_vm(), "");
    assert!(guest_node_major() > 0);
    // A Docker Hub reference, pinned by digest.
    let docker_base = docker_base_image();
    assert!(
        docker_base.starts_with("ubuntu:") && docker_base.contains("@sha256:"),
        "{docker_base}"
    );
}
