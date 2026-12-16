// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;

use crate::assemble::{Entry, Layout, PluginLayout};
use crate::facts::{Dependency, FactsTable, ModuleFacts, RuntimeFacts, read_facts, select_facts};

fn module(name: &str, content_module: bool) -> Dependency {
    Dependency {
        module: Some(name.to_owned()),
        content_module,
        library: None,
    }
}

fn library(name: &str) -> Dependency {
    Dependency {
        module: None,
        content_module: false,
        library: Some(name.to_owned()),
    }
}

fn entry(kind: &str, name: &str) -> Entry {
    Entry {
        kind: kind.to_owned(),
        name: name.to_owned(),
        path: Some("lib/p.jar".to_owned()),
        relative_output_file: Some("p.jar".to_owned()),
        library_file: None,
        label: None,
    }
}

/// A plugin `p.main` that bundles `p.util`, a library folded into `p.owner`, and the library runtime module `lib.a`.
fn layout() -> Layout {
    Layout {
        plugins: vec![PluginLayout {
            descriptor_module: "p.main".to_owned(),
            additional_frontend_only_plugin: false,
            entries: vec![
                entry("module", "p.util"),
                entry("moduleLibrary", "p.owner"),
                entry("projectLibrary", "lib.a"),
            ],
        }],
    }
}

fn folded() -> BTreeMap<String, String> {
    BTreeMap::from([("@lib//:owned".to_owned(), "p.owner".to_owned())])
}

fn facts() -> RuntimeFacts {
    let mut modules = BTreeMap::new();
    modules.insert("p.main".to_owned(), ModuleFacts::default());
    modules.insert(
        "p.util".to_owned(),
        ModuleFacts {
            test_only: false,
            // not sorted on purpose: the selection keeps the order of the module
            dependencies: vec![
                module("z.outside", true),
                library("@@lib+//:a"),
                library("@@lib+//:not-in-the-distribution"),
                module("a.outside", false),
            ],
        },
    );
    modules.insert(
        "p.owner".to_owned(),
        ModuleFacts {
            test_only: true,
            dependencies: vec![library("@@lib+//:owned")],
        },
    );
    modules.insert(
        "other".to_owned(),
        ModuleFacts {
            test_only: false,
            dependencies: vec![module("p.util", false)],
        },
    );
    RuntimeFacts {
        modules,
        libraries: BTreeMap::new(),
    }
}

#[test]
fn selection_keeps_the_modules_of_the_layout_and_the_dependency_order() {
    let selected = select_facts(&facts(), &layout(), &folded()).unwrap();
    assert_eq!(selected.modules.keys().collect::<Vec<_>>(), ["p.main", "p.owner", "p.util"]);
    assert_eq!(
        selected.modules["p.util"].dependencies,
        [module("z.outside", true), library("lib.a"), module("a.outside", false)],
        "a library names its ID, and a library that the distribution does not hold is no dependency"
    );
    assert!(selected.modules["p.owner"].test_only);
    assert_eq!(
        selected.modules["p.owner"].dependencies,
        [],
        "a folded library is no dependency of its owner"
    );
    assert_eq!(selected.project_libraries, ["lib.a"]);
}

#[test]
fn an_edit_outside_the_layout_keeps_the_selected_bytes() {
    let before = serde_json::to_string_pretty(&select_facts(&facts(), &layout(), &folded()).unwrap()).unwrap();
    let mut edited = facts();
    edited
        .modules
        .get_mut("other")
        .unwrap()
        .dependencies
        .push(library("@@lib+//:unused"));
    edited.modules.insert("new".to_owned(), ModuleFacts::default());
    let after = serde_json::to_string_pretty(&select_facts(&edited, &layout(), &folded()).unwrap()).unwrap();
    assert_eq!(before, after);
}

/// The selected facts keep the field names and the omitted default fields of the Kotlin serialization.
#[test]
fn facts_read_and_write_the_kotlin_form() {
    let text = r#"{
  "modules": {
    "p.main": {},
    "p.util": {
      "testOnly": true,
      "dependencies": [
        {
          "module": "z.outside",
          "contentModule": true
        },
        {
          "library": "lib.a"
        }
      ]
    }
  },
  "projectLibraries": [
    "lib.a"
  ]
}"#;
    let table: FactsTable = serde_json::from_str(text).unwrap();
    assert_eq!(table.modules["p.util"].dependencies, [module("z.outside", true), library("lib.a")]);
    assert_eq!(serde_json::to_string_pretty(&table).unwrap(), text);
}

#[test]
fn facts_files_join_and_refuse_two_facts_of_one_module() {
    let directory = tempfile::tempdir().unwrap();
    let write = |name: &str, text: &str| {
        let file = directory.path().join(name);
        std::fs::write(&file, text).unwrap();
        file.display().to_string()
    };
    let first = write(
        "a.json",
        r#"{"modules": {"p.a": {"dependencies": [{"library": "@@lib+//:a"}]}}, "libraries": {"@@lib+//:a": ["a.jar"]}}"#,
    );
    let same = write(
        "b.json",
        r#"{"modules": {"p.a": {"dependencies": [{"library": "@@lib+//:a"}]}, "p.b": {}}, "libraries": {}}"#,
    );
    let joined = read_facts(&[first.clone(), same]).unwrap();
    assert_eq!(joined.modules.keys().collect::<Vec<_>>(), ["p.a", "p.b"]);
    assert_eq!(joined.libraries["@@lib+//:a"], ["a.jar"]);

    let other = write("c.json", r#"{"modules": {"p.a": {"testOnly": true}}, "libraries": {}}"#);
    let error = read_facts(&[first, other.clone()]).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        format!("{other} gives other runtime module facts for the module 'p.a' than another facts file")
    );
}

#[test]
fn a_missing_fact_is_an_error() {
    let mut no_module = facts();
    no_module.modules.remove("p.util");
    let error = select_facts(&no_module, &layout(), &folded()).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        "no facts file gives the runtime module facts of the module 'p.util'"
    );

    let mut unknown_kind = layout();
    unknown_kind.plugins[0].entries.push(entry("sdk", "jdk"));
    let error = select_facts(&facts(), &unknown_kind, &folded()).unwrap_err();
    assert_eq!(format!("{error:#}"), "the layout entry 'jdk' has the unknown kind 'sdk'");
}
