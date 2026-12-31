---
name: plugin-modules
description: "Modules and plugins: `.iml` dependencies, content modules, which products bundle a plugin and what depends on it, pseudo-KMP expect/actual."
---

# Plugin modules

Each part of this skill is a guide. Open the guide that matches the task before you edit an `.iml` or a descriptor:

- Add or change a dependency of a module in its `.iml`: [module-dependencies](module-dependencies/GUIDE.md).
- Create a content module of a plugin, convert a module to one, or extract one: [content-module](content-module/GUIDE.md).
- Find which products and plugins contain a module or depend on a plugin: [plugin-model-analyzer](plugin-model-analyzer/GUIDE.md).
  Ask the Product DSL as that guide shows, not a text search or `bazel cquery`.
- Create or change a pseudo-KMP module with `expect` and `actual` declarations: [pseudo-kmp](pseudo-kmp/GUIDE.md).
