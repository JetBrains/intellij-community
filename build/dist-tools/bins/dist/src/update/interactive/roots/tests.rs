// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::{Path, PathBuf};

use testkit::TempDir;

use crate::update::ide_paths::{Env, Os};
use crate::update::interactive::roots::{app_roots, new_home_parent, toolbox_apps, toolbox_channel_roots};

fn env(os: Os, vars: &[(&str, &str)]) -> Env {
    Env {
        os,
        user_home: PathBuf::from("/u"),
        vars: vars.iter().map(|(name, value)| ((*name).to_owned(), (*value).to_owned())).collect(),
    }
}

#[test]
fn the_roots_cover_the_installers_and_toolbox_on_each_os() {
    let user = Path::new("/u");
    assert_eq!(
        app_roots(&env(Os::Mac, &[])),
        [
            PathBuf::from("/Applications"),
            user.join("Applications"),
            user.join("Applications/JetBrains Toolbox")
        ]
    );
    assert_eq!(
        app_roots(&env(Os::Windows, &[("LOCALAPPDATA", "/l"), ("ProgramFiles", "/p")])),
        [Path::new("/l").join("Programs"), Path::new("/p").join("JetBrains")]
    );
    assert_eq!(
        app_roots(&env(Os::Windows, &[])),
        [user.join("AppData").join("Local").join("Programs")],
        "without ProgramFiles"
    );
    assert_eq!(
        app_roots(&env(Os::Linux, &[])),
        [
            user.join(".local/share").join("JetBrains/Toolbox/apps"),
            user.join("Applications"),
            user.join("opt"),
            PathBuf::from("/opt"),
            PathBuf::from("/opt/jetbrains")
        ]
    );
}

#[test]
fn toolbox_and_a_new_home_follow_the_os() {
    let user = Path::new("/u");
    assert_eq!(
        toolbox_apps(&env(Os::Mac, &[])),
        user.join("Library/Application Support/JetBrains/Toolbox/apps")
    );
    assert_eq!(
        toolbox_apps(&env(Os::Windows, &[("LOCALAPPDATA", "/l")])),
        Path::new("/l").join("JetBrains").join("Toolbox").join("apps")
    );
    assert_eq!(
        toolbox_apps(&env(Os::Linux, &[("XDG_DATA_HOME", "/d")])),
        Path::new("/d").join("JetBrains/Toolbox/apps")
    );
    assert_eq!(new_home_parent(&env(Os::Mac, &[])), user.join("Applications"));
    assert_eq!(new_home_parent(&env(Os::Linux, &[])), user.join("Applications"));
    assert_eq!(
        new_home_parent(&env(Os::Windows, &[("LOCALAPPDATA", "/l")])),
        Path::new("/l").join("Programs")
    );
}

#[test]
fn the_channels_of_toolbox_1_hold_the_homes() {
    let temporary = TempDir::new();
    let apps = temporary.path();
    for directory in [
        "IDEA-U/ch-1/272.2",
        "IDEA-U/ch-0/271.1",
        "IDEA-U/ch-0/271.1.plugins",
        "IDEA-U/other",
        "Alt/ch-0/271.3",
    ] {
        std::fs::create_dir_all(apps.join(directory)).unwrap();
    }
    std::fs::write(apps.join("IDEA-U/ch-2"), "a file").unwrap();
    assert_eq!(
        toolbox_channel_roots(apps, Os::Linux),
        [apps.join("Alt/ch-0"), apps.join("IDEA-U/ch-0"), apps.join("IDEA-U/ch-1")]
    );
    assert_eq!(
        toolbox_channel_roots(apps, Os::Mac),
        [
            apps.join("Alt/ch-0/271.3"),
            apps.join("IDEA-U/ch-0/271.1"),
            apps.join("IDEA-U/ch-0/271.1.plugins"),
            apps.join("IDEA-U/ch-1/272.2")
        ]
    );
    assert_eq!(toolbox_channel_roots(&apps.join("absent"), Os::Linux), Vec::<PathBuf>::new());
}
