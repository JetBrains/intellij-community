load("@intellij_add_opens//:intellij_add_opens.bzl", "INTELLIJ_ADD_OPENS")
load("@rules_java//java:defs.bzl", "JavaInfo", "java_test")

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
    # The locale of the machine must not change a formatted date or number in a test
    "-Duser.language=en",
    "-Duser.country=US",
    "-ea",
] + select({
    "@platforms//os:windows": ["-XX:+ErrorFileToStderr"],
    "//conditions:default": ['-XX:ErrorFile="$${TEST_UNDECLARED_OUTPUTS_DIR}/hs_err_pid%p.log"'],
}) + select({
    # A test JVM that starts AWT on macOS becomes the active application and takes the focus, unless it is a UI element
    "@platforms//os:macos": ["-Dapple.awt.UIElement=true"],
    "//conditions:default": [],
})

# This list mirrors MULTI_ROUTING_FILE_SYSTEM_VMOPTIONS in IjentBuildScriptsConstants.kt.
# Add it to jvm_flags of a jps_test target for JUnit 5 when the test uses Eel, IJent, @TestApplicationWithEel, or EelFixture.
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
# check asks CoreText about each JBR font when the first editor of the JVM creates the font manager. JetBrains Focus
# ships the same flag. The first metaspace collection of an Air test JVM comes at 256 MB, as in JetBrains Focus. At the
# default mark of 21 MB, the JVM collects again and again while it loads the classes of the application. Each Air test JVM
# sees 4 processors, so concurrent test JVMs do not scale GC and ForkJoin worker pools by the core count of the host.
# Four processors still leave enough Dispatchers.Default workers to avoid AsyncEditorLoader modal-progress starvation.
AIR_TEST_JVM_FLAGS = [
    "-Djava2d.font.noVersionCheck=true",
    "-XX:MetaspaceSize=256m",
    "-XX:ActiveProcessorCount=4",
]

# The JUnit settings of `jps_test(junit_parallel = <threads>)`: the top-level classes run in that many parallel threads, and
# the tests of one class run one after another. A class with `@TestApplication` is `@Isolated`, so no other test runs
# beside its tests. A test that runs beside other tests skips the thread leak check and the Swing timer check, which look
# at the whole JVM. A parallel run captures the output of each test from the shared standard streams, so the output of a
# test can hold lines of a concurrent test. An IDE run of the tests stays sequential.
#
# Turn it on for a target whose classes with `@TestApplication` take at most 90 s in all. These classes run alone in the
# one JVM, so more of them make the target slower than its shards. A class that measures the whole JVM, such as its heap,
# needs `@Isolated` too.
JUNIT_PARALLEL_JVM_FLAGS = [
    "-Djunit.jupiter.execution.parallel.enabled=true",
    "-Djunit.jupiter.execution.parallel.mode.default=same_thread",
    "-Djunit.jupiter.execution.parallel.mode.classes.default=concurrent",
    "-Djunit.jupiter.execution.parallel.config.executor-service=worker_thread_pool",
]

JUNIT_PARALLEL_TAG = "junit-parallel"

# The runner of a target with a test plan, and its module. `JUnit5BazelRunner` runs every other `jps_test`.
PLAN_RUNNER_MAIN_CLASS = "com.intellij.tools.testsPlanRunner.TestPlanRunner"
PLAN_RUNNER_DEPS = ["@community//platform/testFramework/planRunner:tools-testsPlanRunner"]

def _is_air_package():
    package = native.package_name()
    return native.repository_name() == "@" and (package == "plugins/air" or package.startswith("plugins/air/"))

def _is_c1_only(tags):
    return _is_air_package() and "jvm-c2" not in tags

# An Air target runs on the plan runner, except a target with the tag `air-integration-ui`, which keeps
# `JUnit5BazelRunner` and the class durations: `AirPluginUiTests` and `AirPluginGuiChatTests` select by that tag, and they
# are the only Air builds of TeamCity that pass a runner count of 2 with the duration bucketing.
def _uses_plan_runner(tags):
    return _is_air_package() and "air-integration-ui" not in tags

def _runfiles_path(file):
    # the short path of a file of another repository is `../<repository>/<path>`, its runfiles path `<repository>/<path>`
    return file.short_path[3:] if file.short_path.startswith("../") else "_main/" + file.short_path

def _jar_argument(jar):
    return "--jar={}={}".format(_runfiles_path(jar), jar.path)

