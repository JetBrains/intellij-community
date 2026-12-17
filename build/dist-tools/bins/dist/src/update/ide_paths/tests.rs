// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use testkit::{TempDir, require_error, write_file};

use crate::update::ide_paths::{Env, IdePaths, Os, PRODUCT_INFO, resolve, split_words};
use pluginrepo::java_properties::parse_properties;

const SELECTOR: &str = "IntelliJIdea2027.1";

/// A test case: the user home and the IDE home in one temporary directory.
struct Case {
    _temporary: TempDir,
    user: PathBuf,
    home: PathBuf,
}

impl Case {
    /// A home whose launch names the selector and the vendor in `additionalJvmArguments`.
    fn new() -> Self {
        Self::with_arguments(&[&format!("-Didea.paths.selector={SELECTOR}"), "-Didea.vendor.name=JetBrains"])
    }

    fn with_arguments(arguments: &[&str]) -> Self {
        let temporary = TempDir::new();
        let user = temporary.path().join("user");
        let home = temporary.path().join("apps/Idea.app/Contents");
        std::fs::create_dir_all(&user).unwrap();
        let info = serde_json::json!({
            "productVendor": "JetBrains",
            "envVarBaseName": "IDEA",
            "dataDirectoryName": SELECTOR,
            "launch": [{"vmOptionsFilePath": "idea.vmoptions", "additionalJvmArguments": arguments}],
        });
        write_file(home.join(PRODUCT_INFO), info.to_string());
        Self {
            _temporary: temporary,
            user,
            home,
        }
    }

    fn env(&self, os: Os, vars: &[(&str, &str)]) -> Env {
        Env {
            os,
            user_home: self.user.clone(),
            vars: vars.iter().map(|(name, value)| ((*name).to_owned(), (*value).to_owned())).collect(),
        }
    }

    /// The main VM options file, beside `product-info.json`.
    fn main_vm_options(&self) -> PathBuf {
        self.home.join(PRODUCT_INFO).with_file_name("idea.vmoptions")
    }

    fn resolve(&self, env: &Env) -> IdePaths {
        resolve(&self.home, &self.home, env).unwrap()
    }
}

fn option(name: &str, path: &Path) -> String {
    format!("-D{name}={}\n", path.display())
}

#[test]
fn the_default_directories_follow_the_selector_and_the_vendor_on_each_os() {
    let case = Case::new();
    let user = &case.user;

    let mac = case.resolve(&case.env(Os::Mac, &[]));
    let support = user.join("Library/Application Support/JetBrains").join(SELECTOR);
    assert_eq!(mac.selector.as_deref(), Some(SELECTOR));
    assert_eq!(mac.config, support);
    assert_eq!(mac.plugins, support.join("plugins"));
    assert_eq!(mac.system, user.join("Library/Caches/JetBrains").join(SELECTOR));
    assert_eq!(mac.startup_script(), mac.system.join("plugins"));

    let linux = case.resolve(&case.env(Os::Linux, &[]));
    assert_eq!(linux.config, user.join(".config/JetBrains").join(SELECTOR));
    assert_eq!(linux.plugins, user.join(".local/share/JetBrains").join(SELECTOR));
    assert_eq!(linux.system, user.join(".cache/JetBrains").join(SELECTOR));

    let data = user.join("data");
    let linux = case.resolve(&case.env(Os::Linux, &[("XDG_DATA_HOME", &data.display().to_string())]));
    assert_eq!(linux.plugins, data.join("JetBrains").join(SELECTOR));

    let windows = case.resolve(&case.env(Os::Windows, &[]));
    assert_eq!(windows.config, user.join("AppData/Roaming/JetBrains").join(SELECTOR));
    assert_eq!(
        windows.plugins,
        user.join("AppData/Roaming/JetBrains").join(SELECTOR).join("plugins")
    );
    assert_eq!(windows.system, user.join("AppData/Local/JetBrains").join(SELECTOR));

    let roaming = user.join("roaming");
    let local = user.join("local");
    let windows = case.resolve(&case.env(
        Os::Windows,
        &[
            ("APPDATA", &roaming.display().to_string()),
            ("LOCALAPPDATA", &local.display().to_string()),
        ],
    ));
    assert_eq!(windows.plugins, roaming.join("JetBrains").join(SELECTOR).join("plugins"));
    assert_eq!(windows.system, local.join("JetBrains").join(SELECTOR));
}

#[test]
fn without_a_selector_the_directories_are_below_the_home() {
    let case = Case::with_arguments(&[]);
    let paths = case.resolve(&case.env(Os::Mac, &[]));
    assert_eq!(paths.selector, None);
    assert_eq!(paths.config, case.home.join("config"));
    assert_eq!(paths.plugins, case.home.join("config/plugins"));
    assert_eq!(paths.system, case.home.join("system"));
}

