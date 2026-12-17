// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{TempDir, run_tool, write_file};

use crate::run;

#[test]
fn cli_handles_help_and_refuses_non_empty_out_or_missing_options() {
    run_tool(run, &["--help"]).assert_success();

    let temporary = TempDir::new();
    let index_output = temporary.path().join("output");
    write_file(index_output.join("idx.ijx"), "index");
    write_file(index_output.join("idx.metadata.json"), r#"{"indexes":{"weak_hash":"abc"}}"#);
    let out = temporary.path().join("out");
    write_file(out.join("existing.txt"), "occupied");
    let records = temporary.path().join("records.json");

    run_tool(
        run,
        &[
            format!("--index-output={}", index_output.display()),
            "--command=demo".to_owned(),
            "--destination=plugins/demo/index".to_owned(),
            format!("--out={}", out.display()),
            format!("--records={}", records.display()),
        ],
    )
    .assert_error("is not empty");

    run_tool(
        run,
        &[
            format!("--index-output={}", index_output.display()),
            "--command=demo".to_owned(),
            "--destination=plugins/demo/index".to_owned(),
            format!("--out={}", temporary.path().join("fresh").display()),
        ],
    )
    .assert_error("--records is required");

    run_tool(
        run,
        &[
            "shared-index".to_owned(),
            format!("--index-output={}", index_output.display()),
            "--command=demo".to_owned(),
            "--destination=plugins/demo/index".to_owned(),
            format!("--out={}", temporary.path().join("fresh").display()),
            format!("--records={}", records.display()),
        ],
    )
    .assert_error("usage: shared-index");
}
