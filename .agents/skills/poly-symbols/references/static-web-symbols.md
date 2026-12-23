# Static web symbols

Part of [poly-symbols](../SKILL.md). Static web symbols replace the web-types files that a plugin
bundles. A plugin defines its fixed vocabulary in Kotlin with the `staticWebSymbols` DSL. The API
is in the package `com.intellij.polySymbols.web.staticSymbols` of the module
`intellij.platform.polySymbols.web`. It is `@ApiStatus.Experimental`.

## When to use static web symbols

Use them for each new vocabulary that a plugin bundles. Do not register a new file at the EP
`com.intellij.polySymbols.webTypes`. WEB-81057 tracks the removal of the bundled files.

- `WebTypesDefinitionsEP` parses each bundled web-types file in each project. A static web symbol
  is built once for the application, on the first query, and all projects share it.
- A web-types file of a library in `node_modules` stays a web-types file. Static web symbols are
  only for the symbols that the plugin itself defines.
- A symbol that comes from the project source still needs its own `PolySymbolScope`. See
  [query-model.md](query-model.md).

## The parts

| Part of a web-types file | Replacement |
|---|---|
| `name`, `framework`, `default-icon` | a `StaticWebSymbolLibrary` constant |
| the `description` texts | the keys of a `*.properties` bundle of the library, always in the Markdown syntax |
| `contributions` | `staticWebSymbols { library(LIB) { KIND { symbol(...) } } }` |
| the activation of the file by an npm package | a `PolySymbolQueryScopeContributor` with `inContext { ... }` |
| one file per version of a library | one scope per version range, selected by `PolyContext.getPackageVersion` |
| `contexts-config`, `framework-config` | a `StaticPolyContextRulesProvider`. See [poly-context.md](poly-context.md) |
| `items` of a pattern | `items(KIND)` or `items(reference)` in a `group { }`. See [Patterns](#patterns) |
| `required: true`, `default`, `since`, `deprecated` | `required()`, `defaultValue(value)`, `since(version)`, `deprecated()` |
| `description-sections` | `descriptionSection(titleKey, contentsKey)` |
| `ij-no-doc` | `noDocumentation()` |
| a custom property | `property(PROPERTY, value)`, wrapped in a builder extension |

## Example

```kotlin
internal val MY_LIBRARY: StaticWebSymbolLibrary = StaticWebSymbolLibrary(
  name = "my-library",                 // the documentation shows "my-library@<installed version>"
  bundle = MySymbolsDocBundle.bundle,  // an AbstractBundle, such as a DynamicBundle
  framework = MY_FRAMEWORK_ID,         // optional: the symbols match only this framework, or no framework
  icon = MyIcons.Logo,
  versionPackage = MY_PACKAGE,         // optional: a PolyContextPackage
  typeSupport = { MyTypeSupport.getInstance().typeSupport }, // optional: resolves type(...) and langType
)

internal fun buildMySymbols(version: MyVersion): List<StaticWebSymbol> = staticWebSymbols {
  library(MY_LIBRARY) {
    HTML_ATTRIBUTES {
      symbol("my-attribute") {
        description("my.attribute")    // a key of the bundle of the library
        docUrl("https://example.com/my-attribute")
        attributeValue(kind = Kind.PLAIN, type = Type.STRING, required = true)
        if (version >= MyVersion.V_2_0) deprecated()
        HTML_ATTRIBUTE_VALUES {        // the nested symbols, as nested contributions of a web-types file
          symbol("on")
          symbol("off")
        }
      }
    }
  }
}

internal class MySymbolsQueryScopeContributor : PolySymbolQueryScopeContributor {
  override fun registerProviders(registrar: PolySymbolQueryScopeProviderRegistrar) {
    registrar.forAnywhere()
      .inContext { it.framework == MY_FRAMEWORK_ID }
      .contributeScopeProvider { _, _ -> MY_SCOPES }
  }
}

private val MY_SCOPES: List<PolySymbolScope> = listOf(polySymbolScope {
  provides(HTML_ATTRIBUTES)            // each kind that a library adds directly
  requiresResolve(false)
  initialize { addAll(buildMySymbols(MyVersion.V_2_0)) }
})
```

A symbol with only a name needs no DSL. Use `addSymbol(kind, name)` in `initialize`, as
`NextJsRootDirectoriesScopeContributor` does.

## The builder

`StaticWebSymbolBuilder` has one function for each property of the web-types format:

- `description(key)`, `descriptionSection(titleKey, contentsKey)`, `docUrl(url)`, `priority(value)`.
- `virtual()`, `extension()`, `required()`, `hideFromCompletion()`, `docHidePattern()`.
- `deprecated()`, and `since(version)`: the version that added the symbol. A deprecated symbol ignores
  `since`, as a web-types file does.
- `defaultValue(value)`: the default value in the documentation.
- `noDocumentation()`: the `ij-no-doc` property.
- `ignoreReferences()`: the `ij-no-psi-refs` property.
- `attributeValue(kind, type, required, langType)`: the `langType` is a JS type name. The type
  support of the library resolves it.
- `type(name, module)`: the JS type of the symbol. The type support of the library resolves it.
- `textAttributesKey(key)`, `exclusiveFor(kind)`.
- `pattern { ... }` or `regexPattern(regex)`. See [patterns.md](patterns.md).
- `property(property, value)`: a custom property of a framework.

Wrap each custom property in an extension with the name of the property. Then the definitions stay
easy to read:

```kotlin
internal fun StaticWebSymbolBuilder.noHostBinding() {
  property(Angular2HostBindingProperty, false)
}
```

## Patterns

The pattern DSL is in [patterns.md](patterns.md). These rules map a web-types pattern to it:

- A pattern with only `items` maps to `group { items(KIND); symbolReference("<symbol name>") }`.
- `#item` in a template maps to `symbolReference()`.
- `{"template": [...], "required": false}` maps to `optional { ... }`.
- **`oneOf` inside a `group` adds alternatives to that group.** For an inline `or` in a template,
  write `group { oneOf { branch { ... }; branch { ... } } }`. Without the inner `group`, the
  branches replace the sequence of the outer group.
- **A web-types `repeat` is unique by default, and `optionalRepeating` is not.** Call `unique(true)`
  in `optionalRepeating { ... }`, unless the web-types pattern has `"unique": false`.
- A symbol with `required: false` gets the `OPTIONAL` modifier in a web-types file, and a pattern reads it.
  The static API has no equivalent yet.

Use a plain `if` with the version to add a symbol or a property of some versions only. Use a plain
Kotlin function to repeat a symbol shape, such as `hammerJsEvent(name, suffixes)` in Angular.

## A symbol with its own structure

The DSL builds `StaticWebSymbol`, which is also a `PolySymbolScope` of its nested symbols. For a
symbol with its own interface, extend `StaticWebSymbolBase(library, descriptionKey, docUrl)`. The
base gives the icon, the framework filter, the documentation and a hard pointer. The Angular blocks
in `Angular2StaticBlockSymbols.kt` are the example.

## Versions

Put all symbols of one version range in one scope. The query gives a lower completion proximity to
each next scope. Keep one scope per version range for the application lifetime, and select it from
the package version at the location. `Angular2StaticSymbolScopes` in
`Angular2StaticSymbolsQueryScopeContributor.kt` is the example.

## Equivalence check

Before you remove a web-types file, record a golden dump of the symbols that a query gives. Then
remove the file, add the Kotlin symbols, and check that the dump does not change. Dump the name,
the kind, the modifiers, the properties, the nested symbols and the documentation.

`printSymbolTree` of `intellij.platform.polySymbols.testFramework` prints this dump. It lists the
nested symbols through `PolySymbolScope.getSymbols` of each symbol, so the context does not add
symbols to the dump. `AstroStaticSymbolsTest` and `WxnStaticSymbolsTest` are the examples. Expect
two differences after the move:

- The test printer reads the framework only from a web-types symbol. So the origin line of a moved
  symbol shows `(<none>)`.
- The documentation does not show the version of the library, if the library has no
  `versionPackage`.

## Gotchas

- **The equality of a property is one-way.** A `PolySymbolProperty` object equals a
  `PolySymbolProperty["name"]` data property with the same name and type, but not the other way.
  `StaticWebSymbol.get` looks up the custom properties with the queried property on the left. So a
  query finds an object key only with the same object.
- **A bundled web-types file of a real npm package hides the package from other scans.** For
  example, `getNodeModulesWithoutWebTypes` skips the package. When you remove such a file, keep the
  skip in code. `VueGlobalImpl.NOT_VUE_LIBRARIES` keeps `nuxt` out of the Vue library scan.
- **`html-framework-id`.** `StaticWebSymbolBase` answers this property with the framework of the
  library, so `PolySymbol.framework` works as for a web-types symbol.
- **An HTML attribute needs a type support.** Without the `typeSupport` of the library, the platform
  takes each plain attribute for an HTML boolean attribute. Then an enum attribute gets its own name
  as its only value. A library without JS types can use `TypeScriptSymbolTypeSupport.default`.
- **Each description is Markdown.** A plain-text description of a web-types file can change when it
  moves. For example, backticks become code, and a single line break joins two lines.
- **The texts of the bundle are read raw.** `StaticWebSymbolLibrary` does not use
  `AbstractBundle.message`, which removes `&` as a mnemonic. Write `&` as it is, also in a code
  sample such as `a && b`. Do not write `\\&`.
- **A big vocabulary can come from a generator.** The WeChat Mini Program generator in
  `plugins/wechat-miniprogram/symbolsGenerator` writes a Kotlin file and its bundle from a JSON
  file. Commit the generated files, and run the generator again after a change of the JSON file.
- **The description keys are not checked at compile time.** `description(key)` takes a plain
  `String`. Keep the keys in the bundle of the library. A missing key logs an error when the
  documentation shows, and the documentation shows `!key!`.

## Real examples

- `contrib/Angular/angular-common/src/org/angular2/web/Angular2StaticSymbolLibrary.kt`: the
  libraries and the Angular property extensions.
- `contrib/Angular/angular-common/src/org/angular2/web/Angular2StaticSymbolDefinitions.kt`: the
  symbols of all Angular versions, with patterns and nested symbols.
- `contrib/Angular/angular-common/src/org/angular2/web/Angular2StaticSymbolsQueryScopeContributor.kt`:
  the version scopes.
- `contrib/Astro/src/org/jetbrains/astro/polySymbols/AstroStaticSymbols.kt`: description sections,
  patterns with references, and name conversion rules.
- `plugins/JavaScriptLanguage/web-platform/src/com/intellij/javascript/web/htmx/HtmxStaticSymbols.kt`:
  attributes with patterns and description sections.
- `plugins/wechat-miniprogram/src/com/intellij/wechat/miniprogram/polySymbols/WxnStaticSymbols.kt`:
  a hand-written part and a generated part, `WxnComponentSymbols.kt`.
- `contrib/nextjs/src/com/intellij/lang/javascript/frameworks/nextjs/NextJsRootDirectoriesScopeContributor.kt`:
  a symbol with only a name.

## Related

- [web-types.md](web-types.md): the JSON format, which libraries in `node_modules` still use.
- [poly-context.md](poly-context.md): the context rules of a plugin in code.