#[test]
fn the_last_vm_option_wins_and_the_launch_arguments_come_last() {
    let case = Case::new();
    let root = case.user.join("dirs");
    write_file(
        case.main_vm_options(),
        format!(
            "# a comment\n{}{}",
            option("idea.plugins.path", &root.join("main")),
            option("idea.paths.selector", &root.join("ignored"))
        ),
    );
    let env = case.env(Os::Mac, &[]);
    assert_eq!(case.resolve(&env).plugins, root.join("main"));
    assert_eq!(
        case.resolve(&env).selector.as_deref(),
        Some(SELECTOR),
        "the launch arguments come last"
    );

    let launcher_config = case.user.join("Library/Application Support/JetBrains").join(SELECTOR);
    write_file(
        launcher_config.join("idea.vmoptions"),
        option("idea.plugins.path", &root.join("config")),
    );
    assert_eq!(case.resolve(&env).plugins, root.join("config"));

    let toolbox = case.home.parent().unwrap().with_file_name("Idea.app.vmoptions");
    write_file(&toolbox, option("idea.plugins.path", &root.join("toolbox")));
    assert_eq!(
        case.resolve(&env).plugins,
        root.join("toolbox"),
        "the Toolbox-style file goes before the config file"
    );

    let custom = case.user.join("custom.vmoptions");
    write_file(&custom, option("idea.plugins.path", &root.join("custom")));
    let env = case.env(Os::Mac, &[("IDEA_VM_OPTIONS", &custom.display().to_string())]);
    assert_eq!(case.resolve(&env).plugins, root.join("custom"));

    let extra = format!("-Xmx2g '-Didea.plugins.path={}'", root.join("extra dir").display());
    let env = case.env(
        Os::Mac,
        &[("IDEA_VM_OPTIONS", &custom.display().to_string()), ("IJ_JAVA_OPTIONS", &extra)],
    );
    assert_eq!(case.resolve(&env).plugins, root.join("extra dir"));
}

#[test]
fn the_launcher_macros_name_the_user_home_the_ide_home_and_the_caches() {
    let case = Case::new();
    write_file(
        case.main_vm_options(),
        "-Didea.system.path=$USER_HOME/system\n-Didea.config.path=$APP_PACKAGE/Contents/config\n",
    );
    let mac = case.resolve(&case.env(Os::Mac, &[]));
    assert_eq!(mac.system, case.user.join("system"));
    assert_eq!(mac.config, case.home.join("config"));
    write_file(case.main_vm_options(), "-Didea.plugins.path=$IDE_HOME/plugins\n");
    let linux = case.resolve(&case.env(Os::Linux, &[]));
    assert_eq!(linux.plugins, case.home.join("plugins"));
    write_file(case.main_vm_options(), "-Didea.system.path=$IDE_CACHE_DIR/system\n");
    let linux = case.resolve(&case.env(Os::Linux, &[]));
    assert_eq!(linux.system, case.user.join(".cache/JetBrains").join(SELECTOR).join("system"));
}

#[test]
fn the_first_property_file_wins_and_a_vm_option_wins_over_every_file() {
    let case = Case::new();
    let root = case.user.join("dirs");
    write_file(
        case.home.join("bin/idea.properties"),
        format!(
            "idea.config.path={}\nidea.system.path={}\n",
            root.join("bin-config").display(),
            root.join("bin-system").display()
        ),
    );
    let env = case.env(Os::Linux, &[]);
    assert_eq!(case.resolve(&env).config, root.join("bin-config"));
    assert_eq!(
        case.resolve(&env).plugins,
        root.join("bin-config/plugins"),
        "a config path turns off the default plugins directory of the selector"
    );

    write_file(
        case.user.join("idea.properties"),
        format!("idea.config.path = {}\n", root.join("user-config").display()),
    );
    assert_eq!(case.resolve(&env).config, root.join("user-config"));
    assert_eq!(case.resolve(&env).system, root.join("bin-system"));

    let selector_config = case.user.join(".config/JetBrains").join(SELECTOR);
    write_file(
        selector_config.join("idea.properties"),
        format!("idea.config.path:{}\n", root.join("selector-config").display()),
    );
    assert_eq!(case.resolve(&env).config, root.join("selector-config"));

    let custom = case.user.join("custom.properties");
    write_file(&custom, format!("idea.config.path={}\n", root.join("custom-config").display()));
    let env = case.env(Os::Linux, &[("IDEA_PROPERTIES", &custom.display().to_string())]);
    assert_eq!(case.resolve(&env).config, root.join("custom-config"));

    write_file(case.main_vm_options(), option("idea.config.path", &root.join("option-config")));
    assert_eq!(case.resolve(&env).config, root.join("option-config"));
}

