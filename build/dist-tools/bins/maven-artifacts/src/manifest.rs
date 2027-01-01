// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The file that the `maven_artifacts` rule writes: the published modules, and the facts of each module of their graph.

use std::collections::HashMap;
use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, anyhow, bail};
use modulesources::ModuleSources;

use crate::coordinates::Coordinates;

#[derive(Debug, Default)]
pub(crate) struct Manifest {
    /// The modules that the public repository gets, with the modules that they depend on.
    pub(crate) public: Vec<String>,
    /// The modules that only the private repository gets, with the modules that they depend on.
    pub(crate) proprietary: Vec<String>,
    /// The modules whose artifact also holds the classes of the modules that they depend on.
    pub(crate) squashed: Vec<String>,
    /// The modules that the build publishes only scrambled, so they have no Maven artifact.
    pub(crate) scrambled: Vec<String>,
    modules: HashMap<String, Module>,
}

#[derive(Debug, Default)]
pub(crate) struct Module {
    /// Whether the public repository on GitHub holds the module.
    pub(crate) community: bool,
    pub(crate) publishes_sources: bool,
    pub(crate) jar: String,
    pub(crate) sources: ModuleSources,
    /// The dependencies at run time, in the order of the Bazel target.
    pub(crate) dependencies: Vec<Dependency>,
}

#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub(crate) enum Scope {
    Runtime,
    /// A module that depends on this one compiles against the dependency too.
    Compile,
}

#[derive(Debug)]
pub(crate) struct Dependency {
    pub(crate) scope: Scope,
    pub(crate) target: Target,
}

#[derive(Debug)]
pub(crate) enum Target {
    Module(String),
    /// A library of a Maven repository, with each of its jars.
    Library(Vec<Coordinates>),
    /// The Bazel label of a library with a jar of no Maven repository.
    LocalLibrary(String),
}

impl Manifest {
    pub(crate) fn module(&self, name: &str) -> Result<&Module> {
        self.modules.get(name).ok_or_else(|| anyhow!("the graph has no module {name}"))
    }

    pub(crate) fn read(file: &Path) -> Result<Self> {
        let text = fs::read_to_string(file).with_context(|| format!("cannot read {}", file.display()))?;
        let mut manifest = Self::default();
        let mut current = None;
        for line in text.lines() {
            manifest
                .take_line(line, &mut current)
                .with_context(|| format!("cannot read the line '{line}' of {}", file.display()))?;
        }
        Ok(manifest)
    }

    fn take_line<'a>(&mut self, line: &'a str, current: &mut Option<&'a str>) -> Result<()> {
        let (key, value) = line.split_once('=').ok_or_else(|| anyhow!("the line has no '='"))?;
        let names = match key {
            "public" => Some(&mut self.public),
            "proprietary" => Some(&mut self.proprietary),
            "squashed" => Some(&mut self.squashed),
            "scrambled" => Some(&mut self.scrambled),
            _ => None,
        };
        if let Some(names) = names {
            names.push(value.to_owned());
            return Ok(());
        }
        if key == "module" {
            if self.modules.insert(value.to_owned(), Module::default()).is_some() {
                bail!("two targets have the module name {value}");
            }
            *current = Some(value);
            return Ok(());
        }
        let module = current
            .and_then(|name| self.modules.get_mut(name))
            .ok_or_else(|| anyhow!("the line is above the first module"))?;
        match key {
            "jar" => value.clone_into(&mut module.jar),
            "community" => module.community = value == "true",
            "publishes_sources" => module.publishes_sources = value == "true",
            "compile" => module.dependencies.push(dependency(Scope::Compile, value)?),
            "runtime" => module.dependencies.push(dependency(Scope::Runtime, value)?),
            _ if module.sources.take_line(key, value)? => {}
            _ => bail!("the key is unknown"),
        }
        Ok(())
    }
}

fn dependency(scope: Scope, value: &str) -> Result<Dependency> {
    let (kind, value) = value.split_once(' ').ok_or_else(|| anyhow!("the dependency has no kind"))?;
    let target = match kind {
        "module" => Target::Module(value.to_owned()),
        "library" => Target::Library(value.split(' ').map(Coordinates::parse).collect::<Result<_>>()?),
        "local_library" => Target::LocalLibrary(value.to_owned()),
        _ => bail!("the kind of the dependency is unknown"),
    };
    Ok(Dependency { scope, target })
}
