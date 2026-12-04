load("@intellij_add_opens//:intellij_add_opens.bzl", "INTELLIJ_ADD_OPENS")
load("@rules_java//java:defs.bzl", "java_test")

ADD_OPENS_FLAGS = ["--add-opens=" + pkg + "=ALL-UNNAMED" for pkg in INTELLIJ_ADD_OPENS]

# Mirrors COMMON_VM_OPTIONS in VmOptionsGenerator.kt
JAVA_TEST_FLAGS = [
    "-Didea.classpath.index.enabled=false",
    "-Djava.awt.headless=true",
    "-Djunit.jupiter.extensions.autodetection.enabled=true",
    "-Didea.force.use.core.classloader=true",
    "-Djava.system.class.loader=com.intellij.util.lang.PathClassLoader",
    "-Didea.reset.classpath.from.manifest=true",
    "-Dintellij.build.use.compiled.classes=false",
    "-Djava.util.zip.use.nio.for.zip.file.access=true",
    # common.vmoptions of every product sets it, so the JDK sends Basic proxy credentials in an HTTPS CONNECT
    "-Djdk.http.auth.tunneling.disabledSchemes=",
    "-ea",
] + select({
    "@platforms//os:windows": ["-XX:+ErrorFileToStderr"],
    "//conditions:default": ['-XX:ErrorFile="$${TEST_UNDECLARED_OUTPUTS_DIR}/hs_err_pid%p.log"'],
})

# Such a test needs MultiRoutingFileSystemProvider as the default NIO provider.
# tests.cmd adds this flag to every JUnit 5 run automatically.
# Omit this flag in tests that do not route NIO paths through Eel.
MULTI_ROUTING_FILE_SYSTEM_JVM_FLAGS = [
    "-Djava.nio.file.spi.DefaultFileSystemProvider=com.intellij.platform.core.nio.fs.MultiRoutingFileSystemProvider",
]

JAVA_TEST_ARGS = [
]

# The JVM of an Air test compiles with C1 only. The JIT threads of C2 use more CPU than the short tests gain from C2.
# The tag `jvm-c2` on a jps_test target keeps C2 for it. With C1 only, the JVM reserves a code cache of 48 MB instead of
# 240 MB. An Air test JVM fills the small cache, and each fill starts a collection that unloads compiled code. The flag
# gives the code cache the size of a JVM with C2.
C1_ONLY_JVM_FLAGS = ["-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=240m"]

# The JVM of an Air test uses the fonts of the JBR without a version check against the fonts of the system. On macOS, the
# check asks CoreText about each JBR font when the first editor of the JVM creates the font manager. JetBrains Light
# ships the same flag. The first metaspace collection of an Air test JVM comes at 256 MB, as in JetBrains Light. At the
# default mark of 21 MB, the JVM collects again and again while it loads the classes of the application.
AIR_TEST_JVM_FLAGS = ["-Djava2d.font.noVersionCheck=true", "-XX:MetaspaceSize=256m"]

def _is_air_package():
    package = native.package_name()
    return native.repository_name() == "@" and (package == "plugins/air" or package.startswith("plugins/air/"))

def _is_c1_only(tags):
    return _is_air_package() and "jvm-c2" not in tags

TEST_FRAMEWORK_DEPS = [
    # TODO Review this list, most likely only tools-testsBootstrap is required
    # junit stuff should be propagated via runtime deps of testsBootstrap
    "@community//platform/testFramework/bootstrap:tools-testsBootstrap",
    "@community//platform/util:util-tests_test_lib",

    # Provide test engines to run actual tests
    # Junit 3/4 is also run by junit5 via junit vintage
    "@community//libraries/junit6-vintage",
    "@community//libraries/junit6-launcher",
]

# needed to avoid runtime duplications in jps_test of community/platform/util/BUILD.bazel
# as depset can't recognize that ":util-tests_test_lib" and "@community//platform/util:util-tests_test_lib" is the same lib
def _normalize_runtime_dep(dep):
    if ((dep == ":util-tests_test_lib" and native.package_name() == "platform/util") or
        dep in ["//platform/util:util-tests_test_lib", "@community//platform/util:util-tests_test_lib"]):
        return "@community//platform/util:util-tests_test_lib"
    return dep

