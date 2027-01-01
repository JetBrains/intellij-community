// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The artifacts of the published modules and their dependencies.

use std::collections::hash_map::Entry;
use std::collections::{HashMap, HashSet};

use anyhow::{Context as _, Result, bail};

use crate::coordinates::Coordinates;
use crate::manifest::{Manifest, Module, Scope, Target};

/// The modules of Fleet that the public repository gets. Every other module must belong to IntelliJ.
const PUBLISHED_FLEET_MODULES: [&str; 18] = [
    "fleet.andel",
    "fleet.bifurcan",
    "fleet.fastutil",
    "fleet.ktor.network.tls",
    "fleet.lsp.protocol",
    "fleet.multiplatform.shims",
    "fleet.openmap",
    "fleet.reporting.api",
    "fleet.reporting.shared",
    "fleet.rpc",
    "fleet.rpc.server",
    "fleet.util.codepoints",
    "fleet.util.core",
    "fleet.util.datetime",
    "fleet.util.logging.api",
    "fleet.util.logging.slf4j",
    "fleet.util.multiplatform",
    "fleet.util.serialization",
];

/// The group of the modules that find the owner of a file of the monorepo. Nobody outside JetBrains can use them.
const CODE_OWNER_MODULES: &str = "intellij.codeowners";

/// The artifact of the library that reads the reports of the crash service of JetBrains.
const INTERNAL_LIBRARY: &str = "diogen-sdk";

#[derive(Debug)]
pub(crate) struct Artifact<'a> {
    pub(crate) coordinates: Coordinates,
    /// The modules whose files the artifact holds.
    pub(crate) modules: Vec<&'a Module>,
    pub(crate) community: bool,
    pub(crate) dependencies: Vec<ArtifactDependency>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct ArtifactDependency {
    pub(crate) coordinates: Coordinates,
    pub(crate) scope: Scope,
    /// Whether the dependency is an artifact of this build. Its POM states its own dependencies.
    pub(crate) is_module: bool,
}

#[derive(Debug)]
pub(crate) struct Publication<'a> {
    pub(crate) public: Vec<Artifact<'a>>,
    pub(crate) proprietary: Vec<Artifact<'a>>,
}

impl<'a> Publication<'a> {
    pub(crate) fn new(manifest: &'a Manifest, version: &'a str) -> Result<Self> {
        let mut graph = Graph {
            manifest,
            version,
            dependencies: HashMap::new(),
        };
        let mut published = HashSet::new();
        let mut public = graph.artifacts(&manifest.public, &mut published)?;
        for name in &manifest.squashed {
            public.push(graph.squashed(name)?);
        }
        let proprietary = graph.artifacts(&manifest.proprietary, &mut published)?;
        Ok(Self { public, proprietary })
    }
}

struct Graph<'a> {
    manifest: &'a Manifest,
    version: &'a str,
    /// The dependencies of each module that an artifact can depend on.
    dependencies: HashMap<&'a str, Vec<ArtifactDependency>>,
}

