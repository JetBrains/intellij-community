use pretty_assertions::assert_eq;

use super::*;
use crate::fake::affected_tree;

/// A path belongs to the nearest package above it in its own repository. A deleted file belongs to one too, and a path
/// that Bazel cannot read belongs to none.
#[test]
fn a_path_belongs_to_the_nearest_package_of_its_repository() {
    let fake = affected_tree();
    let packages = Packages::new(&fake);
    let package = |label: &str, name: &str| Place::Package {
        label: label.to_owned(),
        name: name.to_owned(),
    };
    for (path, want) in [
        (
            "community/tools/bt/crates/bt-core/src/lanes.rs",
            package("@community//tools/bt/crates/bt-core", "src/lanes.rs"),
        ),
        (
            "plugins/sample/frontend/prompt/ui/src/deleted/Gone.kt",
            package("//plugins/sample/frontend/prompt/ui", "src/deleted/Gone.kt"),
        ),
        ("README.md", package("//", "README.md")),
        ("community/README.md", Place::NoPackage),
        ("testData/sample.txt", Place::Ignored),
    ] {
        assert_eq!(packages.place(path), want, "{path}");
    }
}

#[test]
fn the_local_repositories_come_from_module_bazel() {
    let text = "local_path_override(\n    module_name = \"community\",\n    path = \"community\",\n)\n\
                local_path_override(path = \"community/lib\", module_name = \"lib\")\n\
                local_path_override(module_name = \"far\", path = \"../far\")\n";
    assert_eq!(
        local_repositories(text),
        vec![
            Repository {
                dir: "community".to_owned(),
                label: "@community".to_owned(),
            },
            Repository {
                dir: "community/lib".to_owned(),
                label: "@lib".to_owned(),
            },
        ]
    );
}
