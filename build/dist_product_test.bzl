"""Tests of the functions of a product file, see `dist_product.bzl`."""

load("@bazel_skylib//lib:unittest.bzl", "asserts", "unittest")
load(":dist_product.bzl", "archive", "file", "library", "merged", "payload", "platform_archives", "platform_files", "product_libraries", "product_variant")
load(":host_platforms.bzl", "HOST_PLATFORMS")

def _platform_files_test_impl(ctx):
    env = unittest.begin(ctx)
    base = platform_files(add = {"all": [file("//:a", "bin/a")], "linux_x64": [file("//:l", "bin/l", executable = True)]})
    asserts.equals(env, sorted(HOST_PLATFORMS), sorted(base))
    asserts.equals(env, [struct(source = "//:a", path = "bin/a", executable = False)], base["darwin_x64"])
    asserts.equals(env, ["bin/a", "bin/l"], [item.path for item in base["linux_x64"]])

    changed = platform_files(base, add = {"darwin_x64": [file("//:b", "bin/a")]}, remove = {"all": ["bin/a"], "linux_x64": ["bin/l"]})
    asserts.equals(env, {"darwin_x64": [file("//:b", "bin/a")]}, changed)

    archives = platform_archives(add = {"windows_x64": [archive("r", "docs", includes = ["**"])]})
    asserts.equals(env, {}, platform_archives(archives, remove = {"windows_x64": ["r"]}))
    return unittest.end(env)

platform_files_test = unittest.make(_platform_files_test_impl)

def _payload_test_impl(ctx):
    env = unittest.begin(ctx)
    asserts.equals(
        env,
        struct(packed_content_module_jars = ["a", "b"], module_system_loaded = ["b"]),
        payload(packed_content_module_jars = ["a", "b"], core_classpath = ["a"]),
    )
    asserts.equals(env, struct(module_sets = ["s"]), payload(module_sets = ["s"]))
    asserts.equals(env, {"b": 3, "c": 4}, merged({"a": 1, "b": 2}, add = {"b": 3, "c": 4}, remove = ["a"]))
    return unittest.end(env)

payload_test = unittest.make(_payload_test_impl)

def _product_variant_test_impl(ctx):
    env = unittest.begin(ctx)
    base = struct(plan = struct(model = {"root": "a", "other": 1}, zkm = 2), name = "x")
    variant = product_variant(base, values = [(["plan", "model", "root"], "b"), (["plan", "extra"], None)], removed = [["plan", "zkm"]])
    asserts.equals(env, struct(plan = struct(model = {"root": "b", "other": 1}, extra = None), name = "x"), variant)
    asserts.equals(env, "a", base.plan.model["root"])
    return unittest.end(env)

product_variant_test = unittest.make(_product_variant_test_impl)

def _product_libraries_test_impl(ctx):
    env = unittest.begin(ctx)
    rows = [library("all"), library("most", without = ["b"]), library("one", only = ["b"])]
    asserts.equals(env, ["all", "most"], product_libraries(rows, "a"))
    asserts.equals(env, ["all", "one"], product_libraries(rows, "b"))
    return unittest.end(env)

product_libraries_test = unittest.make(_product_libraries_test_impl)

def dist_product_test_suite(name):
    unittest.suite(name, platform_files_test, payload_test, product_variant_test, product_libraries_test)
