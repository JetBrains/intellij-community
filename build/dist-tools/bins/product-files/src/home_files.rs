// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The text files of the home that the tool renders from templates: the scripts of `bin`, the readme of the Linux
//! archive and the template files of the product. The OS builders of the build scripts write the same files:
//! `LinuxDistributionBuilder.generateScripts` and `generateReadme`, `MacDistributionBuilder.generateScripts`,
//! `WindowsDistributionBuilder.generateScripts`, and `copyDeclaredDistFiles` for a `DistTemplateFile`.

use std::collections::{BTreeMap, HashMap};

use anyhow::{Context, bail};

use crate::model::{CustomCommand, JvmArguments, JvmArgumentsRef, TemplateFile, TemplateValue};
use crate::render::{
    LaunchNames, OS_LINUX, OS_MAC, OS_WINDOWS, Platform, Product, additional_jvm_arguments, data_directory_name, launch_boot_class_path,
};

/// One rendered file of the home: its text and whether it gets the executable bit.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct HomeFile {
    pub text: String,
    pub executable: bool,
}

/// The template of the Linux launcher script, keyed by its path below `platform/build-scripts/resources`.
pub(crate) const LINUX_LAUNCHER_TEMPLATE: &str = "linux/scripts/executable-template.sh";
/// The template of `Install-Linux-tar.txt`.
pub(crate) const LINUX_README: &str = "linux/Install-Linux-tar.txt";
/// The template of the Windows launcher script.
pub(crate) const WINDOWS_LAUNCHER_TEMPLATE: &str = "win/scripts/executable-template.bat";
/// The scripts that start the launcher with a command, in each OS directory of the templates.
const SCRIPT_NAMES: [&str; 3] = ["format", "inspect", "ltedit"];
/// The custom command that the Linux script of the embedded frontend starts.
const FRONTEND_COMMAND: &str = "thinClient";

/// The key of a script template of `os`, such as `mac/scripts/format.sh`.
pub(crate) fn script_template(os: &str, name: &str) -> String {
    match os {
        OS_LINUX => format!("linux/scripts/{name}.sh"),
        OS_MAC => format!("mac/scripts/{name}.sh"),
        _ => format!("win/scripts/{name}.bat"),
    }
}

/// Replaces each `<marker><name><marker>` of `values` in order, as `substituteTemplatePlaceholders` of `file.kt` does.
///
/// With `must_use_all`, a value whose placeholder the text lacks fails. A line that still holds a placeholder after the
/// replacement fails too, as the production check does: a marker, at least one character, then a marker.
fn substitute(text: &str, marker: &str, values: &[(&str, &str)], must_use_all: bool, template: &str) -> anyhow::Result<String> {
    let mut result = text.to_owned();
    let mut missing = Vec::new();
    for (name, value) in values {
        let placeholder = format!("{marker}{name}{marker}");
        if !result.contains(&placeholder) {
            missing.push(placeholder.clone());
        }
        result = result.replace(&placeholder, value);
    }
    if must_use_all && !missing.is_empty() {
        bail!("the template {template} has no placeholder {}", missing.join(" "));
    }
    if let Some((index, line)) = result.split('\n').enumerate().find(|(_, line)| holds_placeholder(line, marker)) {
        bail!("the template {template} keeps a placeholder in line {}: {line}", index + 1);
    }
    Ok(result)
}

/// Whether `line` matches the Java pattern `<marker>.+<marker>`. The Java `.` matches no line terminator.
pub(crate) fn holds_placeholder(line: &str, marker: &str) -> bool {
    let mut search = 0;
    while let Some(offset) = line[search..].find(marker) {
        let start = search + offset + marker.len();
        let rest = &line[start..];
        let end = rest.find(['\r', '\u{85}', '\u{2028}', '\u{2029}']).unwrap_or(rest.len());
        // At least one character, then the marker, before a line terminator.
        if let Some(first) = rest[..end].chars().next()
            && rest[first.len_utf8()..end].contains(marker)
        {
            return true;
        }
        search = start;
    }
    false
}

/// `StringUtilRt.convertLineSeparators`: each `\r\n`, `\r` and `\n` becomes `separator`.
fn convert_line_separators(text: &str, separator: &str) -> String {
    text.replace("\r\n", "\n").replace('\r', "\n").replace('\n', separator)
}

