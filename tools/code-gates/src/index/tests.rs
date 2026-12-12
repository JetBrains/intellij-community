// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Measures, index_files, index_home};
use crate::accio::{Accio, IndexSource};
use std::ffi::OsString;
use std::path::Path;

fn measures() -> Measures {
    Measures {
        wall_ms: 61_000,
        cpu_ms: Some(420_000),
        max_rss_mb: Some(3_100),
        files: Some(20_455),
    }
}

fn accio(closure: &str, gate: &str) -> Accio {
    Accio {
        index: IndexSource::Prebuilt,
        closure: closure.to_owned(),
        gate: gate.to_owned(),
        ..Accio::shared(Path::new("accio.cmd"), Path::new("."))
    }
}

#[test]
fn the_index_needs_a_home_of_its_own() {
    assert_eq!(index_home(Some(OsString::from("/ci/accio-home"))), Ok("/ci/accio-home".to_owned()));
    let message = "--index needs ACCIO_HOME, the index home of the build; it never builds into the index home of the user";
    assert_eq!(index_home(None), Err(message.to_owned()));
    assert_eq!(index_home(Some(OsString::new())), Err(message.to_owned()));
}

#[test]
fn the_summary_states_every_measure_on_one_line() {
    assert_eq!(
        measures().summary("plugins/air", &accio("plugins/air/", "check:rust unused:kotlin"), "/ci/accio-home"),
        "plugins/air: accio index of plugins/air/ for the gate check:rust unused:kotlin in /ci/accio-home: wall 61000 ms, CPU \
         420000 ms, max RSS 3100 MB, 20455 files"
    );
    let unknown = Measures {
        cpu_ms: None,
        max_rss_mb: None,
        files: None,
        ..measures()
    };
    assert_eq!(
        unknown.summary("plugins/air", &accio("", ""), "C:\\ci"),
        "plugins/air: accio index of the whole checkout in C:\\ci: wall 61000 ms, CPU unknown, max RSS unknown, unknown files"
    );
}

#[test]
fn each_known_measure_is_a_teamcity_statistic() {
    assert_eq!(
        measures().statistics(),
        [
            "##teamcity[buildStatisticValue key='accio.index.wallMs' value='61000']",
            "##teamcity[buildStatisticValue key='accio.index.cpuMs' value='420000']",
            "##teamcity[buildStatisticValue key='accio.index.maxRssMb' value='3100']",
            "##teamcity[buildStatisticValue key='accio.index.files' value='20455']",
        ]
    );
    let windows = Measures {
        cpu_ms: None,
        max_rss_mb: None,
        ..measures()
    };
    assert_eq!(
        windows.statistics(),
        [
            "##teamcity[buildStatisticValue key='accio.index.wallMs' value='61000']",
            "##teamcity[buildStatisticValue key='accio.index.files' value='20455']",
        ]
    );
}

#[test]
fn the_file_count_comes_from_the_stats_of_the_index() {
    assert_eq!(index_files(r#"{"indexed": true, "files": 20455, "symbols": 9}"#), Some(20_455));
    assert_eq!(index_files(r#"{"indexed": false, "note": "no index of this repository"}"#), None);
    assert_eq!(index_files("Error: no index"), None);
}
