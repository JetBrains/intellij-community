# PolyContext

`PolyContext` answers "what coding environment am I in right now." It is a general-purpose platform
mechanism. Use it for each "is feature X relevant here" check in place of an ad-hoc cached provider,
not only for web framework detection. A call is cheap: the results are cached, and it needs only a
read lock (`RequiresReadLock`). Non-web example: `ruby/tests/.../gem/GemContextTest.kt` queries the
`"timecop-context"` kind (is the `timecop` Ruby gem present?).

For any given context **`kind`** (e.g. `"framework"`), at most one **`name`** is active at a
location, or `null` if none applies.

```kotlin
PolyContext.get("framework", psiElement) // "vue" | "angular" | "astro" | null
```

## Two location overloads

```kotlin
PolyContext.get(kind: PolyContextKind, location: PsiElement): PolyContextName?
PolyContext.get(kind: PolyContextKind, location: VirtualFile, project: Project): PolyContextName?
```

| Location | Cost | Capability |
|---|---|---|
| `PsiElement` | normal | can inspect the PSI tree (e.g. check imports) — use for most coding-assistance logic |
| `VirtualFile` + `Project` | cheap, indexing-safe | no PSI access; results may legitimately differ from the `PsiElement` answer for the same file once parsed |

**The `VirtualFile`+`Project` overload is what makes `PolyContext` usable during language
substitution** — i.e. *before* any PSI exists for the file, when the platform is still deciding
which `Language` to parse it as. Concrete chain in this repo:
`WebFrameworkHtmlLanguageSubstitutor.getLanguage(file: VirtualFile, project: Project)` (a
`LanguageSubstitutor`, `plugins/JavaScriptLanguage/web-platform/.../WebFrameworkHtmlLanguageSubstitutor.kt:15`)
→ `WebFramework.forContext(file, project)` → `PolySymbolFramework.inLocation(file, project)`
(`community/platform/polySymbols/shared/src/com/intellij/polySymbols/framework/PolySymbolFramework.kt:52-53`)
→ `PolyContext.get(KIND_FRAMEWORK, file, project)`. The result picks which HTML dialect
(Vue/Angular/plain) the file's `Language` is substituted to, entirely before a PSI tree is built.

Canonical PolySymbols use case: web framework detection. Only one of Vue/Angular/React/Astro can be
the active `framework` at a location, and each plugin's `PolySymbolQueryScopeContributor` gates its
registrations with `.inContext { it.framework == MyFramework.ID }`
(see [query-model.md](query-model.md)).

## `PolyContextProvider` — direct/dynamic detection

Register the provider at EP `com.intellij.polySymbols.context` with the `kind` attribute only, and
implement the `getContextName` methods. One provider can give each name of its kind. Results are
called very often — **cache them** (`CachedValuesManager`).

| Method | Location | Order |
|---|---|---|
| `getContextName(PsiFile)` | a parsed file | first, before `.jb-context` |
| `getContextName(Project, VirtualFile)` | a file before parsing | second, before `.jb-context` |
| `getContextNames(Project, VirtualFile)` | a directory: a proximity for each name, the lowest wins | after `.jb-context` and the file-name rules |
| `getForbiddenNames(VirtualFile, Project)` | the names that the directory and the file-name rules must not give to the file | |
| `getPossibleContextNames()` | none: each name that the provider can give | |

```kotlin
PolyContext.get("stimulus-context", psiElement) == "true"
```

The `name` attribute of the registration and the `isEnabled` methods are deprecated (IJPL-265358).
A registration with a name gives only that name, and its deprecated `isForbidden` forbids only that name.
Without a name, the platform calls `getForbiddenNames` and not `isForbidden`. A forbidden name does not
apply, and the next closest name applies. Forbid only the names of your provider, so the names of other
plugins stay. Without a name, `getContextName(Project, VirtualFile)` and `getForbiddenNames` also get a
file outside the local file system, such as a file in memory or in a JAR file. Such a file gets the names
of the project base directory. If a name of a directory must not apply to such a file, forbid it in
`getForbiddenNames`.

Use a provider for a name with a proximity that code calculates, or to forbid a name for a file. If a
check of one file gives the name, use a `psiFile { }` or `virtualFile { }` condition of a context rule.

Examples in this repo:
- `PyTemplateLanguageContextProvider` gives `html-template-language` each Python template language: by
  the file type, by the module settings for a folder, and forbids it for a file that is not a template.