/// `WindowsDistributionBuilder.toDosLineEndings`.
fn to_dos_line_endings(text: &str) -> String {
    text.replace('\r', "").replace('\n', "\r\n")
}

/// The facts that the files of one product and one OS read.
pub(crate) struct HomeFacts<'a> {
    pub product: &'a Product<'a>,
    pub target: Platform,
    /// The text of the main vmoptions file of the OS.
    pub vm_options: &'a str,
    /// The text of the vmoptions file of the embedded frontend, or `None` for a product without one.
    pub frontend_vm_options: Option<&'a str>,
    /// The base file name of the embedded frontend, from the plan of the frontend. On Linux the frontend gets the launcher
    /// script `bin/<name>.sh`. `None` for a product without a frontend.
    pub frontend_base_file_name: Option<&'a str>,
    pub opened_packages: &'a [String],
}

impl HomeFacts<'_> {
    fn value(&self, value: TemplateValue) -> anyhow::Result<String> {
        let model = self.product.model;
        Ok(match value {
            TemplateValue::FullProductName => self.product.application_info.full_product_name.clone(),
            TemplateValue::BaseFileName => model.base_file_name.clone(),
            TemplateValue::LauncherScriptName => format!("{}.sh", model.base_file_name),
            TemplateValue::SystemSelector => data_directory_name(self.product),
            TemplateValue::ProductCode => model.product_code.clone(),
            TemplateValue::EnvVarBaseName => model.env_var_base_name.clone(),
            TemplateValue::DefaultXmx => self.default_xmx()?,
        })
    }

    /// The first `-Xmx` line of the main vmoptions file, without surrounding whitespace.
    fn default_xmx(&self) -> anyhow::Result<String> {
        first_xmx(self.vm_options).with_context(|| format!("the vmoptions file of {} has no -Xmx line", self.target.os))
    }

    /// The JVM arguments `jvm` as a script states them: an argument with a path macro in quotes.
    fn script_jvm_arguments(&self, jvm: &JvmArguments) -> String {
        let data_directory_name = data_directory_name(self.product);
        let names = LaunchNames {
            vendor_name: &self.product.application_info.short_company_name,
            data_directory_name: &data_directory_name,
        };
        additional_jvm_arguments(jvm, &names, self.target, self.opened_packages, false, true).join(" ")
    }
}

/// The first `-Xmx` line of the vmoptions text `vm_options`, without surrounding whitespace.
fn first_xmx(vm_options: &str) -> Option<String> {
    vm_options
        .lines()
        .find(|line| line.starts_with("-Xmx"))
        .map(|line| line.trim().to_owned())
}

/// The command and the JVM arguments that the Linux script of the embedded frontend starts: the [`FRONTEND_COMMAND`]
/// of the model, which renders the frontend JVM arguments.
fn frontend_launch<'a>(facts: &'a HomeFacts<'_>) -> anyhow::Result<(&'a CustomCommand, &'a JvmArguments)> {
    let model = facts.product.model;
    let Some(command) = model
        .custom_commands
        .iter()
        .find(|command| command.commands.iter().any(|name| name == FRONTEND_COMMAND))
    else {
        bail!("the Linux script of the frontend needs a {FRONTEND_COMMAND} command, and the model states none");
    };
    if command.jvm_arguments != Some(JvmArgumentsRef::Frontend) {
        bail!("the {FRONTEND_COMMAND} command does not render the frontend JVM arguments");
    }
    let Some(jvm) = &model.frontend_jvm_arguments else {
        bail!("the {FRONTEND_COMMAND} command names the frontend JVM arguments, but the model states no frontendJvmArguments");
    };
    Ok((command, jvm))
}

