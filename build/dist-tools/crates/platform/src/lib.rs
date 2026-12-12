// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The platforms that a distribution is built for. A platform is one entry of `HOST_PLATFORMS` in
//! `community/build/host_platforms.bzl`, such as `darwin_aarch64`.
//!
//! The tools spell an OS and an architecture in several ways. This crate holds every spelling, so each tool reads one
//! token and writes the spelling that its output needs. `API.md` beside this crate lists what [`Platform::parse`]
//! refuses.

use std::fmt;

use anyhow::{Result, bail};

/// The OS of a platform.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Os {
    MacOS,
    Linux,
    Windows,
}

impl Os {
    /// The OS token of `HOST_PLATFORMS`: `darwin`, `linux` or `windows`.
    pub const fn token(self) -> &'static str {
        match self {
            Self::MacOS => "darwin",
            Self::Linux => "linux",
            Self::Windows => "windows",
        }
    }

    /// `OsFamily.osName`: `macOS`, `Linux` or `Windows`. `product-info.json` and the launch files state it.
    pub const fn os_name(self) -> &'static str {
        match self {
            Self::MacOS => "macOS",
            Self::Linux => "Linux",
            Self::Windows => "Windows",
        }
    }

    /// The OS of a component manifest: `mac`, `linux` or `windows`.
    pub const fn manifest_name(self) -> &'static str {
        match self {
            Self::MacOS => "mac",
            Self::Linux => "linux",
            Self::Windows => "windows",
        }
    }

    fn from_token(token: &str) -> Option<Self> {
        match token {
            "darwin" => Some(Self::MacOS),
            "linux" => Some(Self::Linux),
            "windows" => Some(Self::Windows),
            _ => None,
        }
    }
}

impl fmt::Display for Os {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.token())
    }
}

/// The JVM architecture of a platform.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Arch {
    X64,
    AArch64,
}

impl Arch {
    /// The architecture token of `HOST_PLATFORMS`: `x64` or `aarch64`. A component manifest states the same token.
    pub const fn token(self) -> &'static str {
        match self {
            Self::X64 => "x64",
            Self::AArch64 => "aarch64",
        }
    }

    /// `JvmArchitecture.dirName`: `amd64` or `aarch64`. It names the directory of a jna or an async-profiler file, and
    /// `product-info.json` states it.
    pub const fn dir_name(self) -> &'static str {
        match self {
            Self::X64 => "amd64",
            Self::AArch64 => "aarch64",
        }
    }

    fn from_token(token: &str) -> Option<Self> {
        match token {
            "x64" => Some(Self::X64),
            "aarch64" => Some(Self::AArch64),
            _ => None,
        }
    }
}

impl fmt::Display for Arch {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.token())
    }
}

/// One entry of `HOST_PLATFORMS`: the OS and the architecture that a distribution is for. It displays as its token.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Platform {
    pub os: Os,
    pub arch: Arch,
}

impl Platform {
    /// Every platform, in the order of `HOST_PLATFORMS`.
    pub const ALL: [Self; 6] = [
        Self::new(Os::MacOS, Arch::AArch64),
        Self::new(Os::MacOS, Arch::X64),
        Self::new(Os::Linux, Arch::AArch64),
        Self::new(Os::Linux, Arch::X64),
        Self::new(Os::Windows, Arch::AArch64),
        Self::new(Os::Windows, Arch::X64),
    ];

    pub const fn new(os: Os, arch: Arch) -> Self {
        Self { os, arch }
    }

    /// Reads a token of `HOST_PLATFORMS`, `<os>_<arch>`. It refuses every other spelling, such as `macos_x64` or
    /// `linux_arm64`.
    pub fn parse(token: &str) -> Result<Self> {
        let parsed = token
            .split_once('_')
            .and_then(|(os, arch)| Some(Self::new(Os::from_token(os)?, Arch::from_token(arch)?)));
        match parsed {
            Some(platform) => Ok(platform),
            None => bail!("{token:?} is not a host platform such as darwin_aarch64"),
        }
    }

    /// The platform that the current process runs on.
    pub fn host() -> Result<Self> {
        let os = match std::env::consts::OS {
            "macos" => Os::MacOS,
            "linux" => Os::Linux,
            "windows" => Os::Windows,
            host => bail!("unsupported host OS {host:?}, expected one of macos, linux, windows"),
        };
        let arch = match std::env::consts::ARCH {
            "x86_64" => Arch::X64,
            "aarch64" => Arch::AArch64,
            host => bail!("unsupported host architecture {host:?}, expected one of x86_64, aarch64"),
        };
        Ok(Self::new(os, arch))
    }
}

impl fmt::Display for Platform {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}_{}", self.os, self.arch)
    }
}

#[cfg(test)]
mod tests;