- `AngularCliContextProvider` (`contrib/Angular/.../org/angular2/cli/`): its `getContextNames` gives
  `angular` with the depth of the Angular CLI source directory.

## Context rules — the declarative, faster alternative

Many providers redundantly re-check the same thing (is package X a dependency?). Context **rules**
are declarative and let the platform compute proximity once instead of running N ad-hoc providers.

### Via Web Types

Under a top-level `contexts-config` property in a Web Types JSON file (see
[web-types.md](web-types.md)):
`kind` → `name` → `enable-when`/`disable-when`. (Pre-2024.2 files use a deprecated layout where
`name` is top-level and `kind` a sibling property — don't use that shape for new files.)

`enable-when` rule kinds: `file-extensions`, `file-name-patterns`, `ide-libraries`,
`project-tool-executables`, `node-packages`, `ruby-gems`, `symfony-bundles`.
`disable-when` is more limited: `file-extensions`, `file-name-patterns` only.

**Proximity scoring** (lower = closer/stronger match; the winning `name` for a `kind` is whichever
rule has the lowest total):
- `file-extensions` / `file-name-patterns` → `0.0` (perfect match)
- `ide-libraries` / `ruby-gems` / `symfony-bundles` → `Double.MAX_VALUE` (project/module-level match)
- `node-packages` → computed from `package.json` location + dependency type: same directory as
  base `0.0`, `+1.0` per parent directory walked up, plus importance modifiers —
  `peerDependencies +0.1`, `bundledDependencies +0.2`, `dependencies +0.3`,
  `optionalDependencies +0.4`, `devDependencies +0.5`, indirect (`node_modules`) `+0.6`.
  A package in `bundledDependencies` is also in `dependencies`, so it gets `+0.3`.

The package managers of the next section compute the proximity of the package manager rule kinds.

A plugin does not bundle a new web-types file for a context rule. Use a
`StaticPolyContextRulesProvider` of the next section. Web Types shipping a context rule are registered at EP `com.intellij.polySymbols.webTypes`
(currently Node Package Manager only, requires the JS plugin) with two naming strategies: set the
`name` property of the file to the real npm package if the rule should trigger on that package's
presence, or use an arbitrary name + `enableByDefault="true"` if it should always apply.

### Via code — `PolyContextRulesProvider`

Implement a `PolyContextRulesProvider` and register it at EP
`com.intellij.polySymbols.contextRulesProvider`. Its `getContextRules(project, directory)` gives a list of
`PolyContextRules`. **Rule output must be stable** — a change triggers project rescanning and cache
invalidation.

For static rules, extend `StaticPolyContextRulesProvider`. It replaces the `contexts-config` and
`framework-config` of a bundled Web Types file. It builds the rules one time, and all projects share
them:

```kotlin
internal class VueContextRulesProvider : StaticPolyContextRulesProvider({
  contextKind(KIND_FRAMEWORK) {
    contextName("vue") {
      enabledWhen {
        pkgManagerDependencies("node-packages", listOf("vue"))
        fileExtensions(listOf("vue"))
      }
    }
  }
})
```

If the rules depend on the project or on the folder, implement `PolyContextRulesProvider`, build the
rules with `contextRules { }`. PolyContext caches the result for each folder until a dependency changes.

Two conditions check one file with code, and `this.file` is the file:

```kotlin
enabledWhen {
  psiFile { file is HtmlCompatibleFile && hasStimulusImportCached(file) } // PsiFile
  virtualFile { file.isVueFile }                                          // VirtualFile, also `project`
}
```

They have the order of the `getContextName` methods: before `.jb-context` and before the other rules.
Use `fileExtensions` or `fileNamePatterns` if `.jb-context` must win. Each query evaluates them, so
**cache a scan of the file** (`CachedValuesManager`). A `disableWhen` rule of the same name wins over
them. Examples: `StimulusContextRulesProvider`, `VueFileContextRulesProvider`.

A file in memory can have no folder, for example in the default project. `directory` is then `null`, and
only the conditions on the file have an effect: `fileExtensions`, `fileNamePatterns`, `psiFile` and `virtualFile`.

Keep the order of the context names of a kind: the first name wins a proximity tie.

## Package versions

Do not use a context rule only to test the version of a package. Ask for the version:

```kotlin
val ANGULAR_CORE = NODE_PACKAGES.pkg("@angular/core")
PolyContext.getPackageVersion(ANGULAR_CORE, psiElement)?.isAtLeast(17) // NodePackageVersion?
PolyContext.getPackageVersion(ANGULAR_CORE, virtualFile, project)    // indexing-safe overload
```

Register each package that you query. A query of a package that is not registered logs an error
and gives `null`.

- Static: `<polySymbols.contextPackage packageManager="node-packages" name="@angular/core"/>`.
- Dynamic and project-level: `PolyContextPackage.register(project, pkg, parentDisposable)`.

Set `rescanOnChange="true"` when the package selects the language of a file, as `@angular/core`
and `vue` do. A change of the version, or of the presence of the package, then rescans the project.
Put such a registration in a module that the split-mode frontend also loads.
`PolyContextCustomDataSynchronizer` sends the version of each registered package of an open file
to the frontend.

Each package manager defines its own version type, because a gem version is not SemVer:

| Manager id | Version | Plugin module |
|---|---|---|
| `NODE_PACKAGES` (`node-packages`) | `NodePackageVersion` | `intellij.javascript.web.common` |
| `RUBY_GEMS` (`ruby-gems`) | `GemPackageVersion` | `intellij.ruby.backend` |
| `SYMFONY_BUNDLES` (`symfony-bundles`) | `SymfonyBundleVersion` | `intellij.symfony` |
| `PYTHON_PACKAGES` (`python-packages`) | `PyDeclaredPackageVersion` | `intellij.python.templateLanguages` |

A version has `rawVersion`, `isInstalled` and `isDirectDependency`. If a node package is declared
but not installed, `rawVersion` is the declared range, and `NodePackageVersion.semVer` is its lower
bound. `isDirectDependency` is `false` for a package that the project does not declare, such as a
hoisted node package that only `node_modules` holds. Check it when a transitive package must not
turn a feature on.

To add a package manager, implement `PolyContextPackageManager` and register it at EP
`com.intellij.polySymbols.packageManager`. `findPackages()` gives the proximity and the version of
each found package. Return `modificationTrackers` also for an empty result. Keep the tracker count
minimal, because the trackers feed **every** `PolyContext.get()` call.

## `.jb-context` — user override file

Since 2024.1.2, users can force context values with a JSON file. The name of the file is
`.jb-context` (`PolyContext.POLY_CONTEXT_FILE`) since 2027.1. The legacy name `.ws-context` still
works. In a folder with both files, `.jb-context` wins. The file has these entries:
- `<context kind>` → `<context name>` — direct top-level assignment (implicitly applies to `/**`).
- `<GLOB path>` → nested context-details object — GLOB supports only `*` in the final segment;
  `**` matches nested directories.

When multiple patterns match a file, resolution priority is: (1) most path segments excluding `**`,
(2) prefer patterns with an actual file-name match (not ending in `**`/`/`), (3) first-defined wins.

A `<manager id>:<package name>` key overrides a package version, for example
`"node-packages:@angular/core": "19.2.0"`. The version is installed. The value `"none"` hides the
package.

The JSON plugin completes and validates the file. The module `intellij.json.polySymbols` builds the
schema from `PolyContextFileVocabulary`: the names of the context rules, the possible names of the
context providers, the ids of the registered frameworks and the registered packages. The file has a
warning for each other name. If a `PolyContextProvider` gives a name, override its
`getPossibleContextNames()`. If only a context file selects a name, declare it in the context rules
without a condition:

```kotlin
internal class Angular2ContextFileRulesProvider : StaticPolyContextRulesProvider({
  contextKind("angular-service-support") {
    contextName("true") {}
    contextName("false") {}
  }
})
```

## `PolyContextSourceProximityProvider`

For a language with a global-library concept, register at EP
`com.intellij.polySymbols.contextSourceProximityProvider` and implement `calculateProximity()` for
the `IdeLibrary` or `ProjectToolExecutable` source kind. For a package manager, implement
`PolyContextPackageManager` instead. `SourceKind.PackageManagerDependency` is deprecated.

## Related

- [PolySymbols](../SKILL.md) is the biggest consumer of PolyContext.
- Official docs: [Poly Symbols Context](https://plugins.jetbrains.com/docs/intellij/polysymbols-context.html)
