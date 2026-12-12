// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use crate::{Arch, Os, Platform};

/// `HOST_PLATFORMS` of `community/build/host_platforms.bzl`, in its order.
const HOST_PLATFORMS: [&str; 6] = [
    "darwin_aarch64",
    "darwin_x64",
    "linux_aarch64",
    "linux_x64",
    "windows_aarch64",
    "windows_x64",
];

#[test]
fn every_platform_round_trips_through_its_token_in_the_host_platforms_order() {
    let tokens: Vec<String> = Platform::ALL.iter().map(ToString::to_string).collect();
    assert_eq!(tokens, HOST_PLATFORMS);
    for token in HOST_PLATFORMS {
        assert_eq!(Platform::parse(token).unwrap().to_string(), token);
    }
}

#[test]
fn parse_refuses_every_other_spelling() {
    for token in [
        "",
        "darwin",
        "darwin_",
        "_x64",
        "darwin_x86",
        "macos_x64",
        "mac_x64",
        "linux-x64",
        "linux_arm64",
        "windows_amd64",
        "Linux_x64",
        "linux_x64_",
        "{platform}",
    ] {
        let error = Platform::parse(token).unwrap_err();
        assert_eq!(
            error.to_string(),
            format!("{token:?} is not a host platform such as darwin_aarch64")
        );
    }
}

#[test]
fn each_spelling_of_an_os_and_an_arch() {
    for (os, token, os_name, manifest_name) in [
        (Os::MacOS, "darwin", "macOS", "mac"),
        (Os::Linux, "linux", "Linux", "linux"),
        (Os::Windows, "windows", "Windows", "windows"),
    ] {
        assert_eq!((os.token(), os.os_name(), os.manifest_name()), (token, os_name, manifest_name));
        assert_eq!(os.to_string(), token);
    }
    for (arch, token, dir_name) in [(Arch::X64, "x64", "amd64"), (Arch::AArch64, "aarch64", "aarch64")] {
        assert_eq!((arch.token(), arch.dir_name()), (token, dir_name));
        assert_eq!(arch.to_string(), token);
    }
}

#[test]
fn the_host_is_one_of_the_platforms() {
    let host = Platform::host().unwrap();
    assert!(Platform::ALL.contains(&host), "{host}");
}
