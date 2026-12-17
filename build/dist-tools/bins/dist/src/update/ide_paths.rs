// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The directories of an IDE home as the IDE resolves them on its next start: the config, plugins and system
//! directories, and the directory of the startup script.
//!
//! The rules are a port of two sources. The launcher part comes from `community/native/XPlatLauncher/src/default.rs`:
//! the order of the VM options, the user VM options file and the macros. The property part comes from
//! `community/platform/util/src/com/intellij/openapi/application/PathManager.java`: the property files, the variables
//! and the default directories. `resolve_config_dir` of `community/native/XPlatLauncher/src/managed_vm_options.rs` has
//! the config part of the same rules. The launcher is its own Cargo workspace with a release profile for size, so this
//! module ports the rules and does not share code with it.
//!
//! Out of scope:
//!
//! - `idea.paths.customizer`, because it runs code of the IDE;
//! - the `bin` directories of a checkout, which only a dev launch adds;
//! - a selector in a property file, because `PathManager` reads the selector before it reads the files.

use std::collections::BTreeMap;
use std::fs;
use std::io;
use std::path::{Component, Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use serde::Deserialize;

use pluginrepo::java_properties::parse_properties;

/// The path of `product-info.json` relative to the home.
pub(crate) const PRODUCT_INFO: &str = if cfg!(target_os = "macos") {
    "Resources/product-info.json"
} else {
    "product-info.json"
};
const PROPERTIES_FILE_NAME: &str = "idea.properties";
const PROPERTIES_FILE: &str = "idea.properties.file";
const PATHS_SELECTOR: &str = "idea.paths.selector";
const VENDOR_NAME: &str = "idea.vendor.name";
const HOME_PATH: &str = "idea.home.path";
const CONFIG_PATH: &str = "idea.config.path";
const SYSTEM_PATH: &str = "idea.system.path";
const PLUGINS_PATH: &str = "idea.plugins.path";
const USER_HOME: &str = "user.home";
/// The environment variable of extra VM options that the launcher appends after the files.
const JVM_OPTIONS_ENV_VAR: &str = "IJ_JAVA_OPTIONS";
/// The vendor of `PathManager` when no property and no application info names one.
const DEFAULT_VENDOR: &str = "JetBrains";

/// The operating system whose path rules apply.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Os {
    Mac,
    Windows,
    Linux,
}

impl Os {
    pub(crate) const CURRENT: Self = if cfg!(target_os = "macos") {
        Self::Mac
    } else if cfg!(windows) {
        Self::Windows
    } else {
        Self::Linux
    };

    /// The directory below `bin` with the files of this OS.
    const fn bin_directory(self) -> &'static str {
        match self {
            Self::Mac => "mac",
            Self::Windows => "win",
            Self::Linux => "linux",
        }
    }
}

/// The facts of the user that the rules read: the OS, the home directory of the user and the environment.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Env {
    pub(crate) os: Os,
    pub(crate) user_home: PathBuf,
    pub(crate) vars: BTreeMap<String, String>,
}

impl Env {
    /// The facts of this process, or `None` when the home directory of the user is unknown.
    pub(crate) fn system() -> Option<Self> {
        let name = if cfg!(windows) { "USERPROFILE" } else { "HOME" };
        let user_home = std::env::var_os(name).filter(|value| !value.is_empty())?;
        Some(Self {
            os: Os::CURRENT,
            user_home: PathBuf::from(user_home),
            vars: std::env::vars_os()
                .filter_map(|(name, value)| Some((name.into_string().ok()?, value.into_string().ok()?)))
                .collect(),
        })
    }

    /// The value of an environment variable, or `None` when it is absent or empty.
    pub(crate) fn var(&self, name: &str) -> Option<&str> {
        self.vars.get(name).map(String::as_str).filter(|value| !value.is_empty())
    }
}

/// The directories of a home.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct IdePaths {
    /// The paths selector, or `None` when the launch names none.
    pub(crate) selector: Option<String>,
    pub(crate) config: PathBuf,
    pub(crate) plugins: PathBuf,
    pub(crate) system: PathBuf,
}