#[test]
fn a_property_value_expands_the_variables_and_a_leading_dot_dot() {
    let case = Case::new();
    let config = case.user.join("cfg");
    write_file(
        case.home.join("bin/idea.properties"),
        format!(
            "idea.config.path={}\nidea.plugins.path=${{idea.config.path}}/plugins\nidea.system.path=../system\n",
            config.display()
        ),
    );
    let paths = case.resolve(&case.env(Os::Linux, &[]));
    assert_eq!(paths.plugins, config.join("plugins"));
    assert_eq!(paths.system, case.home.join("system"));

    write_file(
        case.home.join("bin/idea.properties"),
        "idea.plugins.path=${idea.config.path}/my-plugins\nidea.system.path=${user.home}/.idea-system\n",
    );
    let paths = case.resolve(&case.env(Os::Linux, &[]));
    assert_eq!(
        paths.plugins,
        case.user.join(".config/JetBrains").join(SELECTOR).join("my-plugins"),
        "an unset config path is the default config directory"
    );
    assert_eq!(paths.system, case.user.join(".idea-system"));

    write_file(
        case.home.join("bin/idea.properties"),
        "idea.log.path=${java.io.tmpdir}/log\nidea.plugins.path=${java.home}/plugins\n",
    );
    require_error(
        resolve(&case.home, &case.home, &case.env(Os::Linux, &[])),
        "names the unknown property java.home",
    );
}

#[test]
fn the_staged_files_decide_and_a_dot_dot_starts_at_the_running_home() {
    let case = Case::new();
    let staged = case.user.join("staged/Contents");
    write_file(
        staged.join(PRODUCT_INFO),
        serde_json::json!({
            "productVendor": "JetBrains",
            "envVarBaseName": "IDEA",
            "dataDirectoryName": "IntelliJIdea2027.2",
            "launch": [{"vmOptionsFilePath": "idea.vmoptions", "additionalJvmArguments": ["-Didea.paths.selector=IntelliJIdea2027.2"]}],
        })
        .to_string(),
    );
    write_file(staged.join("bin/idea.properties"), "idea.system.path=../sys\n");
    write_file(
        case.home.join("bin/idea.properties"),
        format!("idea.system.path={}\n", case.user.join("old").display()),
    );
    let paths = resolve(&staged, &case.home, &case.env(Os::Linux, &[])).unwrap();
    assert_eq!(paths.selector.as_deref(), Some("IntelliJIdea2027.2"));
    assert_eq!(
        paths.system,
        case.home.join("sys"),
        "the staged property file decides, and a leading .. starts at the running home"
    );
}

#[test]
fn a_relative_explicit_path_and_a_home_without_a_launch_are_errors() {
    let case = Case::new();
    write_file(case.main_vm_options(), "-Didea.plugins.path=relative/plugins\n");
    require_error(
        resolve(&case.home, &case.home, &case.env(Os::Linux, &[])),
        "is not an absolute path",
    );

    let empty = Case::new();
    write_file(empty.home.join(PRODUCT_INFO), r#"{"launch":[]}"#);
    require_error(
        resolve(&empty.home, &empty.home, &empty.env(Os::Linux, &[])),
        "names no launch entry",
    );
}

#[test]
fn the_words_of_ij_java_options_split_as_a_shell_does() {
    assert_eq!(
        split_words(r#" -Xmx2g  '-Da=b c' "-Dd=\"e\"" -Df=g\ h "#),
        ["-Xmx2g", "-Da=b c", r#"-Dd="e""#, "-Df=g h"]
    );
    assert_eq!(split_words("   "), Vec::<String>::new());
}

#[test]
fn a_properties_file_parses_as_java_reads_it() {
    let text = "# comment\n! comment\n  a = 1\nb:2\nc 3\nd=x\\\n    y\ne=C:\\\\dir\\u0041\nf\n";
    let parsed: BTreeMap<String, String> = parse_properties(text).into_iter().collect();
    assert_eq!(
        parsed,
        BTreeMap::from(
            [("a", "1"), ("b", "2"), ("c", "3"), ("d", "xy"), ("e", "C:\\dirA"), ("f", "")]
                .map(|(key, value)| (key.to_owned(), value.to_owned()))
        )
    );
}

/// The normalizer of an explicit path takes a host path, because a component that is not UTF-8 has no slash form for
/// `distpath::clean`.
#[cfg(unix)]
#[test]
fn a_host_path_that_is_not_utf8_normalizes() {
    use std::ffi::OsStr;
    use std::os::unix::ffi::OsStrExt as _;

    use crate::update::ide_paths::normalized;

    let path = Path::new(OsStr::from_bytes(b"/home/\xff/./x/../idea"));
    assert!(path.to_str().is_none());
    assert_eq!(normalized(path), Path::new(OsStr::from_bytes(b"/home/\xff/idea")));
}
