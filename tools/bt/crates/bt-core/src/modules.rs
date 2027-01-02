//! The `--module` selector: a JPS module name, resolved to the test target that runs the module ([`TEST_RULE_KINDS`]).
//!
//! Three sources answer it:
//!
//! - `.idea/modules.xml` at the checkout root gives the directory of the module's `.iml`.
//! - `accio modules --paths <dir>` gives the JPS modules of that directory and the targets of its `BUILD.bazel`, and
//!   [`module_test_target`] picks the test target that runs the module. The text of the `BUILD.bazel` gives the value
//!   of [`JUNIT5_FILTERS`] or [`CLASS_LIST_ENV`], and the source of the class of `--filter` gives its JUnit tags.
//! - The migrated list gives the modules whose tests run under Bazel. It is the list that `tests.cmd` reads, and
//!   [`MigratedList`] reads it with the rules of `BazelMigratedTestModules.kt`.
//!
//! A module of the migrated list resolves, and so does a module inside an area. Every other module is refused with
//! the `tests.cmd` command that runs it. When no target runs the module and the `BUILD.bazel` declares exactly one
//! main test target, the refusal also names the label of that target and the bt command that runs it. A class
//! selector applies the same two rules to the module of its class.

use refusal::Refusal;
use serde_json::json;

use crate::accio::{BazelTarget, ModuleEntry, SymbolHit, parse_modules};
use crate::areas::Areas;
use crate::details::WithDetails;
use crate::exit::{USAGE, fail_infra};
use crate::junit_tags::{JUNIT5_FILTERS, Junit5Filters, declared_tags};
use crate::lanes::CLASS_LIST_ENV;
use crate::regex;
use crate::rule_calls::rule_calls;
use crate::runtime::{Runtime, read_text, repo_file};
use crate::selector::{Resolution, ResolutionInputs, suggest_names};

/// The rule kinds of a test target that runs one JPS module: `jps_test`, and the `starter_test` macro of
/// `//build:starter_test.bzl`, which wraps `jps_test` for an IDE Starter test.
///
/// accio reads the kind from the text of a `BUILD.bazel`, never from `bazel query`, so a macro is known by its own
/// name.
pub const TEST_RULE_KINDS: &[&str] = &["jps_test", "starter_test"];

/// The module list of the checkout, relative to the checkout root.
pub const MODULES_FILE: &str = ".idea/modules.xml";

/// The refusal code for a module that the module list does not name.
pub const MODULE_UNKNOWN: &str = "module_unknown";

/// The refusal code for a module without a `jps_test` target of its own.
pub const MODULE_WITHOUT_TEST_TARGET: &str = "module_without_test_target";

/// The refusal code for a module whose tests do not run under Bazel yet.
pub const MODULE_NOT_MIGRATED: &str = "module_not_migrated";

/// The two checkout layouts. They differ in the path of the migrated list, the repository of a community label and
/// the path of `bt.cmd`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Layout {
    /// The ultimate root, with the community repository in `community/`.
    Ultimate,
    /// A community checkout, which is its own root.
    Community,
}

impl Layout {
    /// The ultimate root holds `community/MODULE.bazel`. A community checkout has no `community/` directory.
    pub(crate) fn detect(runtime: &dyn Runtime) -> Self {
        if runtime.exists(&repo_file(runtime, "community/MODULE.bazel")) {
            Self::Ultimate
        } else {
            Self::Community
        }
    }

    const fn migrated_list_file(self) -> &'static str {
        match self {
            Self::Ultimate => "community/build/bazel-migrated-test-modules.txt",
            Self::Community => "build/bazel-migrated-test-modules.txt",
        }
    }

    pub(crate) const fn wrapper(self) -> &'static str {
        match self {
            Self::Ultimate => "./community/tools/bt.cmd",
            Self::Community => "./tools/bt.cmd",
        }
    }

    /// The label of a target in a repo-relative directory.
    pub(crate) fn label(self, dir: &str, name: &str) -> String {
        let (repository, package) = self.package(dir);
        format!("{repository}//{package}:{name}")
    }

    /// The recursive target pattern of a repo-relative directory: every target under it.
    pub(crate) fn pattern(self, dir: &str) -> String {
        match self.package(dir) {
            (repository, "") => format!("{repository}//..."),
            (repository, package) => format!("{repository}//{package}/..."),
        }
    }

    /// The `@community` spelling of a label or a pattern of the root repository, when it names a package under
    /// `community/` of the ultimate root: `//community/tools/vm/...` is `@community//tools/vm/...`, and
    /// `//community:name` is `@community//:name`. `None` for every other value.
    pub(crate) fn community_label(self, raw: &str) -> Option<String> {
        let rest = match self {
            Self::Ultimate => raw.strip_prefix("//community")?,
            Self::Community => return None,
        };
        if rest.is_empty() {
            return Some("@community//:community".to_owned());
        }
        let rest = rest.strip_prefix('/').or_else(|| rest.starts_with(':').then_some(rest))?;
        Some(format!("@community//{rest}"))
    }

    /// The repository and the package of a repo-relative directory. In the ultimate root, a directory under
    /// `community/` belongs to the `@community` repository.
    fn package(self, dir: &str) -> (&'static str, &str) {
        let community = match self {
            Self::Ultimate if dir == "community" => Some(""),
            Self::Ultimate => dir.strip_prefix("community/"),
            Self::Community => None,
        };
        match community {
            Some(rest) => ("@community", rest),
            None => ("", dir),
        }
    }
}