def _test_plan_impl(ctx):
    jar_suffix = ctx.attr.jar_suffix

    # the short path of a jar of another repository starts with `../`, so it never names the package of the test
    def is_root(short_path):
        return short_path.endswith(jar_suffix) if jar_suffix else short_path.rpartition("/")[0] == ctx.label.package

    jars = [
        jar
        for jar in depset(transitive = [dep[JavaInfo].transitive_runtime_jars for dep in ctx.attr.deps]).to_list()
        if is_root(jar.short_path)
    ]
    if not jars:
        fail("{}: no runtime jar of the test is in the package {}, so the plan has no jar".format(ctx.label, ctx.label.package))

    args = ctx.actions.args()
    args.add(ctx.outputs.out, format = "--output=%s")
    args.add(ctx.attr.shard_count, format = "--shards=%s")
    args.add_all(jars, map_each = _jar_argument)
    inputs = list(jars)
    if ctx.file.class_weights:
        args.add(ctx.file.class_weights, format = "--class-weights=%s")
        inputs.append(ctx.file.class_weights)

    # `java_test` without `srcs` writes `<name>.jar` with a manifest only, and the plan lists it beside the other jars
    test_jar = ctx.label.package + "/" + ctx.attr.test_jar
    if is_root(test_jar):
        args.add("_main/" + test_jar, format = "--empty-jar=%s")
    ctx.actions.run(
        executable = ctx.executable._tool,
        arguments = [args],
        inputs = inputs,
        outputs = [ctx.outputs.out],
        mnemonic = "TestPlan",
        progress_message = "Planning the test units of %{label}",
    )
    return [DefaultInfo(files = depset([ctx.outputs.out]))]

_test_plan = rule(
    doc = """Writes the test plan of a `jps_test`: the test units of its jars and the shard of each unit.

    The jars are those of `JUnit5BazelRunner.getClassPathRoots`: the runtime jars beside the test binary, which are the
    jars of the package of the test, or the runtime jars whose path ends with `test_jar`. The tool
    `//build/dist-tools/bins/test-plan` reads their class files. Its crate `test-plan` states the plan text.
    """,
    implementation = _test_plan_impl,
    attrs = {
        "class_weights": attr.label(
            doc = "The class weights file of the test, `<name>.class-weights.tsv`, which `bt shards --write` writes.",
            allow_single_file = [".tsv"],
        ),
        "deps": attr.label_list(
            doc = "The runtime dependencies of the test.",
            providers = [JavaInfo],
        ),
        "jar_suffix": attr.string(
            doc = "The `test_jar` of the test. When set, the plan reads the runtime jars whose path ends with it.",
        ),
        "out": attr.output(
            doc = "The plan file.",
            mandatory = True,
        ),
        "shard_count": attr.int(
            doc = "The `shard_count` of the test.",
            default = 1,
        ),
        "test_jar": attr.string(
            doc = "The base name of the jar that `java_test` writes for the test, `<name>.jar`.",
            mandatory = True,
        ),
        "_tool": attr.label(
            default = Label("//build/dist-tools/bins/test-plan"),
            executable = True,
            cfg = "exec",
        ),
    },
)

# The runner and the classes that its filters load by name, such as `com.intellij.TestCaseLoader`.
# The JPS test run adds the same two modules. A test gets anything else only from the dependencies of its own module.
TEST_FRAMEWORK_DEPS = [
    "@community//platform/testFramework/bootstrap:tools-testsBootstrap",
    "@community//platform/testFramework/core",
]

# The test framework of a jps_test with `minimal_test_framework = True`: the runner, its JUnit engines, and
# `com.intellij.TestCaseLoader`, which the bucket filter of the runner loads. The test gets no IDE on its classpath.
MINIMAL_TEST_FRAMEWORK_DEPS = [
    "@community//platform/testFramework/bootstrap:tools-testsBootstrap",
    "@community//platform/testFramework/core",
    "@community//libraries/junit6-vintage",
    "@community//libraries/junit6-launcher",
]

def _classes_duration_data():
    repo = native.repository_name()
    module = native.module_name()

    # The top-level checkout has no explicit `module(name = "ultimate")`, so its main repository reports an empty module name.
    if repo == "@" and not module:
        return "//tests/classes-duration:classes-duration"

    # When the top-level checkout builds `@community//...`, the classes-duration target still lives in the canonical main repo.
    if repo != "@" and module == "community":
        return "@@//tests/classes-duration:classes-duration"

    # Standalone `community/bazel.cmd` runs with `repo == "@"` and `module == "community"`, so no extra data is added there.
    if repo == "@" and module == "community":
        return None

    fail("Unexpected repository/module combination for tests-options.bzl: repository_name=%r module_name=%r" % (repo, module))