def _classes_duration_data():
    repo = native.repository_name()
    module = native.module_name()

    # The top-level checkout has no explicit `module(name = "ultimate")`, so its main repository reports an empty module name.
    if repo == "@" and not module:
        return "//:tests/classes-duration"

    # When the top-level checkout builds `@community//...`, the classes-duration target still lives in the canonical main repo.
    if repo != "@" and module == "community":
        return "@@//:tests/classes-duration"

    # Standalone `community/bazel.cmd` runs with `repo == "@"` and `module == "community"`, so no extra data is added there.
    if repo == "@" and module == "community":
        return None

    fail("Unexpected repository/module combination for tests-options.bzl: repository_name=%r module_name=%r" % (repo, module))

# 263 only: this branch has no plan runner (`TestPlanRunner`, `//build/dist-tools/bins/test-plan`), so `JUnit5BazelRunner`
# runs each jps_test. `test_jar` goes to the runner as `JB_TEST_JAR`, as master does for a target without the plan runner.
# `class_weights` has no reader here: only the test plan of master divides the units by it.
# See `plugins/air/BRANCH-263-DIVERGENCE.md` section 4.
def jps_test(name, jvm_flags = [], runtime_deps = [], args = [], data = [], tags = [], sandbox = False, env = {}, test_jar = None, class_weights = None, **kwargs):
    # Merge user-provided args with our default ones
    air_jvm_flags = AIR_TEST_JVM_FLAGS if _is_air_package() else []
    all_jvm_flags = JAVA_TEST_FLAGS + ADD_OPENS_FLAGS + air_jvm_flags + (C1_ONLY_JVM_FLAGS if _is_c1_only(tags) else []) + jvm_flags
    all_args = JAVA_TEST_ARGS + args

    normalized_runtime_deps = [_normalize_runtime_dep(d) for d in runtime_deps]
    all_runtime_deps = depset(TEST_FRAMEWORK_DEPS + normalized_runtime_deps).to_list()

    # only what this macro contributes: the caller's `data` is concatenated at the end, so it may be
    # a select() - a target whose data depends on the platform, as the macOS-only dev-launch sets do
    all_data = []
    all_tags = list(tags)

    # required for com.intellij.openapi.projectRoots.impl.JavaSdkImpl.internalJdkAnnotationsPath
    # almost all tests in monorepo need it, so we add it to all tests
    all_data.append("@community//java:mockJDK")

    # handled by com.intellij.tests.JUnit5BazelRunner.main. The union keeps the caller's `env` a select(), as `data`.
    all_env = env | {"JB_TEST_SANDBOX": str(sandbox)}
    if test_jar:
        if "$" in test_jar:
            fail("{}: test_jar must name the jar as it is, without a make variable: {}".format(name, test_jar))
        all_env = all_env | {"JB_TEST_JAR": test_jar}

    all_tags.append("jetbrains_test_runner")

    classes_duration_data = _classes_duration_data()
    if classes_duration_data != None:
        all_data.append(classes_duration_data)

    if sandbox:
        if "block-network" not in all_tags:
            all_tags.append("block-network")

        if "no-sandbox" in all_tags:
            fail("sandboxed (by sandbox parameter to jps_test) tests should not have no-sandbox tag")
    else:
        # so com.intellij.tests.JUnit5BazelRunner.guessBazelWorkspaceDir will find a real workspace root
        all_data.append("@community//:intellij.idea.community.main.iml")

        all_tags.append("external")

        if "no-sandbox" not in all_tags:
            all_tags.append("no-sandbox")

    # https://bazel.build/reference/be/java#java_test
    # https://bazel.build/reference/be/common-definitions#common-attributes-tests
    java_test(
        name = name,
        main_class = "com.intellij.tests.JUnit5BazelRunner",
        jvm_flags = all_jvm_flags,
        args = all_args,
        runtime_deps = all_runtime_deps,
        # maximum available test size, do not enforce more precise limits for now
        # settings size also sets test timeout to 1 hours
        # which is also a reasonable tests timeout for current state of things
        size = "enormous",
        tags = all_tags,
        data = data + all_data,
        env = all_env,
        use_testrunner = False,
        **kwargs
    )