impl IdePaths {
    /// The directory of `action.script`, `PathManager.getStartupScriptDir`.
    pub(crate) fn startup_script(&self) -> PathBuf {
        self.system.join("plugins")
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct HomeInfo {
    #[serde(default)]
    product_vendor: String,
    #[serde(default)]
    env_var_base_name: String,
    #[serde(default)]
    data_directory_name: String,
    #[serde(default)]
    launch: Vec<HomeLaunch>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct HomeLaunch {
    vm_options_file_path: Option<String>,
    #[serde(default)]
    additional_jvm_arguments: Vec<String>,
}

/// Resolves the directories of the IDE at `home`, in the form of `--home`.
///
/// `files` holds the files of the home: `home` itself, or a staged copy that the apply step puts at `home`. The launcher
/// macros, the Toolbox-style VM options file and a leading `..` read `home`. The launcher takes the first launch entry.
pub(crate) fn resolve(files: &Path, home: &Path, env: &Env) -> Result<IdePaths> {
    let info_file = files.join(PRODUCT_INFO);
    let info: HomeInfo = serde_json::from_slice(&fs::read(&info_file).with_context(|| format!("cannot read {}", info_file.display()))?)
        .with_context(|| format!("{} is not a product-info.json", info_file.display()))?;
    let launch = info
        .launch
        .first()
        .with_context(|| format!("{} names no launch entry", info_file.display()))?;
    let vm_options_path = launch
        .vm_options_file_path
        .as_deref()
        .with_context(|| format!("the first launch entry of {} names no vmOptionsFilePath", info_file.display()))?;
    let product_info_directory = info_file.parent().unwrap_or(files);
    let main_vm_options = product_info_directory.join(vm_options_path);

    let mut options = read_vm_options(&main_vm_options)?;
    if let Some(user_file) = user_vm_options_file(&info, &main_vm_options, home, env) {
        options.extend(read_vm_options(&user_file)?);
    }
    if let Some(extra) = env.var(JVM_OPTIONS_ENV_VAR) {
        options.extend(split_words(extra));
    }
    options.extend(launch.additional_jvm_arguments.iter().cloned());
    let caches = launcher_caches_home(env).join(&info.product_vendor).join(&info.data_directory_name);
    let options: Vec<String> = options
        .iter()
        .map(|option| expand_launcher_macros(option, &env.user_home, home, &caches, env.os))
        .collect();

    let mut properties = system_properties(&options);
    if let Some(file) = env.var(&format!("{}_PROPERTIES", info.env_var_base_name))
        && Path::new(file.trim()).is_file()
    {
        properties.insert(PROPERTIES_FILE.to_owned(), file.trim().to_owned());
    }

    let selector = properties.get(PATHS_SELECTOR).cloned();
    let vendor = properties.get(VENDOR_NAME).cloned().unwrap_or_else(|| {
        if info.product_vendor.is_empty() {
            DEFAULT_VENDOR.to_owned()
        } else {
            info.product_vendor.clone()
        }
    });
    let resolver = Resolver {
        env,
        files,
        home,
        selector: selector.as_deref(),
        vendor: &vendor,
    };
    load_property_files(&mut properties, &resolver)?;
    resolver.paths(&properties)
}

/// The user VM options file of the launcher: `<ENV>_VM_OPTIONS`, else the Toolbox-style file beside the base, else the
/// file with the name of the main file in `<OS config home>/<vendor>/<dataDirectoryName>`.
fn user_vm_options_file(info: &HomeInfo, main_vm_options: &Path, home: &Path, env: &Env) -> Option<PathBuf> {
    if let Some(file) = env.var(&format!("{}_VM_OPTIONS", info.env_var_base_name)) {
        let file = PathBuf::from(file.trim());
        if file.is_file() {
            return Some(file);
        }
    }
    let base = if env.os == Os::Mac { home.parent()? } else { home };
    let mut toolbox_name = base.file_name()?.to_os_string();
    toolbox_name.push(".vmoptions");
    let toolbox = base.with_file_name(toolbox_name);
    if toolbox.is_file() {
        return Some(toolbox);
    }
    let config_file = launcher_config_home(env)
        .join(&info.product_vendor)
        .join(&info.data_directory_name)
        .join(main_vm_options.file_name()?);
    config_file.is_file().then_some(config_file)
}

/// The OS config home of the launcher.
fn launcher_config_home(env: &Env) -> PathBuf {
    match env.os {
        Os::Mac => env.user_home.join("Library/Application Support"),
        Os::Windows => env
            .var("APPDATA")
            .map_or_else(|| env.user_home.join("AppData").join("Roaming"), PathBuf::from),
        Os::Linux => env
            .var("XDG_CONFIG_HOME")
            .map_or_else(|| env.user_home.join(".config"), PathBuf::from),
    }
}

/// The OS caches home of the launcher.
fn launcher_caches_home(env: &Env) -> PathBuf {
    match env.os {
        Os::Mac => env.user_home.join("Library/Caches"),
        Os::Windows => env
            .var("LOCALAPPDATA")
            .map_or_else(|| env.user_home.join("AppData").join("Local"), PathBuf::from),
        Os::Linux => env
            .var("XDG_CACHE_HOME")
            .map_or_else(|| env.user_home.join(".cache"), PathBuf::from),
    }
}

/// Reads the lines of a VM options file without the empty lines and the comments. An absent file has no lines.
fn read_vm_options(file: &Path) -> Result<Vec<String>> {
    let text = match fs::read_to_string(file) {
        Ok(text) => text,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(Vec::new()),
        Err(error) => return Err(error).with_context(|| format!("cannot read {}", file.display())),
    };
    Ok(text
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty() && !line.starts_with('#'))
        .map(str::to_owned)
        .collect())
}

/// Splits a value of `IJ_JAVA_OPTIONS` into words as a POSIX shell does: at whitespace outside quotes, with `'`, `"`
/// and `\`.
pub(crate) fn split_words(text: &str) -> Vec<String> {
    let mut words = Vec::new();
    let mut word = String::new();
    let mut in_word = false;
    let mut chars = text.chars();
    while let Some(char) = chars.next() {
        match char {
            '\'' => {
                in_word = true;
                word.extend(chars.by_ref().take_while(|next| *next != '\''));
            }
            '"' => {
                in_word = true;
                while let Some(next) = chars.next() {
                    match next {
                        '"' => break,
                        '\\' => word.extend(chars.next()),
                        _ => word.push(next),
                    }
                }
            }
            '\\' => {
                in_word = true;
                word.extend(chars.next());
            }
            _ if char.is_whitespace() => {
                if in_word {
                    words.push(std::mem::take(&mut word));
                    in_word = false;
                }
            }
            _ => {
                in_word = true;
                word.push(char);
            }
        }
    }
    if in_word {
        words.push(word);
    }
    words
}

/// Replaces the launcher macros of the user home, the IDE home and the IDE caches directory in one VM option.
fn expand_launcher_macros(option: &str, user_home: &Path, home: &Path, caches: &Path, os: Os) -> String {
    let (user_home_macro, home_macro, caches_macro) = match os {
        Os::Windows => ("%USER_HOME%", "%IDE_HOME%", "%IDE_CACHE_DIR%"),
        Os::Mac => ("$USER_HOME", "$APP_PACKAGE/Contents", "$IDE_CACHE_DIR"),
        Os::Linux => ("$USER_HOME", "$IDE_HOME", "$IDE_CACHE_DIR"),
    };
    option
        .replace(user_home_macro, &user_home.display().to_string())
        .replace(home_macro, &home.display().to_string())
        .replace(caches_macro, &caches.display().to_string())
}

/// The system properties of `-D<name>=<value>` options. The last option of a name wins, as in the JVM.
fn system_properties(options: &[String]) -> BTreeMap<String, String> {
    options
        .iter()
        .filter_map(|option| option.strip_prefix("-D"))
        .map(|property| match property.split_once('=') {
            Some((name, value)) => (name.to_owned(), value.to_owned()),
            None => (property.to_owned(), String::new()),
        })
        .collect()
}

/// The facts that the rules of `PathManager` read besides the properties.
struct Resolver<'a> {
    env: &'a Env,
    /// The files of the home, which can be a staged copy.
    files: &'a Path,
    /// The home where the IDE runs.
    home: &'a Path,
    selector: Option<&'a str>,
    vendor: &'a str,
}

impl Resolver<'_> {
    /// `PathManager.platformPath`: `<root>/<vendor>/<selector>/<sub>`, with the root of the OS.
    fn platform_path(&self, selector: &str, mac: (&str, &str), windows: (&str, &str), xdg: (&str, &str, &str)) -> PathBuf {
        let env = self.env;
        let (root, sub) = match env.os {
            Os::Mac => (env.user_home.join("Library").join(mac.0), mac.1),
            Os::Windows => {
                let fallback = if windows.0.starts_with("LOCAL") { "Local" } else { "Roaming" };
                let root = env
                    .var(windows.0)
                    .map_or_else(|| env.user_home.join("AppData").join(fallback), PathBuf::from);
                (root, windows.1)
            }
            Os::Linux => (env.var(xdg.0).map_or_else(|| env.user_home.join(xdg.1), PathBuf::from), xdg.2),
        };
        let mut path = root.join(self.vendor);
        if !selector.is_empty() {
            path.push(selector);
        }
        if !sub.is_empty() {
            path.push(sub);
        }
        path
    }