impl<'a> Graph<'a> {
    /// The artifact of each module of `names`, and of each module that they depend on and that is not in `published`.
    fn artifacts(&mut self, names: &'a [String], published: &mut HashSet<&'a str>) -> Result<Vec<Artifact<'a>>> {
        let mut artifacts = Vec::new();
        for name in names {
            if is_library_module(name, self.manifest.module(name)?) {
                bail!("{name} is a library module, so it has no artifact");
            }
            self.resolve(name).with_context(|| format!("cannot publish the module {name}"))?;
            for name in self.runtime_modules(name)? {
                let module = self.manifest.module(name)?;
                if is_library_module(name, module) || !published.insert(name) {
                    continue;
                }
                artifacts.push(Artifact {
                    coordinates: Coordinates::of_module(name, self.version)?,
                    modules: vec![module],
                    community: module.community,
                    dependencies: self.dependencies[name].clone(),
                });
            }
        }
        Ok(artifacts)
    }

    /// The artifact of `name` with the classes of each module that it depends on. The libraries stay dependencies.
    fn squashed(&mut self, name: &'a str) -> Result<Artifact<'a>> {
        self.resolve(name)
            .with_context(|| format!("cannot publish the squashed module {name}"))?;
        let names = self.runtime_modules(name)?;
        let mut dependencies = Vec::new();
        let mut modules = Vec::new();
        for name in names {
            let module = self.manifest.module(name)?;
            if !is_library_module(name, module) {
                let own = self.dependencies[name].iter().filter(|dependency| !dependency.is_module);
                dependencies.extend(own.cloned());
            }
            modules.push(module);
        }
        Ok(Artifact {
            coordinates: Coordinates::of_module(name, self.version)?.squashed(),
            modules,
            community: self.manifest.module(name)?.community,
            dependencies: merge(dependencies),
        })
    }

    /// The module and each module that it depends on at run time, each one before its dependencies.
    fn runtime_modules(&self, name: &'a str) -> Result<Vec<&'a str>> {
        let mut modules = Vec::new();
        let mut seen = HashSet::new();
        let mut rest = vec![name];
        while let Some(name) = rest.pop() {
            if !seen.insert(name) {
                continue;
            }
            modules.push(name);
            for dependency in self.manifest.module(name)?.dependencies.iter().rev() {
                if let Target::Module(name) = &dependency.target {
                    rest.push(name);
                }
            }
        }
        Ok(modules)
    }

    /// Finds the dependencies of the artifact of `name`. It fails when a module of the graph can have no artifact.
    fn resolve(&mut self, name: &'a str) -> Result<()> {
        if self.dependencies.contains_key(name) {
            return Ok(());
        }
        if !name.starts_with("intellij.") && !PUBLISHED_FLEET_MODULES.contains(&name) {
            bail!("{name} is no module of IntelliJ, and the list of the published Fleet modules does not hold it");
        }
        if self.manifest.scrambled.iter().any(|scrambled| scrambled == name) {
            bail!("the build scrambles {name}, and a Maven artifact would publish its classes");
        }
        if name
            .strip_prefix(CODE_OWNER_MODULES)
            .is_some_and(|rest| rest.is_empty() || rest.starts_with('.'))
        {
            bail!("{name} works only inside JetBrains");
        }
        let mut dependencies = Vec::new();
        for dependency in &self.manifest.module(name)?.dependencies {
            match &dependency.target {
                Target::Module(module) => {
                    self.resolve(module).with_context(|| format!("{name} depends on {module}"))?;
                    if is_library_module(module, self.manifest.module(module)?) {
                        dependencies.extend_from_slice(&self.dependencies[module.as_str()]);
                    } else {
                        dependencies.push(ArtifactDependency {
                            coordinates: Coordinates::of_module(module, self.version)?,
                            scope: dependency.scope,
                            is_module: true,
                        });
                    }
                }
                Target::Library(jars) => {
                    if jars.iter().any(|jar| jar.artifact == INTERNAL_LIBRARY) {
                        bail!("{name} depends on {INTERNAL_LIBRARY}, and the library works only inside JetBrains");
                    }
                    dependencies.extend(jars.iter().map(|jar| ArtifactDependency {
                        coordinates: jar.clone(),
                        scope: dependency.scope,
                        is_module: false,
                    }));
                }
                Target::LocalLibrary(label) => {
                    bail!("{name} depends on the library {label}, and no Maven repository has its jar");
                }
            }
        }
        self.dependencies.insert(name, merge(dependencies));
        Ok(())
    }
}

/// A library module makes a library a content module of an IDE. It has no classes, so its libraries take its place.
fn is_library_module(name: &str, module: &Module) -> bool {
    name.starts_with("intellij.libraries.") && !name.ends_with(".plugin") && !module.sources.has_classes()
}

/// Keeps the first dependency on each jar, with the widest scope. Libraries can bring two versions of one jar. The IDE then
/// loads the first one on the classpath, and Maven takes the last one in the POM.
fn merge(dependencies: Vec<ArtifactDependency>) -> Vec<ArtifactDependency> {
    let mut merged: Vec<ArtifactDependency> = Vec::with_capacity(dependencies.len());
    let mut indices = HashMap::new();
    for dependency in dependencies {
        let coordinates = &dependency.coordinates;
        let key = (
            coordinates.group.clone(),
            coordinates.artifact.clone(),
            coordinates.classifier.clone(),
        );
        match indices.entry(key) {
            Entry::Vacant(entry) => {
                entry.insert(merged.len());
                merged.push(dependency);
            }
            Entry::Occupied(entry) => {
                let first = &mut merged[*entry.get()];
                first.scope = first.scope.max(dependency.scope);
            }
        }
    }
    merged
}
