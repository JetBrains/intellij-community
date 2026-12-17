// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::require_error;

use crate::published_plugins::autoupload::AutoUploadList;

const LIST: &str = "### a comment
intellij.every // a comment
Intellij.Mixed.Case
+JB:intellij.light # a comment

-JB:intellij.excluded
intellij.excluded
-XY:*
intellij.other
+JB:intellij.conflict
intellij.conflict
";

#[test]
fn a_module_is_published_for_every_product_or_for_its_product() {
    let list = AutoUploadList::parse(LIST);
    let publishes = |product: &str, module: &str| list.publishes(product, module).unwrap();
    assert!(publishes("JB", "intellij.every"));
    assert!(publishes("JB", "intellij.mixed.case"));
    assert!(publishes("JB", "intellij.light"));
    assert!(!publishes("XY", "intellij.light"));
    assert!(!publishes("JB", "intellij.excluded"));
    assert!(publishes("AB", "intellij.excluded"));
    assert!(!publishes("XY", "intellij.every"));
    assert!(!publishes("JB", "intellij.unknown"));
    assert!(!publishes("JB", "a comment"));
    require_error(
        list.publishes("JB", "intellij.conflict"),
        "unsupported combination of rules for intellij.conflict and the product JB",
    );
}
