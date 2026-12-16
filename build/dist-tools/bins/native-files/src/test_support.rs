// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing options of the tests and a signing client that records its arguments. The native files are in
//! `testkit::native`.

#[cfg(unix)]
use std::fs;
use std::path::Path;
#[cfg(unix)]
use std::path::PathBuf;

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

/// Writes a signing client into `dir` and returns its path. The client appends a line to `client.log` beside it for each
/// run: the account name, each flag but `-signed-files-dir`, and the name of the file. It writes the file with ` signed`
/// appended into the directory of `-signed-files-dir`. With `fail`, it prints a line and exits with 3.
#[cfg(unix)]
pub(crate) fn fake_client(dir: &Path, fail: bool) -> PathBuf {
    let client = dir.join("codesign-client");
    let body = if fail {
        "echo 'the service refused the file'; exit 3"
    } else {
        "{ cat \"$file\"; printf ' signed'; } > \"$out/$(basename \"$file\")\""
    };
    fs::write(
        &client,
        format!(
            "#!/bin/sh\n\
             line=\"$SERVICE_ACCOUNT_NAME\"\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) line=\"$line $arg\" ;;\n\
                 *) file=\"$arg\"; line=\"$line $(basename \"$arg\")\" ;;\n\
               esac\n\
             done\n\
             printf '%s\\n' \"$line\" >> \"$(dirname \"$0\")/client.log\"\n\
             {body}\n"
        ),
    )
    .unwrap();
    testkit::set_mode(&client, 0o755);
    client
}
