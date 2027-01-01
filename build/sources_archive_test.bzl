"""Checks which modules `sources_archive` takes."""

load("@bazel_skylib//lib:unittest.bzl", "asserts", "unittest")
load(":sources_archive_rules.bzl", "select_open_modules")

def _record(name):
    return struct(name = name, sources = (name + ".kt",), libraries = name + "-libraries")

def _select_open_modules_test_impl(ctx):
    env = unittest.begin(ctx)
    community = [_record(name) for name in ["intellij.java", "intellij.platform.core", "intellij.platform.core.impl", "intellij.libraries.compose.ui"]]
    selected, missing = select_open_modules(
        community = community,
        # The project of the monorepo also holds the modules of the community half.
        others = community + [_record(name) for name in ["intellij.spring", "intellij.platform.lsp", "intellij.platform.lsp.impl", "intellij.closed"]],
        open_source_api_modules = ["intellij.spring", "intellij.platform.lsp", "intellij.removed"],
    )
    asserts.equals(env, ["intellij.removed"], missing, "modules without a record")
    asserts.equals(
        env,
        {
            "intellij.java": None,
            "intellij.libraries.compose.ui": "intellij.libraries.compose.ui-libraries",
            "intellij.platform.core": "intellij.platform.core-libraries",
            "intellij.platform.core.impl": None,
            "intellij.platform.lsp": "intellij.platform.lsp-libraries",
            "intellij.spring": None,
        },
        {name: record.libraries for name, record in selected.items()},
        "libraries of the open modules",
    )
    asserts.equals(env, ("intellij.java.kt",), selected["intellij.java"].sources, "sources of a module")
    return unittest.end(env)

_select_open_modules_test = unittest.make(_select_open_modules_test_impl)

def sources_archive_test_suite(name):
    """Registers the tests of `sources_archive`."""
    unittest.suite(name, _select_open_modules_test)
