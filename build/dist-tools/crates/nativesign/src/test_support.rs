// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing options of the tests and a signing client that records its arguments. The native files are in
//! `testkit::native`.

use std::path::Path;

use testkit::native::{MAC_FINGERPRINT, WINDOWS_FINGERPRINT};

/// The signing options of the tests, with `entitlements` as the entitlements file.
pub(crate) fn options_text(entitlements: &Path) -> String {
    format!(
        "client-version=2026.12.12\n\
         mac-content-type=application/x-mac-app-bin\n\
         mac-extension=mac_codesign_options=runtime\n\
         mac-extension=mac_codesign_identity=Developer ID Application: JetBrains s.r.o. (2ZEFAR8TH3)\n\
         mac-extension=mac_codesign_force=true\n\
         mac-entitlements={}\n\
         mac-certificate={MAC_FINGERPRINT}\n\
         mac-certificate-property=codesignMacCertificate\n\
         \n\
         windows-content-type=application/x-exe\n\
         windows-extension=jsign_replace=true\n\
         windows-certificate={WINDOWS_FINGERPRINT}\n\
         windows-certificate-property=codesignWindowsCertificate\n",
        entitlements.display()
    )
}