/// The repo-relative directory of a package. The repository is `""` for the root repository, or `community`, which is
/// `community/` of an ultimate root. `None` for another repository, or for `community` in a community checkout.
pub fn package_dir(runtime: &dyn Runtime, repository: &str, package: &str) -> Option<String> {
    match (repository, Layout::detect(runtime)) {
        ("", _) => Some(package.to_owned()),
        ("community", Layout::Ultimate) if package.is_empty() => Some("community".to_owned()),
        ("community", Layout::Ultimate) => Some(format!("community/{package}")),
        _ => None,
    }
}

/// The path of `bt.cmd` from the checkout root, as a caller types it in a command.
pub fn bt_wrapper(runtime: &dyn Runtime) -> &'static str {
    Layout::detect(runtime).wrapper()
}

/// The patterns of the migrated list. A pattern is a module name, or a module name prefix with one trailing `*`.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct MigratedList {
    patterns: Vec<String>,
}

impl MigratedList {
    /// Reads the text of the list. A blank line and a line that starts with `#` are skipped. A line that is not a
    /// pattern and a duplicate pattern are refused, and the refusal names `file:line`.
    pub fn parse(text: &str, file: &str) -> Result<Self, Refusal> {
        let mut patterns: Vec<String> = Vec::new();
        for (index, line) in text.lines().enumerate() {
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let number = index + 1;
            if !regex!(r"^[A-Za-z0-9._-]+\*?$").is_match(line) {
                return Err(fail_infra(format!(
                    "{file}:{number}: '{line}' is not a module name or a module name prefix with '*' at the end"
                )));
            }
            if patterns.iter().any(|pattern| pattern == line) {
                return Err(fail_infra(format!("{file}:{number}: duplicate pattern '{line}'")));
            }
            patterns.push(line.to_owned());
        }
        Ok(Self { patterns })
    }

    /// Whether a pattern of the list matches the module.
    pub fn contains(&self, module: &str) -> bool {
        self.patterns.iter().any(|pattern| match pattern.strip_suffix('*') {
            Some(prefix) => module.starts_with(prefix),
            None => pattern == module,
        })
    }
}

/// Every module of the module list, as `(directory, module name)`. The directory is repo-relative, and it is empty
/// for a module at the checkout root.
fn listed_modules(modules_xml: &str) -> impl Iterator<Item = (&str, &str)> {
    regex!(r#"\bfilepath="\$PROJECT_DIR\$/([^"]+)\.iml""#)
        .captures_iter(modules_xml)
        .filter_map(|found| {
            let path = found.get(1)?.as_str();
            Some(path.rsplit_once('/').unwrap_or(("", path)))
        })
}

/// A repo-relative file of a repo-relative directory.
fn file_in(dir: &str, file: &str) -> String {
    if dir.is_empty() { file.to_owned() } else { format!("{dir}/{file}") }
}

/// A module root of `accio modules`, with the text of its `BUILD.bazel` when a test target pins a filter
/// ([`BazelTarget::pins_filter`]). accio answers only the keys of `env`, and only the text gives the value.
pub struct ModuleRoot<'e> {
    pub entry: &'e ModuleEntry,
    build_text: Option<String>,
}

impl<'e> ModuleRoot<'e> {
    /// Reads the `BUILD.bazel` of the root only when one of its test targets pins a filter.
    pub fn read(runtime: &dyn Runtime, entry: &'e ModuleEntry) -> Result<Self, Refusal> {
        let build_text = if test_targets(entry).any(BazelTarget::pins_filter) {
            Some(read_text(runtime, &file_in(&entry.root, "BUILD.bazel"))?)
        } else {
            None
        };
        Ok(Self { entry, build_text })
    }