/// Renders the scripts, the readme and the template files of one product for one OS, keyed by their path in the home.
///
/// `templates` maps a template key to its text: a script template by its path below `platform/build-scripts/resources`,
/// and a template file of the model by its `template`. A language server gets no readme.
pub(crate) fn render_home_files(facts: &HomeFacts<'_>, templates: &HashMap<String, String>) -> anyhow::Result<BTreeMap<String, HomeFile>> {
    let model = facts.product.model;
    let template = |key: &str| -> anyhow::Result<&str> {
        templates
            .get(key)
            .map(String::as_str)
            .with_context(|| format!("no --template for {key}"))
    };
    let application_info = facts.product.application_info;
    let full_name = application_info.full_product_name.as_str();
    let vendor = application_info.short_company_name.as_str();
    let base = model.base_file_name.as_str();
    let inspect = model.inspect_command_name.as_str();
    let system_selector = data_directory_name(facts.product);
    let mut files = BTreeMap::new();
    let mut add = |path: String, text: String, executable: bool| -> anyhow::Result<()> {
        if files.insert(path.clone(), HomeFile { text, executable }).is_some() {
            bail!("two files of the home go to {path}");
        }
        Ok(())
    };
    match facts.target.os {
        OS_LINUX => {
            let script_name = format!("{base}.sh");
            // LinuxDistributionBuilder.copyScript: the line ends become LF before the replacement.
            let render = |key: &str, values: &[(&str, &str)]| -> anyhow::Result<String> {
                substitute(&template(key)?.replace('\r', ""), "__", values, false, key)
            };
            let product_values = [
                ("product_full", full_name),
                ("product_uc", model.env_var_base_name.as_str()),
                ("product_vendor", vendor),
                ("product_code", model.product_code.as_str()),
                ("script_name", script_name.as_str()),
            ];
            for name in SCRIPT_NAMES {
                let (file_name, text) = rename_inspect(name, inspect, render(&script_template(OS_LINUX, name), &product_values)?);
                add(format!("bin/{file_name}.sh"), text, true)?;
            }
            let class_path = linux_class_path(&launch_boot_class_path(facts.product)?)?;
            let xmx = facts.default_xmx()?;
            let jvm_arguments = facts.script_jvm_arguments(&model.launch.jvm_arguments);
            let launcher_values = [
                ("vm_options", base),
                ("system_selector", system_selector.as_str()),
                ("ide_jvm_args", jvm_arguments.as_str()),
                ("ide_default_xmx", xmx.as_str()),
                ("class_path", class_path.as_str()),
                ("main_class_name", model.launch.main_class.as_str()),
            ];
            let text = render(LINUX_LAUNCHER_TEMPLATE, &[&product_values[..], &launcher_values[..]].concat())?;
            add(format!("bin/{script_name}"), text, true)?;
            if let Some(frontend) = facts.frontend_base_file_name {
                // LinuxDistributionBuilder.copyFilesForOsDistribution: generateLauncherScript over the context of the
                // embedded frontend. That context has the full name, the vendor and the system selector of the product.
                // The template states no product code, so the frontend script gets none.
                let (command, jvm) = frontend_launch(facts)?;
                let Some(env_var_base_name) = &command.env_var_base_name else {
                    bail!("the {FRONTEND_COMMAND} command states no envVarBaseName");
                };
                let Some(main_class) = &command.main_class else {
                    bail!("the {FRONTEND_COMMAND} command states no mainClass");
                };
                let Some(frontend_vm_options) = facts.frontend_vm_options else {
                    bail!("the Linux script of the frontend needs the frontend vmoptions file, and the model states none");
                };
                let xmx = first_xmx(frontend_vm_options)
                    .with_context(|| format!("the frontend vmoptions file of {} has no -Xmx line", facts.target.os))?;
                let frontend_script_name = format!("{frontend}.sh");
                let class_path = linux_class_path(&command.boot_class_path_jar_names)?;
                let jvm_arguments = facts.script_jvm_arguments(jvm);
                let values = [
                    ("product_full", full_name),
                    ("product_uc", env_var_base_name.as_str()),
                    ("product_vendor", vendor),
                    ("script_name", frontend_script_name.as_str()),
                    ("vm_options", frontend),
                    ("system_selector", system_selector.as_str()),
                    ("ide_jvm_args", jvm_arguments.as_str()),
                    ("ide_default_xmx", xmx.as_str()),
                    ("class_path", class_path.as_str()),
                    ("main_class_name", main_class.as_str()),
                ];
                add(
                    format!("bin/{frontend_script_name}"),
                    render(LINUX_LAUNCHER_TEMPLATE, &values)?,
                    true,
                )?;
            }
            if !model.language_server {
                // LinuxDistributionBuilder.generateReadme
                let values = [
                    ("product_full", full_name),
                    ("product", base),
                    ("product_vendor", vendor),
                    ("system_selector", system_selector.as_str()),
                ];
                let text = substitute(&template(LINUX_README)?.replace('\r', ""), "@@", &values, true, LINUX_README)?;
                add("Install-Linux-tar.txt".to_owned(), text, false)?;
            }
        }
        OS_MAC => {
            for name in SCRIPT_NAMES {
                let key = script_template(OS_MAC, name);
                // MacDistributionBuilder.generateScripts drops every `\r` before the replacement.
                let values = [("product_full", full_name), ("script_name", base), ("inspectCommandName", inspect)];
                let text = substitute(&template(&key)?.replace('\r', ""), "@@", &values, false, &key)?;
                let file_name = if name == "inspect" {
                    format!("{inspect}.sh")
                } else {
                    format!("{name}.sh")
                };
                add(format!("bin/{file_name}"), text, true)?;
            }
        }
        OS_WINDOWS if model.windows_batch_launchers => {
            let script_name = format!("{base}.bat");
            let vm_options = format!("{base}64.exe");
            let class_path: String = launch_boot_class_path(facts.product)?
                .iter()
                .map(|jar| format!("\nECHO|SET /P=\"\"%IDE_HOME:\\=/%/lib/{jar}\";\" >> \"%ARG_FILE%\""))
                .collect();
            let jvm_arguments = facts.script_jvm_arguments(&model.launch.jvm_arguments);
            let values = [
                ("product_full", full_name),
                ("product_uc", model.env_var_base_name.as_str()),
                ("product_vendor", vendor),
                ("vm_options", vm_options.as_str()),
                ("system_selector", system_selector.as_str()),
                ("ide_jvm_args", jvm_arguments.as_str()),
                ("class_path", class_path.as_str()),
                ("base_name", base),
                ("main_class_name", model.launch.main_class.as_str()),
            ];
            let text = substitute(template(WINDOWS_LAUNCHER_TEMPLATE)?, "@@", &values, true, WINDOWS_LAUNCHER_TEMPLATE)?;
            add(format!("bin/{script_name}"), to_dos_line_endings(&text), false)?;
            for name in SCRIPT_NAMES {
                let key = script_template(OS_WINDOWS, name);
                let values = [("product_full", full_name), ("script_name", script_name.as_str())];
                let (file_name, text) = rename_inspect(name, inspect, substitute(template(&key)?, "@@", &values, true, &key)?);
                add(format!("bin/{file_name}.bat"), to_dos_line_endings(&text), false)?;
            }
        }
        _ => {}
    }
    for file in model
        .template_files
        .iter()
        .filter(|file| file.os.iter().any(|os| os == facts.target.os))
    {
        add(
            file.path.clone(),
            render_template_file(file, facts, template(&file.template)?)?,
            file.executable,
        )?;
    }
    Ok(files)
}

