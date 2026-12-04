// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The JUnit class of each test of the report.
//!
//! A target names one class for every test with the `junit_class` argument of the `rust_test_junit` rule. A target can
//! also name a class for the tests of each module of its binary, with `--wrapper-class-for-module=<module>=<class>`. One
//! process then runs the tests that several JUnit classes held, and each test keeps the class of the JUnit test that it
//! replaced. A test is in a module as the split of `--wrapper-include-module` reads it: one segment of its module path
//! is the module.

use crate::is_in_module;
use std::ffi::OsString;
use std::io;

/// The option that gives the tests of a module their class: `--wrapper-class-for-module=gates=com.example.GatesTest`.
const CLASS_FOR_MODULE_OPTION: &str = "--wrapper-class-for-module=";

/// The class names of the tests of one report.
#[derive(Debug, Default, PartialEq)]
pub(crate) struct Classes {
    /// The class of every test that no module of `modules` holds: the `junit_class` of the target.
    default: Option<String>,
    /// Each module with the class of its tests, in the order of the options.
    modules: Vec<(String, String)>,
}

impl Classes {
    #[cfg(test)]
    pub(crate) const fn new(default: Option<String>, modules: Vec<(String, String)>) -> Self {
        Self { default, modules }
    }

    /// The classes of the options of the tool in `args` with the class `default` of the target, and the other
    /// arguments in their order. An option without a module or a class, and a module with two classes, are refused.
    pub(crate) fn take_from(
        default: Option<String>,
        args: Vec<OsString>,
    ) -> io::Result<(Self, Vec<OsString>)> {
        let mut modules: Vec<(String, String)> = Vec::new();
        let mut rest = Vec::new();
        for arg in args {
            let Some(mapping) = arg
                .to_str()
                .and_then(|text| text.strip_prefix(CLASS_FOR_MODULE_OPTION))
            else {
                rest.push(arg);
                continue;
            };
            let (module, class) = mapping
                .split_once('=')
                .filter(|(module, class)| !module.is_empty() && !class.is_empty())
                .ok_or_else(|| {
                    io::Error::other(format!(
                        "The option {CLASS_FOR_MODULE_OPTION}{mapping} must name a module and a class: \
                         {CLASS_FOR_MODULE_OPTION}<module>=<class>."
                    ))
                })?;
            if modules.iter().any(|(known, _)| known == module) {
                return Err(io::Error::other(format!(
                    "The module {module} has more than one {CLASS_FOR_MODULE_OPTION} option."
                )));
            }
            modules.push((module.to_owned(), class.to_owned()));
        }
        Ok((Self { default, modules }, rest))
    }

    /// Whether a module of the binary has a class of its own. The report then holds one suite for each such class.
    pub(crate) const fn maps_modules(&self) -> bool {
        !self.modules.is_empty()
    }

    /// Whether a test gets a class of the target, so that each case is named by the last segment of its test name.
    pub(crate) const fn is_active(&self) -> bool {
        self.default.is_some() || self.maps_modules()
    }

    /// The class of the first module of the options that holds the test `name`.
    pub(crate) fn module_class(&self, name: &str) -> Option<&str> {
        self.modules
            .iter()
            .find(|(module, _)| is_in_module(name, module))
            .map(|(_, class)| class.as_str())
    }

    /// The class of the test `name`: the class of its module, else the class of the target.
    pub(crate) fn class_of(&self, name: &str) -> Option<&str> {
        self.module_class(name).or(self.default.as_deref())
    }

    /// Whether `class` is a class of the report: the class of the target or the class of a module.
    pub(crate) fn names(&self, class: &str) -> bool {
        self.default.as_deref() == Some(class)
            || self.modules.iter().any(|(_, known)| known == class)
    }

    /// Refuses a listing of `names` that gives the report two cases of one name under one class, a test that two
    /// modules of two classes hold, and a module that holds no test. A module without a test names a module that the
    /// binary does not have, so the class would report nothing.
    pub(crate) fn check(&self, names: &[String]) -> io::Result<()> {
        for (module, _) in &self.modules {
            if !names.iter().any(|name| is_in_module(name, module)) {
                return Err(io::Error::other(format!(
                    "The module {module} of {CLASS_FOR_MODULE_OPTION} holds no test of the binary."
                )));
            }
        }
        let mut seen: Vec<(&str, &str)> = Vec::new();
        for name in names {
            let mut classes = self
                .modules
                .iter()
                .filter(|(module, _)| is_in_module(name, module));
            if let (Some((first, first_class)), Some((second, second_class))) =
                (classes.next(), classes.next())
            {
                if first_class != second_class {
                    return Err(io::Error::other(format!(
                        "The test {name} is in the module {first} of the class {first_class} and in the module \
                         {second} of the class {second_class}. Map only one of them."
                    )));
                }
            }
            let Some(class) = self.class_of(name) else {
                continue;
            };
            let case = crate::junit::case_name(name);
            if let Some((first, _)) = seen.iter().find(|(first, first_class)| {
                *first_class == class && crate::junit::case_name(first) == case
            }) {
                return Err(io::Error::other(format!(
                    "The tests {first} and {name} have the one case name {case} under the class {class}. \
                     Rename one of them."
                )));
            }
            seen.push((name, class));
        }
        Ok(())
    }
}

#[cfg(test)]
#[path = "classes_test.rs"]
mod test;
