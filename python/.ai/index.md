# `community/python/` — module instructions

This directory is shared by multiple teams (**PyCharm Codeinsight**, **PyCharm
Exec**, **Jupyter** / Data Science). Apply only the section matching the
code you are touching.

## PyCharm Codeinsight

If you are doing **code-insight work** — regarding typing/syntax/tool integration/editing — read and follow
[`../code-insight-conventions.md`](../code-insight-conventions.md) before edits or
reviews.

Two tasks of this area have their own guide:

* To compare a type inference with `ty`, `pyrefly` and `basedpyright`, read
  [`compare-python-typecheckers/GUIDE.md`](compare-python-typecheckers/GUIDE.md).
* To count the code-insight work in a test, for example a repeated resolve, read
  [`py-code-insight-counters/GUIDE.md`](py-code-insight-counters/GUIDE.md).

## PyCharm Exec

If you are doing **exec work** — regarding SDK/interpreters/packaging/run/debug/etc — read and follow
[`../exec-conventions.md`](../exec-conventions.md) before edits or reviews.

## Never use `Sdk`. Use `PythonInterpreter`

This rule is for all teams and all code in this directory, in production code and in tests.

Do not use `com.intellij.openapi.projectRoots.Sdk` to represent a Python interpreter. Use
`com.intellij.python.sdk.backend.PythonInterpreter`. Do not use `Sdk` as a parameter, a property, a return type or
a local value. `Sdk` is a legacy API, and it will be removed from PyCharm.

* Take the interpreter from the Python project, with `PyProject.getInterpreter`. A caller that cannot suspend uses
  `PyProject.getInterpreterIfReady`.
* Only where platform code gives you an `Sdk`, convert it immediately with `Project.findPythonInterpreter(Sdk)`. A
  caller that cannot suspend uses `Project.findPythonInterpreterIfReady(Sdk)`. Then use only the `PythonInterpreter`.
* `PythonInterpreter` is a sealed class. To check the kind (`NativePythonInterpreter` or `TargetPythonInterpreter`),
  use an exhaustive `when`.
* If you change code that takes an `Sdk`, change it to take a `PythonInterpreter`.
* Only the module `intellij.python.sdk.backend` can use `Sdk`.

The project inspection "Use PythonInterpreter instead of Sdk in PyCharm" (suppress ID `PySdkUsage`) finds each use
of `Sdk`. Do not suppress it in new code.

Before you plan, edit or review code that reads, sets, stores or tests a Python interpreter, read
[`python-sdk/AGENTS.md`](../python-sdk/AGENTS.md). The guide explains the interpreter library flow: how a module
names its interpreter, where the facts live, and which API to use.

## Never use the module API. Use the Python project facade

This rule is for all teams and all production code in `community/python/` and `python/`, Django and jupyter-py
included.

JetBrains Focus has no `ModuleManager`, no module listeners and no `ModuleRootManager`. Read the Python projects, their
roots and their changes only through the facade, so that only the facade changes for JetBrains Focus:

| Do not use | Use |
| --- | --- |
| `ModuleManager.getInstance(project).modules`, `project.modules` | `project.evoPyProjects()` or `EvoPyProjectModel.getInstance(project).snapshot()`. Without suspension: `snapshotOrNull()`, or `project.pyProjects` |
| `ModuleManager.findModuleByName` | `project.findPyProjectByName(name)` |
| `ModuleRootManager` content, source, test and excluded roots | `PyProject.contentRoots`, `sourceRoots()`, `testSourceRoots`, `excludeRoots`, `sourceAndContentRoots`, `containsFile()`, in a read action. For an index search, `contentScope` |
| `ModuleListener`, `ModuleRootListener` | `EvoPyProjectModel.snapshotFlow()` |

* A `PyProject` already is a Python module. Do not filter the modules yourself.
* Take `PyProject.residesOnModule` only at a platform API that needs a `Module`.
* Code that creates or edits modules can use the module API.
* `PythonModuleApiUsageTest` in `tests/ideaProjectStructure` fails on a new use. Do not add an entry to its allow list. Add
  the API that you need to the facade instead.

## Read a Caffeine `AsyncCache` with `getOrLoad`

This rule is for all teams and all code in this directory.

To get a value from a Caffeine `AsyncCache` in a coroutine, use
`com.intellij.python.pytools.backend.getOrLoad`:

```kotlin
cache.getOrLoad(key, scope) { key -> load(key) }
```

Do not write `cache.get(key) { _, _ -> scope.future { ... } }.await()`. All callers of one key share one future.
`CompletionStage.await()` cancels that future when its caller is cancelled, so one cancelled caller stops the load
for all other callers. `getOrLoad` waits with a completion callback, which does not cancel the future.

## Tests

Every code change in this directory needs a test. Write it with the `pycharm-dev-workflow`
skill: read `.agents/skills/pycharm-dev-workflow/junit5-tests/index.md` and follow it. It covers the JUnit 5
fixtures, the environment annotations, and the test module wiring. The skill is in the
monorepo only.

If a change cannot get a test, say so, and give the reason before you finish.

## Django

If you edit Django support — in `plugins/django-core/` or in `python/python-django/` — read and follow
[`django-multimodule.md`](../../../python/.ai/django-multimodule.md). It holds the module-context rules for a
multimodule project.
