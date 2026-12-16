use super::*;

/// The tag is a digest of every input, so a change to any of them builds a new image, and it is stable: the same
/// inputs never build twice. A reordered package list is the same image.
#[test]
fn the_image_tag_is_a_stable_digest_of_what_the_image_is_built_from() {
    let packages = ["xvfb", "fluxbox"];
    let tag = tag_for("air-ui-worker", "FROM x", "#!/bin/sh", "ubuntu@sha256:1", &packages);
    let (repository, digest) = tag.split_once(':').unwrap();
    assert_eq!(repository, "air-ui-worker");
    assert_eq!(digest.len(), 12);
    assert!(digest.bytes().all(|byte| byte.is_ascii_hexdigit()), "{digest}");
    assert_eq!(tag_digest(&tag), digest);
    assert_eq!(
        tag,
        tag_for("air-ui-worker", "FROM x", "#!/bin/sh", "ubuntu@sha256:1", &["fluxbox", "xvfb"])
    );
    for other in [
        tag_for("air-ui-worker", "FROM y", "#!/bin/sh", "ubuntu@sha256:1", &packages),
        tag_for("air-ui-worker", "FROM x", "#!/bin/bash", "ubuntu@sha256:1", &packages),
        tag_for("air-ui-worker", "FROM x", "#!/bin/sh", "ubuntu@sha256:2", &packages),
        tag_for("air-ui-worker", "FROM x", "#!/bin/sh", "ubuntu@sha256:1", &["xvfb"]),
        // Text moved from one input into the next is another digest.
        tag_for("air-ui-worker", "FROM x#!", "/bin/sh", "ubuntu@sha256:1", &packages),
    ] {
        assert_ne!(other, tag);
    }
}

#[test]
fn the_registry_reference_is_the_tag_below_the_registry_path() {
    assert_eq!(
        registry_reference(REGISTRY_DEFAULT, "air-ui-worker:0123456789ab"),
        "registry.jetbrains.team/p/ij/containers-public/air-ui-worker:0123456789ab"
    );
    assert_eq!(revision_format(), "{{index .Config.Labels \"org.opencontainers.image.revision\"}}");
}