    /// What a test target of the root runs of its test library.
    fn scope_of(&self, target: &BazelTarget) -> Scope {
        if !target.pins_filter() {
            return Scope::Whole(Junit5Filters::default());
        }
        let call = self
            .build_text
            .as_deref()
            .and_then(|text| rule_calls(text).find(|call| call.name().is_some() && call.name() == target.name.as_deref()));
        let value = |variable| call.as_ref().and_then(|call| call.env_value(variable));
        if let Some(classes) = value(CLASS_LIST_ENV) {
            return Scope::Subset(Junit5Filters::of_class_list(&classes));
        }
        match value(JUNIT5_FILTERS).map(|value| Junit5Filters::parse(&value)) {
            Some(filters) if !filters.narrows() => Scope::Whole(filters),
            Some(filters) => Scope::Subset(filters),
            None => Scope::Subset(Junit5Filters::default()),
        }
    }
}

/// What a test target runs of its test library.
enum Scope {
    /// Every class, less the classes of the `exclude-` options: no pinned filter, or only `exclude-` options.
    Whole(Junit5Filters),
    /// A named subset: another option, a class list, or a value that bt cannot read from the text of the call.
    Subset(Junit5Filters),
}

impl Scope {
    const fn filters(&self) -> &Junit5Filters {
        match self {
            Self::Whole(filters) | Self::Subset(filters) => filters,
        }
    }
}

/// The JUnit tags of the class that a resolution runs, read only when a test target of its module names a tag. A
/// module run without a class has no tags.
pub type ClassTags<'c> = &'c dyn Fn() -> Result<Vec<String>, Refusal>;

/// The [`ClassTags`] of a run without a class.
pub const fn no_class_tags() -> Result<Vec<String>, Refusal> {
    Ok(Vec::new())
}

/// The rule call that runs the class of a class selector.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TestRule {
    /// One of [`TEST_RULE_KINDS`].
    pub kind: String,
    pub name: String,
    /// The repo-relative `BUILD.bazel` that holds the call.
    pub build_file: String,
}

impl TestRule {
    pub(crate) fn of(entry: &ModuleEntry, target: &BazelTarget) -> Self {
        Self {
            kind: target.kind.clone(),
            name: target.name.clone().unwrap_or_default(),
            build_file: file_in(&entry.root, "BUILD.bazel"),
        }
    }

    /// The literal `tags` of the call. accio does not answer them, so this reads the `BUILD.bazel`.
    pub fn tags(&self, runtime: &dyn Runtime) -> Result<Vec<String>, Refusal> {
        let text = read_text(runtime, &self.build_file)?;
        Ok(rule_calls(&text)
            .find(|call| call.name() == Some(self.name.as_str()))
            .map_or_else(Vec::new, |call| call.strings("tags")))
    }
}

