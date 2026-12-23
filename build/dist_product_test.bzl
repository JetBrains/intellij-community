"""Tests of the functions of a product file, see `dist_product.bzl`."""

load("@bazel_skylib//lib:unittest.bzl", "asserts", "unittest")
load(":dist_product.bzl", "archive", "component_inputs", "file", "library", "merged", "payload", "platform_archives", "platform_files", "product_libraries", "product_mode", "product_variant")
load(":dist_run_distributions.bzl", "run_distributions", "shared_distributions")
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

def _component_inputs_test_impl(ctx):
    env = unittest.begin(ctx)
    asserts.equals(env, ["frontend", "monolith"], [product_mode("ideaJetBrainsClient"), product_mode("idea")])
    products = {
        "a": struct(
            content = struct(
                module_sets = ["s"],
                content_modules = {"core": "//core", "own": "//own", "other": "//other", "none": "//none"},
                content_module_jars = {"other": "//jars:other", "none": None},
                content_module_loading = {"core": "embedded"},
            ),
            component_inputs = {"platform_lib": payload(packed_content_module_jars = ["//x"])},
        ),
        "b": struct(content_of = "a", component_inputs = {"platform_lib": payload(), "native": struct()}),
        "c": struct(component_inputs = {"platform_lib": payload(module_sets = ["t"])}),
    }
    actual = component_inputs(products["a"], products)["platform_lib"]
    asserts.equals(env, ["s"], actual.module_sets)
    asserts.equals(env, ["//x", "//core", "//own", "//jars:other"], actual.packed_content_module_jars)
    asserts.equals(env, ["//x", "//own", "//jars:other"], actual.module_system_loaded)

    other = component_inputs(products["b"], products)
    asserts.equals(env, ["//core", "//own", "//jars:other"], other["platform_lib"].packed_content_module_jars)
    asserts.equals(env, struct(), other["native"])
    asserts.equals(env, products["c"].component_inputs, component_inputs(products["c"], products))
    return unittest.end(env)

component_inputs_test = unittest.make(_component_inputs_test_impl)

def _run_distributions_test_impl(ctx):
    env = unittest.begin(ctx)
    rows = {
        "idea_free_mode": struct(product = "idea", jvm_flags = ["-Da=1"]),
        "idea_backend": struct(product = "idea"),
        "idea_air": struct(product = "idea", additional_modules = ["air"]),
        "idea_rmr": struct(product = "idea", runtime_module_repository = True),
        "client_a": struct(product = "client", additional_modules = ["x"]),
        "client_b": struct(product = "client", runtime_module_repository = True),
    }
    asserts.equals(env, {
        "idea_backend": ["idea_free_mode", "idea_backend"],
        "idea_air": ["idea_air"],
        "idea_rmr": ["idea_rmr"],
        "client_a": ["client_a"],
        "client_b": ["client_b"],
    }, {name: distribution.names for name, distribution in run_distributions(rows).items()})

    # The fewest modules win. Then a distribution without a repository wins.
    asserts.equals(env, {"client": "client_b", "idea": "idea_backend"}, shared_distributions(rows))
    return unittest.end(env)

run_distributions_test = unittest.make(_run_distributions_test_impl)

def dist_product_test_suite(name):
    unittest.suite(name, component_inputs_test, run_distributions_test, platform_files_test, payload_test, product_variant_test, product_libraries_test)