    fn default_config(&self, selector: &str) -> PathBuf {
        self.platform_path(
            selector,
            ("Application Support", ""),
            ("APPDATA", ""),
            ("XDG_CONFIG_HOME", ".config", ""),
        )
    }

    fn default_plugins(&self, selector: &str) -> PathBuf {
        self.platform_path(
            selector,
            ("Application Support", "plugins"),
            ("APPDATA", "plugins"),
            ("XDG_DATA_HOME", ".local/share", ""),
        )
    }

    fn default_system(&self, selector: &str) -> PathBuf {
        self.platform_path(selector, ("Caches", ""), ("LOCALAPPDATA", ""), ("XDG_CACHE_HOME", ".cache", ""))
    }

    /// `PathManager.getExplicitPath`: the value without one pair of quotes, with `~/` as the user home. A relative
    /// path depends on the working directory of the IDE, so it is an error.
    fn explicit(&self, properties: &BTreeMap<String, String>, name: &str) -> Result<Option<PathBuf>> {
        let Some(value) = properties.get(name) else {
            return Ok(None);
        };
        let value = value.strip_prefix('"').and_then(|inner| inner.strip_suffix('"')).unwrap_or(value);
        let path = match value.strip_prefix("~/").or_else(|| value.strip_prefix("~\\")) {
            Some(rest) => self.env.user_home.join(rest),
            None => PathBuf::from(value),
        };
        if !path.is_absolute() {
            bail!("the property {name}={value} is not an absolute path, and the IDE resolves it against its working directory");
        }
        Ok(Some(normalized(&path)))
    }