def jps_test(name, jvm_flags = [], runtime_deps = [], args = [], data = [], tags = [], sandbox = False, env = {}, junit_parallel = 0, test_jar = None, class_weights = None, minimal_test_framework = False, **kwargs):
    """A JUnit test of the runtime jars of `runtime_deps`.

    Args:
      name: the name of the test.
      jvm_flags: more flags of the JVM.
      runtime_deps: the libraries of the tests. The tests are in the jars of the package of the test.
      args: more arguments of the runner.
      data: more run-time data.
      tags: the tags of the test.
      sandbox: runs the test with an IDE home of its own in the temporary directory, without network.
      env: more environment variables of the test.
      junit_parallel: the number of threads in which the top-level classes run, 0 for a sequential run.
      test_jar: the end of the path of the jar with the tests, such as `<library>.jar`, for a test of a library of another
        package. Without it, the tests are in the jars of the package of the test.
      class_weights: the file of the share of each heavy test class, `<name>.class-weights.tsv` beside the BUILD file.
        Only the action of the test plan reads it, to divide the units over the shards, so it is no input of the test.
      minimal_test_framework: gives the test `MINIMAL_TEST_FRAMEWORK_DEPS` in place of `TEST_FRAMEWORK_DEPS`.
      **kwargs: the other attributes of `java_test`, such as `shard_count` and `timeout`.
    """
    if type(junit_parallel) != "int" or junit_parallel < 0:
        fail("{}: junit_parallel takes a number of threads, but got {}".format(name, junit_parallel))
    parallel_jvm_flags = []
    if junit_parallel:
        parallel_jvm_flags = JUNIT_PARALLEL_JVM_FLAGS + [
            "-Djunit.jupiter.execution.parallel.config.strategy=fixed",
            "-Djunit.jupiter.execution.parallel.config.fixed.parallelism={}".format(junit_parallel),
        ]

    # Merge user-provided args with our default ones
    air_jvm_flags = AIR_TEST_JVM_FLAGS if _is_air_package() else []
    all_jvm_flags = JAVA_TEST_FLAGS + ADD_OPENS_FLAGS + air_jvm_flags + (C1_ONLY_JVM_FLAGS if _is_c1_only(tags) else []) + parallel_jvm_flags + jvm_flags
    all_args = JAVA_TEST_ARGS + args

    plan_runner = _uses_plan_runner(tags)
    if plan_runner:
        # the plan names `<name>.jar` without a read, so the jar must hold no class of the target itself
        for attribute in ("srcs", "resources", "deps"):
            if kwargs.get(attribute):
                fail("{}: a jps_test on the plan runner takes its classes from runtime_deps, not from {}".format(name, attribute))

        # a `select()` in `env` hides the key here, and the plan runner refuses the variable at run time
        if type(env) == "dict" and "JB_TEST_JAR" in env:
            fail("{}: give the jar to `test_jar`, not to JB_TEST_JAR in env: the test plan names the jars of the plan runner".format(name))
    if test_jar and "$" in test_jar:
        fail("{}: test_jar must name the jar as it is, without a make variable: {}".format(name, test_jar))
    test_framework_deps = MINIMAL_TEST_FRAMEWORK_DEPS if minimal_test_framework else TEST_FRAMEWORK_DEPS
    all_runtime_deps = depset(test_framework_deps + (PLAN_RUNNER_DEPS if plan_runner else []) + runtime_deps).to_list()

    # only what this macro contributes: the caller's `data` is concatenated at the end, so it may be
    # a select() - a target whose data depends on the platform, as the macOS-only dev-launch sets do
    all_data = []
    all_tags = list(tags)

    # required for com.intellij.openapi.projectRoots.impl.JavaSdkImpl.internalJdkAnnotationsPath
    # almost all tests in monorepo need it, so we add it to all tests
    if not minimal_test_framework:
        all_data.append("@community//java:mockJDK")

    # handled by com.intellij.tests.JUnit5BazelRunner.main. The union keeps the caller's `env` a select(), as `data`.
    all_env = env | {"JB_TEST_SANDBOX": str(sandbox)}

    # `TestPlanRunner` reads the plan of `JB_TEST_PLAN`, and `JUnit5BazelRunner` reads `JB_TEST_JAR`
    if plan_runner:
        plan = name + ".testplan"
        _test_plan(
            name = name + "_testplan",
            out = plan,
            deps = all_runtime_deps,
            jar_suffix = test_jar or "",
            class_weights = class_weights,
            test_jar = name + ".jar",
            shard_count = kwargs.get("shard_count") or 1,
            tags = ["manual"] if "manual" in tags else [],
            target_compatible_with = kwargs.get("target_compatible_with"),
            testonly = True,
            visibility = ["//visibility:private"],
        )
        all_data.append(":" + plan)
        all_env = all_env | {"JB_TEST_PLAN": "$(rlocationpath :{})".format(plan)}
    else:
        if class_weights:
            fail("{}: class_weights needs the plan runner, which an Air target without the tag air-integration-ui has".format(name))
        if test_jar:
            all_env = all_env | {"JB_TEST_JAR": test_jar}

    all_tags.append("jetbrains_test_runner")
    if junit_parallel and JUNIT_PARALLEL_TAG not in all_tags:
        all_tags.append(JUNIT_PARALLEL_TAG)

    # the plan runner reads no class duration, so a commit of a duration file keeps the cached results of its tests
    classes_duration_data = None if plan_runner else _classes_duration_data()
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
        main_class = PLAN_RUNNER_MAIN_CLASS if plan_runner else "com.intellij.tests.JUnit5BazelRunner",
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
