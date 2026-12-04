// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::*;

#[test]
fn plugin_aliases_keep_the_layout_order() {
    let modules = parse_builtin_modules(
        br#"{"layout": [
          {"name": "z.alias", "kind": "pluginAlias"},
          {"name": "com.intellij", "kind": "plugin", "classPath": ["lib/app.jar"]},
          {"name": "a.alias", "kind": "pluginAlias"},
          {"name": "intellij.vcs", "kind": "productModuleV2", "classPath": ["lib/modules/vcs.jar"]},
          {"name": "intellij.git", "kind": "moduleV2"}
        ]}"#,
    )
    .unwrap();
    assert_eq!(modules.plugin_aliases(), ["z.alias", "a.alias"]);
    assert!(modules.plugins.is_empty() && modules.file_extensions.is_empty(), "{modules:?}");
}

#[test]
fn the_reader_refuses_an_unknown_key_or_kind() {
    for (text, message) in [
        (r#"{"modules": []}"#, "unknown field `modules`"),
        (
            r#"{"layout": [{"name": "a", "kind": "plugin", "jars": []}]}"#,
            "unknown field `jars`",
        ),
        (r#"{"layout": [{"name": "a", "kind": "module"}]}"#, "unknown variant `module`"),
        (r#"{"layout": [{"kind": "plugin"}]}"#, "missing field `name`"),
    ] {
        let error = parse_builtin_modules(text.as_bytes()).unwrap_err();
        assert!(
            error
                .to_string()
                .starts_with(&format!("cannot read the built-in modules: {message}")),
            "{text}: {error}"
        );
    }
}