/// The test target of a module root that runs the tests of `module`, or `None` when no target runs them.
///
/// A target of [`TEST_RULE_KINDS`] runs the module when its `runtime_deps` name a rule of the root whose `module_name`
/// is the module, or the `<rule>_test_lib` of such a rule. accio takes the module of a rule from its `module_name`, or
/// from the `build <module>` section that the BUILD generator writes. One directory can hold several modules, and its
/// `BUILD.bazel` then declares a target for each of them, or none.
///
/// A target whose [`JUNIT5_FILTERS`] holds only `exclude-` options runs the whole test library less those classes. It is
/// the main target of the module, as a target without the variable is. A target with another option or with
/// [`CLASS_LIST_ENV`] runs a named subset of its test library. `class` is the FQN of the class of the run, if any. The
/// choice, in this order:
///
/// 1. A subset target whose `include-classname` or class list matches the class. The class runs only there.
/// 2. A subset target whose `include-tag` names a tag of the class ([`ClassTags`]). The class runs only there.
/// 3. The main target.
/// 4. A subset target, because for some modules it is the only target.
///
/// Two targets that are left are refused with exit 6. A main target that excludes the class by a tag or by an
/// `exclude-classname` is refused with exit 6 too, because the run of the class there finds no test.
pub fn module_test_target<'e>(
    root: &ModuleRoot<'e>,
    module: &str,
    class: Option<&str>,
    class_tags: ClassTags<'_>,
) -> Result<Option<&'e BazelTarget>, Refusal> {
    let entry = root.entry;
    let targets = entry.targets();
    let named = |name: &str| targets.iter().find(|target| target.name.as_deref() == Some(name));
    let of_module = |target: &BazelTarget| target.module_name.as_deref() == Some(module);
    let runs_module = |target: &BazelTarget| {
        target
            .deps_of("runtime_deps")
            .filter(|dependency| dependency.root == entry.root)
            .any(|dependency| {
                named(&dependency.name).is_some_and(of_module)
                    || dependency.name.strip_suffix("_test_lib").and_then(named).is_some_and(of_module)
            })
    };
    let running: Vec<(&'e BazelTarget, Scope)> = test_targets(entry)
        .filter(|target| runs_module(target))
        .map(|target| (target, root.scope_of(target)))
        .collect();
    let names_a_tag = running.iter().any(|(_, scope)| {
        scope
            .filters()
            .included_tags()
            .chain(scope.filters().excluded_tags())
            .next()
            .is_some()
    });
    let tags = if names_a_tag { class_tags()? } else { Vec::new() };
    let has_tag = |tag: &str| tags.iter().any(|known| known == tag);
    let includes_class = |filters: &Junit5Filters| class.is_some_and(|fqn| filters.includes_class(fqn));
    let named: Vec<&(&BazelTarget, Scope)> = running
        .iter()
        .filter(|(_, scope)| matches!(scope, Scope::Subset(filters) if includes_class(filters)))
        .collect();
    let tagged: Vec<&(&BazelTarget, Scope)> = running
        .iter()
        .filter(|(_, scope)| matches!(scope, Scope::Subset(filters) if filters.included_tags().any(has_tag)))
        .collect();
    let main: Vec<&(&BazelTarget, Scope)> = running.iter().filter(|(_, scope)| matches!(scope, Scope::Whole(_))).collect();
    let chosen = if !named.is_empty() {
        named
    } else if !tagged.is_empty() {
        tagged
    } else if !main.is_empty() {
        main
    } else {
        running.iter().collect()
    };
    let build_file = file_in(&entry.root, "BUILD.bazel");
    match chosen.as_slice() {
        [] => Ok(None),
        [(only, scope)] => {
            if let Scope::Whole(filters) = scope
                && let Some(tag) = filters.excluded_tags().find(|tag| has_tag(tag))
            {
                return Err(fail_infra(format!(
                    "the class carries the JUnit tag {tag}, and the test target {} of module {module} in {build_file} \
                     excludes it with exclude-tag={tag}. No test target of the module includes it. Add a jps_test with \
                     include-tag={tag} in {JUNIT5_FILTERS}",
                    only.name.as_deref().unwrap_or_default()
                )));
            }
            if let Scope::Whole(filters) = scope
                && let Some(fqn) = class
                && let Some(pattern) = filters.excluding_class_pattern(fqn)
            {
                return Err(fail_infra(format!(
                    "the test target {} of module {module} in {build_file} excludes the class {fqn} with \
                     exclude-classname={pattern}. No test target of the module includes it. Add a jps_test with \
                     include-classname={fqn} in {JUNIT5_FILTERS}",
                    only.name.as_deref().unwrap_or_default()
                )));
            }
            Ok(Some(only))
        }
        _ => Err(fail_infra(format!(
            "Expected one test target of module {module} in {build_file}, found {}: {}",
            chosen.len(),
            chosen
                .iter()
                .filter_map(|(target, _)| target.name.as_deref())
                .collect::<Vec<_>>()
                .join(", ")
        ))),
    }
}

/// The named targets of [`TEST_RULE_KINDS`] of a module root.
fn test_targets(entry: &ModuleEntry) -> impl Iterator<Item = &BazelTarget> {
    entry
        .targets()
        .iter()
        .filter(|target| target.name.is_some() && TEST_RULE_KINDS.contains(&target.kind.as_str()))
}

/// The only main test target of a module root ([`module_test_target`]), or `None` when the root has none or several.
fn only_main_test_target<'e>(root: &ModuleRoot<'e>) -> Option<&'e str> {
    let mut main = test_targets(root.entry).filter(|target| matches!(root.scope_of(target), Scope::Whole(_)));
    match (main.next(), main.next()) {
        (Some(only), None) => only.name.as_deref(),
        _ => None,
    }
}

/// Refuses a module whose tests do not run under Bazel: no area owns its directory, and the migrated list does not
/// name it. The refusal gives the `tests.cmd` command and the label of the target. `test` is the `--test` value of
/// that command, the FQN of a class or `<FQN>`.
///
/// The migrated list is read only for a module that no area owns.
pub(crate) fn check_migrated(
    runtime: &dyn Runtime,
    areas: &Areas,
    module: &str,
    dir: &str,
    label: &str,
    test: &str,
) -> Result<(), Refusal> {
    if areas.iter().any(|area| area.owns(dir)) {
        return Ok(());
    }
    let layout = Layout::detect(runtime);
    let list_file = layout.migrated_list_file();
    let list = MigratedList::parse(&read_text(runtime, list_file)?, list_file)?;
    if list.contains(module) {
        return Ok(());
    }
    Err(Refusal::new(
        MODULE_NOT_MIGRATED,
        USAGE,
        format!(
            "the tests of module {module} do not run under Bazel yet ({list_file}). Run: ./tests.cmd --module {module} \
             --test {test}. The label {label} still runs on its own: {} {label} --filter {test}",
            layout.wrapper()
        ),
    )
    .with_details(json!({ "module": module, "label": label, "migratedList": list_file })))
}

