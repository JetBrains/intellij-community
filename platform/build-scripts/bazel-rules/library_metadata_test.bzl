"""Tests of `library_license` and of the join that `library_metadata` does."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts", "unittest")
load(":dist_content.bzl", "DistContentInfo")
load(":library_license.bzl", "LibraryLicensesInfo", "library_license", "library_license_set")
load(":library_metadata.bzl", "join_library_metadata", "library_metadata")

def _jar(coordinates):
    group, artifact, version = coordinates.split(":")
    file = "%s-%s.jar" % (artifact, version)
    return {"file": file, "coordinates": coordinates, "sha256": "0", "url": "https://repo/" + file}

def _license(name, libraries = (), maven_artifacts = (), attached_to = None, products = (), transitive = False, version = None, license = "MIT"):
    return struct(
        target = "//licenses:" + name,
        name = name,
        libraries = libraries,
        maven_artifacts = maven_artifacts,
        attached_to = attached_to,
        products = products,
        transitive = transitive,
        url = "https://" + name,
        version = version,
        license = license,
        license_url = None,
        spdx_identifier = None,
        supplier = None,
        copyright_text = None,
        forked_from = None,
    )

def _join(licenses, libraries = {}, modules = {}, product = "idea"):
    joined = join_library_metadata(product, libraries, modules, licenses)
    return [(entry["name"], entry["version"], entry["libraries"]) for entry in joined.metadata["licenses"]], joined.errors

def _join_test_impl(ctx):
    env = unittest.begin(ctx)

    # The version comes from the first library of the entry that the product has. An entry of no library is left out.
    asserts.equals(
        env,
        ([("a", "2", ["//:a2"]), ("b", "own", ["//:b"])], []),
        _join(
            [_license("b", ("//:b",), version = "own"), _license("a", ("//:a1", "//:a2")), _license("absent", ("//:c",))],
            {"//:a2": [_jar("g:a2:2")], "//:b": [_jar("g:b:1")]},
        ),
    )

    # A library without a license is an error, and a library of JetBrains is none.
    asserts.equals(
        env,
        ([], ["//:local (local.jar)", "//:third (g:third:1)"]),
        _join([], {
            "//:own": [_jar("org.jetbrains.x:own:1")],
            "//:third": [_jar("g:third:1")],
            "//:local": [{"file": "local.jar"}],
        }),
    )

    # A transitive entry follows its library, and it is no license of the library itself.
    asserts.equals(
        env,
        ([("inner", "3", ["//:a"])], ["//:a (g:a:1)"]),
        _join([_license("inner", ("//:a",), transitive = True, version = "3")], {"//:a": [_jar("g:a:1")]}),
    )
    return unittest.end(env)

_join_test = unittest.make(_join_test_impl)

def _attached_test_impl(ctx):
    env = unittest.begin(ctx)
    module = _license("font", attached_to = "//:module", version = "1")
    tool = _license("tool", attached_to = "//:module", version = "2", products = ("CLion",))
    both = _license("both", ("//:lib",), attached_to = "//:module", version = "3")
    asserts.equals(env, ([], []), _join([module, tool, both]))
    asserts.equals(env, ([("both", "3", []), ("font", "1", [])], []), _join([module, tool, both], modules = {"//:module": True}))
    asserts.equals(env, ([("tool", "2", [])], []), _join([tool], modules = {"//:module": True}, product = "CLion"))
    return unittest.end(env)

_attached_test = unittest.make(_attached_test_impl)

def _maven_artifacts_test_impl(ctx):
    env = unittest.begin(ctx)
    core = "//:g/core-2.jar"
    util = "//:g/util-3.jar"
    libraries = {util: [_jar("g:util:3")], core: [_jar("g:core:2")]}

    # The first artifact gives the version. `<group>:*` takes the artifacts that no entry names.
    asserts.equals(env, ([("all", "2", [core, util])], []), _join([_license("all", ("//:lib",), ("g:core", "g:*"))], libraries))
    asserts.equals(
        env,
        ([("rest", "2", [core]), ("util", "3", [util])], []),
        _join([_license("rest", ("//:lib",), ("g:*",)), _license("util", ("//:util",), ("g:util",))], libraries),
    )

    # An artifact finds a whole library too, and the label of another entry wins over it.
    versions = {"//:old": [_jar("g:core:2")], "//:new": [_jar("g:core:5"), _jar("h:inner:1")]}
    asserts.equals(env, ([("all", "5", ["//:new", "//:old"])], []), _join([_license("all", (), ("g:core",))], versions))
    asserts.equals(
        env,
        ([("all", "5", ["//:new"]), ("old", "2", ["//:old"])], []),
        _join([_license("all", (), ("g:core",)), _license("old", ("//:old",))], versions),
    )

    # Only the first jar gives the artifact of a library. A transitive entry takes no artifact from another entry.
    asserts.equals(
        env,
        ([("inner", "1", ["//:new", "//:old"]), ("rest", "5", ["//:new", "//:old"])], []),
        _join([
            _license("h", (), ("h:inner",)),
            _license("inner", (), ("g:core",), transitive = True, version = "1"),
            _license("rest", (), ("g:*",)),
        ], versions),
    )
    return unittest.end(env)

_maven_artifacts_test = unittest.make(_maven_artifacts_test_impl)

def _fake_content_impl(ctx):
    jar = ctx.actions.declare_file(ctx.label.name + ".jar")
    ctx.actions.write(jar, "")
    return [DistContentInfo(
        library_jars = depset([struct(label = "@@//:third", jars = (jar,), maven = ())]),
        module_jars = depset(),
    )]

_fake_content = rule(implementation = _fake_content_impl)

def _failure_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, ctx.attr.message)
    return analysistest.end(env)

_failure_test = analysistest.make(_failure_test_impl, attrs = {"message": attr.string()}, expect_failure = True)

def _license_fields_test_impl(ctx):
    env = analysistest.begin(ctx)
    licenses = {license.name: license for license in analysistest.target_under_test(env)[LibraryLicensesInfo].licenses.to_list()}
    asserts.equals(env, ["Third"], [name for name in licenses if name == "Third"])
    third = licenses["Third"]
    asserts.equals(env, "Apache 2.0", third.license)
    asserts.equals(env, (str(Label("//lib:third")),), third.libraries)
    asserts.equals(env, None, third.version)
    return analysistest.end(env)

_license_fields_test = analysistest.make(_license_fields_test_impl)

def library_metadata_test_suite(name):
    """Declares the tests of the license rules."""
    unit_tests = {"join": _join_test, "attached": _attached_test, "maven_artifacts": _maven_artifacts_test}
    for case, test in unit_tests.items():
        test(name = "%s_%s_test" % (name, case))
    tests = ["%s_%s_test" % (name, case) for case in unit_tests]

    library_license(
        name = name + "_third",
        display_name = "Third",
        libraries = ["//lib:third"],
        spdx_identifier = "Apache-2.0",
        tags = ["manual"],
        url = "https://third",
    )
    library_license_set(name = name + "_licenses")
    tests.append(name + "_fields_test")
    _license_fields_test(name = tests[-1], target_under_test = ":" + name + "_licenses")

    refused = {
        "no_license": (dict(libraries = ["//lib:a"], spdx_identifier = "Zlib"), "the SPDX identifier 'Zlib' has no known name"),
        "no_library": (dict(license = "MIT"), "state the Maven artifacts, the libraries or the module that holds the library"),
        "no_url": (dict(libraries = ["//lib:a"], license = "MIT"), "a third-party library needs display_name and url"),
        "products": (dict(libraries = ["//lib:a"], license = "JetBrains", products = ["CLion"]), "only an entry with attached_to can name the products"),
        "supplier": (dict(libraries = ["//lib:a"], license = "JetBrains", supplier = "A"), "must start with 'Organization: ' or 'Person: '"),
    }
    for case, (attrs, message) in refused.items():
        library_license(name = "%s_%s" % (name, case), tags = ["manual"], **attrs)
        tests.append("%s_%s_test" % (name, case))
        _failure_test(name = tests[-1], target_under_test = ":%s_%s" % (name, case), message = message)

    _fake_content(name = name + "_content", tags = ["manual"])
    library_metadata(
        name = name + "_without_license",
        content = ":" + name + "_content",
        licenses = ":" + name + "_licenses",
        product = "idea",
        tags = ["manual"],
    )
    tests.append(name + "_without_license_test")
    _failure_test(
        name = tests[-1],
        message = "the product has third-party libraries without a license",
        target_under_test = ":" + name + "_without_license",
    )
    native.test_suite(name = name, tests = tests)