    fn config(&self, properties: &BTreeMap<String, String>) -> Result<PathBuf> {
        Ok(match (self.explicit(properties, CONFIG_PATH)?, self.selector) {
            (Some(path), _) => path,
            (None, Some(selector)) => self.default_config(selector),
            (None, None) => self.home.join("config"),
        })
    }

    fn system(&self, properties: &BTreeMap<String, String>) -> Result<PathBuf> {
        Ok(match (self.explicit(properties, SYSTEM_PATH)?, self.selector) {
            (Some(path), _) => path,
            (None, Some(selector)) => self.default_system(selector),
            (None, None) => self.home.join("system"),
        })
    }

    /// `PathManager.getPluginsDir`: the explicit path, else the default of the selector when no config path is set,
    /// else `<config>/plugins`.
    fn paths(&self, properties: &BTreeMap<String, String>) -> Result<IdePaths> {
        let config = self.config(properties)?;
        let plugins = match (self.explicit(properties, PLUGINS_PATH)?, self.selector) {
            (Some(path), _) => path,
            (None, Some(selector)) if !properties.contains_key(CONFIG_PATH) => self.default_plugins(selector),
            _ => config.join("plugins"),
        };
        Ok(IdePaths {
            selector: self.selector.map(str::to_owned),
            config,
            plugins,
            system: self.system(properties)?,
        })
    }