/// Resolves a JPS module to its test label. `class` is the FQN of the class of `--filter`, which picks a target that
/// includes a tag of the class ([`module_test_target`]).
///
/// The module list, one `accio modules` call and, for a module that no area owns, the migrated list are read. The
/// `BUILD.bazel` is read when a test target pins [`JUNIT5_FILTERS`]. The class is looked up only when a test target
/// names a tag.
pub fn resolve_module(
    runtime: &dyn Runtime,
    inputs: &ResolutionInputs<'_>,
    module: &str,
    class: Option<&str>,
) -> Result<Resolution, Refusal> {
    let areas = inputs.areas();
    let modules_xml = read_text(runtime, MODULES_FILE)?;
    let Some(dir) = listed_modules(&modules_xml).find_map(|(dir, name)| (name == module).then_some(dir)) else {
        let suggestions = suggest_names(module, listed_modules(&modules_xml).map(|(_, name)| name), 3);
        let hint: String = suggestions.iter().map(|name| format!("\n  did you mean  {name}")).collect();
        return Err(Refusal::new(
            MODULE_UNKNOWN,
            USAGE,
            format!("module {module} is not in {MODULES_FILE}{hint}"),
        ));
    };

    let build_file = file_in(dir, "BUILD.bazel");
    let without_target = |reason: String, hint: &str| {
        Refusal::new(
            MODULE_WITHOUT_TEST_TARGET,
            USAGE,
            format!("module {module} has no test target: {reason}. Run: ./tests.cmd --module {module} --test <FQN>{hint}"),
        )
    };
    let answer = parse_modules(&runtime.accio(&["modules", "--paths", if dir.is_empty() { "." } else { dir }])?)?;
    let Some(entry) = answer.modules.iter().find(|entry| entry.root == dir && entry.bazel.is_some()) else {
        return Err(without_target(format!("{build_file} does not exist"), ""));
    };
    let layout = Layout::detect(runtime);
    let root = ModuleRoot::read(runtime, entry)?;
    let class_tags = || class.map_or_else(no_class_tags, |fqn| class_tags_by_fqn(runtime, inputs, fqn));
    let Some(target) = module_test_target(&root, module, class, &class_tags)? else {
        let reason = format!("{build_file} declares no jps_test that runs the module");
        let Some(only) = only_main_test_target(&root) else {
            return Err(without_target(reason, ""));
        };
        let label = layout.label(dir, only);
        let hint = format!(
            ". The only jps_test of {build_file} is {label}: {} {label} --filter <FQN>",
            layout.wrapper()
        );
        return Err(without_target(reason, &hint).with_details(json!({ "module": module, "label": label })));
    };

    let label = layout.label(dir, target.name.as_deref().unwrap_or_default());
    check_migrated(runtime, areas, module, dir, &label, "<FQN>")?;
    Ok(Resolution {
        labels: vec![label],
        multi_target: false,
        ..Resolution::default()
    })
}

/// The JUnit tags of the class of an FQN in the binary form: the tags of its declaration, which one `accio symbol` call
/// finds. A class that accio does not find has no tags.
fn class_tags_by_fqn(runtime: &dyn Runtime, inputs: &ResolutionInputs<'_>, fqn: &str) -> Result<Vec<String>, Refusal> {
    let tail = fqn.rsplit('.').next().unwrap_or(fqn);
    let simple_name = tail.rsplit('$').next().unwrap_or(tail);
    let symbols = inputs.symbols(simple_name)?;
    match symbols.hits.iter().find(|hit| hit.is_jvm() && hit.fqn.as_deref() == Some(fqn)) {
        Some(hit) => class_tags(runtime, hit),
        None => Ok(Vec::new()),
    }
}

/// The JUnit tags of the class of a `symbol` hit, from the text of its file ([`declared_tags`]).
pub(crate) fn class_tags(runtime: &dyn Runtime, hit: &SymbolHit) -> Result<Vec<String>, Refusal> {
    Ok(declared_tags(&read_text(runtime, &hit.file)?, hit.line))
}

#[cfg(test)]
mod tests;
