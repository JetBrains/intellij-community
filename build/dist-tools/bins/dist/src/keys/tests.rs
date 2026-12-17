// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{TempDir, write_file};

use crate::keys::{MnemonicReport, Spawn, compare, read_log, render, scrubbed_mnemonics};

fn varint(mut value: u64, out: &mut Vec<u8>) {
    while value >= 0x80 {
        out.push(u8::try_from(value & 0x7F).unwrap() | 0x80);
        value >>= 7;
    }
    out.push(u8::try_from(value).unwrap());
}

fn bytes_field(number: u64, value: &[u8], out: &mut Vec<u8>) {
    varint(number << 3 | 2, out);
    varint(value.len() as u64, out);
    out.extend_from_slice(value);
}

fn varint_field(number: u64, value: u64, out: &mut Vec<u8>) {
    varint(number << 3, out);
    varint(value, out);
}

fn digest(hash: &str) -> Vec<u8> {
    let mut message = Vec::new();
    bytes_field(1, hash.as_bytes(), &mut message);
    varint_field(2, 7, &mut message);
    message
}

/// An `ExecLogEntry` with a `File`.
fn file_entry(id: u64, path: &str, hash: &str) -> Vec<u8> {
    let mut file = Vec::new();
    bytes_field(1, path.as_bytes(), &mut file);
    bytes_field(2, &digest(hash), &mut file);
    let mut entry = Vec::new();
    varint_field(1, id, &mut entry);
    bytes_field(3, &file, &mut entry);
    entry
}

/// An `ExecLogEntry` with a `Spawn` of the arguments, the outputs and the key.
fn spawn_entry(mnemonic: &str, args: &[&str], outputs: &[u64], key: &str) -> Vec<u8> {
    let mut spawn = Vec::new();
    for arg in args {
        bytes_field(1, arg.as_bytes(), &mut spawn);
    }
    for id in outputs {
        let mut output = Vec::new();
        varint_field(5, *id, &mut output);
        bytes_field(6, &output, &mut spawn);
    }
    bytes_field(8, mnemonic.as_bytes(), &mut spawn);
    varint_field(12, 1, &mut spawn);
    if !key.is_empty() {
        bytes_field(16, &digest(key), &mut spawn);
    }
    let mut entry = Vec::new();
    bytes_field(7, &spawn, &mut entry);
    entry
}

fn log(entries: &[Vec<u8>]) -> Vec<u8> {
    let mut data = Vec::new();
    for entry in entries {
        varint(entry.len() as u64, &mut data);
        data.extend_from_slice(entry);
    }
    ruzstd::encoding::compress_to_vec(data.as_slice(), ruzstd::encoding::CompressionLevel::Fastest)
}

fn spawn(mnemonic: &str, args: &[&str], output: &str, output_digest: &str, key: &str) -> Spawn {
    Spawn {
        mnemonic: mnemonic.to_owned(),
        args: args.iter().map(|arg| (*arg).to_owned()).collect(),
        key: key.to_owned(),
        outputs: vec![(output.to_owned(), output_digest.to_owned())],
    }
}

#[test]
fn read_log_reads_the_spawns_with_their_outputs_and_keys() {
    let directory = TempDir::new();
    let path = directory.join("exec.log");
    write_file(
        &path,
        log(&[
            file_entry(1, "bazel-out/local-fastbuild/bin/a.jar", "aa"),
            spawn_entry("PackPluginJar", &["packer", "--flagfile=a"], &[1], "k1"),
            file_entry(2, "bazel-out/local-fastbuild/bin/b.xml", "bb"),
            spawn_entry("DistPluginDescriptor", &["writer"], &[2], ""),
        ]),
    );
    assert_eq!(
        read_log(path.as_ref()).unwrap(),
        vec![
            spawn(
                "PackPluginJar",
                &["packer", "--flagfile=a"],
                "bazel-out/local-fastbuild/bin/a.jar",
                "aa",
                "k1"
            ),
            spawn("DistPluginDescriptor", &["writer"], "bazel-out/local-fastbuild/bin/b.xml", "bb", ""),
        ]
    );
}