    /// `PathManager.substituteVars`: a leading `..` starts at `<home>/bin`, and each `${name}` takes the property, else
    /// `user.home`, or the home, config or system path for those names. The IDE reads any system property of the JVM
    /// there, and the updater does not know the others. So another name is an error when `strict`, else the empty text.
    fn substitute(&self, value: &str, properties: &BTreeMap<String, String>, strict: bool) -> Result<String> {
        let mut text = if value.starts_with("..") {
            format!(
                "{}{}bin{}{value}",
                self.home.display(),
                separator(self.env.os),
                separator(self.env.os)
            )
        } else {
            value.to_owned()
        };
        while let Some(start) = text.find("${") {
            let Some(length) = text[start + 2..].find('}') else { break };
            let name = text[start + 2..start + 2 + length].to_owned();
            let replacement = match properties.get(&name) {
                Some(value) => value.clone(),
                None => match name.as_str() {
                    HOME_PATH => self.home.display().to_string(),
                    CONFIG_PATH => self.config(properties)?.display().to_string(),
                    SYSTEM_PATH => self.system(properties)?.display().to_string(),
                    USER_HOME => self.env.user_home.display().to_string(),
                    _ if strict => bail!("the property value {value} names the unknown property {name}"),
                    _ => String::new(),
                },
            };
            text.replace_range(start..start + 3 + length, &replacement);
        }
        Ok(text)
    }
}

const fn separator(os: Os) -> char {
    if matches!(os, Os::Windows) { '\\' } else { '/' }
}

/// `PathManager.loadProperties`: reads the property files in order. A property that the options or an earlier file
/// set keeps its value. `idea.home.path` cannot be set.
fn load_property_files(properties: &mut BTreeMap<String, String>, resolver: &Resolver<'_>) -> Result<()> {
    let mut files: Vec<PathBuf> = Vec::new();
    if let Some(custom) = properties.get(PROPERTIES_FILE) {
        files.push(PathBuf::from(custom));
    }
    if let Some(selector) = resolver.selector {
        files.push(resolver.default_config(selector).join(PROPERTIES_FILE_NAME));
    }
    files.push(resolver.env.user_home.join(PROPERTIES_FILE_NAME));
    let bin = resolver.files.join("bin");
    let os_bin = bin.join(resolver.env.os.bin_directory());
    let arch = if cfg!(target_arch = "x86_64") {
        Some("amd64")
    } else if cfg!(target_arch = "aarch64") {
        Some("aarch64")
    } else {
        None
    };
    files.push(bin.join(PROPERTIES_FILE_NAME));
    files.push(os_bin.join(PROPERTIES_FILE_NAME));
    if let Some(arch) = arch {
        files.push(os_bin.join(arch).join(PROPERTIES_FILE_NAME));
    }
    for file in files {
        let text = match fs::read_to_string(&file) {
            Ok(text) => text,
            Err(error) if matches!(error.kind(), io::ErrorKind::NotFound | io::ErrorKind::PermissionDenied) => continue,
            Err(error) => return Err(error).with_context(|| format!("cannot read {}", file.display())),
        };
        for (name, value) in parse_properties(&text) {
            if name == HOME_PATH || properties.contains_key(&name) {
                continue;
            }
            // Only a wrong path matters, so an unknown name fails only the value of a path property.
            let strict = matches!(name.as_str(), CONFIG_PATH | SYSTEM_PATH | PLUGINS_PATH);
            let value = resolver.substitute(&value, properties, strict)?;
            properties.insert(name, value);
        }
    }
    Ok(())
}

/// The path without `.` and with each `..` applied to the part before it, as `Path.normalize` of Java does.
///
/// It takes a host path, and `distpath::clean` takes the slash form. A Windows prefix and a component that is not UTF-8
/// have no slash form.
pub(crate) fn normalized(path: &Path) -> PathBuf {
    let mut result = PathBuf::new();
    for component in path.components() {
        match component {
            Component::CurDir => {}
            Component::ParentDir => {
                result.pop();
            }
            other => result.push(other),
        }
    }
    result
}

#[cfg(test)]
mod tests;