/// The base name and the text of the script `name`. Another inspect command renames the inspect script and the command
/// in it, as `copyInspectScript` and `BuildContextImpl.patchInspectScript` do.
fn rename_inspect<'a>(name: &'a str, inspect: &'a str, text: String) -> (&'a str, String) {
    if name == "inspect" && inspect != "inspect" {
        (inspect, text.replace(" inspect ", &format!(" {inspect} ")))
    } else {
        (name, text)
    }
}

/// The `CLASS_PATH` lines of the Linux launcher script.
fn linux_class_path(jars: &[String]) -> anyhow::Result<String> {
    let Some((first, rest)) = jars.split_first() else {
        bail!("the launch has no boot class path");
    };
    let mut result = format!("CLASS_PATH=\"$IDE_HOME/lib/{first}\"");
    for jar in rest {
        result.push_str(&format!("\nCLASS_PATH=\"$CLASS_PATH:$IDE_HOME/lib/{jar}\""));
    }
    Ok(result)
}

/// Renders one template file of the model, as `substituteDistTemplate` of `DistTemplateFiles.kt` does.
fn render_template_file(file: &TemplateFile, facts: &HomeFacts<'_>, text: &str) -> anyhow::Result<String> {
    let values = file
        .values
        .iter()
        .map(|(name, value)| Ok((name.as_str(), facts.value(*value)?)))
        .collect::<anyhow::Result<Vec<_>>>()?;
    let pairs: Vec<(&str, &str)> = values.iter().map(|(name, value)| (*name, value.as_str())).collect();
    let text = substitute(text, &file.marker, &pairs, true, &file.template)?;
    Ok(convert_line_separators(&text, &file.line_separator))
}

#[cfg(test)]
mod tests;