#[test]
fn read_log_refuses_a_spawn_that_names_an_unknown_output() {
    let directory = TempDir::new();
    let path = directory.join("exec.log");
    write_file(&path, log(&[spawn_entry("PackPluginJar", &["packer"], &[9], "k1")]));
    let error = read_log(path.as_ref()).unwrap_err();
    assert!(
        format!("{error:#}").contains("a spawn names the entry 9, which no earlier entry is"),
        "{error:#}"
    );
}

#[test]
fn compare_sorts_each_spawn_into_one_class() {
    let mnemonics = vec!["PackPluginJar".to_owned()];
    let first = vec![
        spawn("PackPluginJar", &["p", "a"], "a.jar", "aa", "k1"),
        spawn("PackPluginJar", &["p", "b"], "b.jar", "bb", "k2"),
        spawn("PackPluginJar", &["p", "c"], "c.jar", "cc", "k3"),
        spawn("PackPluginJar", &["p", "--platform=darwin"], "d.jar", "dd", "k4"),
        spawn("PackPluginJar", &["p", "e"], "e.jar", "ee", ""),
        spawn("PackPluginJar", &["p", "f"], "f.jar", "ff", "k6"),
        spawn("IntellijDistCompose", &["c"], "home", "hh", "k7"),
    ];
    let second = vec![
        spawn("PackPluginJar", &["p", "a"], "a.jar", "aa", "k1"),
        spawn("PackPluginJar", &["p", "b"], "b.jar", "b2", "k2"),
        spawn("PackPluginJar", &["p", "c"], "c.jar", "cc", "k3-linux"),
        spawn("PackPluginJar", &["p", "--platform=linux"], "d.jar", "d2", "k4-linux"),
        spawn("PackPluginJar", &["p", "e"], "e.jar", "ee", "k5"),
        spawn("PackPluginJar", &["p", "g"], "g.jar", "gg", "k8"),
        spawn("IntellijDistCompose", &["c"], "home", "h2", "k9"),
    ];
    let reports = compare(&first, &second, &mnemonics);
    assert_eq!(reports.keys().collect::<Vec<_>>(), vec!["PackPluginJar"]);
    assert_eq!(
        reports["PackPluginJar"],
        MnemonicReport {
            equal: 1,
            host_specific: 1,
            only_first: 1,
            only_second: 1,
            equal_key_other_output: vec!["b.jar".to_owned()],
            other_key_same_command: vec!["c.jar".to_owned()],
            no_key: vec!["e.jar".to_owned()],
        }
    );
    assert_eq!(reports["PackPluginJar"].failures(), 3);
    assert_eq!(
        render(&reports),
        "mnemonic | equal | host-specific | only first | only second | failures\n\
         PackPluginJar | 1 | 1 | 1 | 1 | 3\n\
         PackPluginJar: an equal key gives another output in 1 spawn(s), such as:\n  b.jar\n\
         PackPluginJar: an equal command line gives another key in 1 spawn(s), such as:\n  c.jar\n\
         PackPluginJar: a spawn has no key in 1 spawn(s), such as:\n  e.jar\n"
    );
}

#[test]
fn scrubbed_mnemonics_reads_the_dist_rule() {
    let config = r#"rules {
  matcher {
    mnemonic: "^(IjPluginPackaging|JvmCompile)$"
  }
}
rules {
  matcher {
    mnemonic: "^(DistPluginDescriptor|PackPluginJar)$"
  }
}
"#;
    assert_eq!(scrubbed_mnemonics(config).unwrap(), vec!["DistPluginDescriptor", "PackPluginJar"]);
    let error = scrubbed_mnemonics("rules {}\n").unwrap_err();
    assert!(format!("{error:#}").contains("names PackPluginJar"), "{error:#}");
}
