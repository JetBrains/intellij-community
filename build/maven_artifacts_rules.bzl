"""The Maven artifacts that an installer build publishes for its modules."""

load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:maven-jar.bzl", "MavenJarInfo")
load("//platform/build-scripts/bazel-rules:dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS")
load(":module_sources.bzl", "add_module_sources", "module_name", "module_sources")

# The modules that a published module only compiles against, and that its POM names all the same. Nothing provides them
# to a Maven project that takes the module without an IDE: `platform/jps-bootstrap/pom.xml` and the JPS-to-Bazel
# converter unpack `.zst` archives with the downloader. `MavenArtifactsBuilder` states the same for the other products.
_PUBLISHED_COMPILE_ONLY_MODULES = {
    "intellij.platform.buildScripts.downloader": ["intellij.libraries.zstd.jni"],
}

# The dependencies that a published module works without, so no artifact holds or names them. `codeOwnerGroupName` of the
# benchmark module returns `null` without the resolver. The action refuses each other dependency on a code owner module.
_OMITTED_DEPENDENCIES = {
    "intellij.tools.ide.metrics.benchmark": ["intellij.codeowners.runtime.resolver"],
}

_MavenArtifactsInfo = provider(
    doc = "What `maven_artifacts` gives to `maven_artifacts_check`.",
    fields = {"manifest": "File: the modules and their dependencies, as the tool reads them."},
)

_MavenModuleInfo = provider(
    doc = "What a Maven artifact needs to know about one target of the module graph.",
    fields = {
        "compile_only": "Whether a dependent gets the target on its compile classpath alone.",
        "jars": "tuple of string: the Maven coordinates of each jar of a library.",
        "local": "Whether a library has a jar without Maven coordinates.",
        "modules": "depset of struct: the module and each module that it needs at run time.",
        "name": "The module name of a module target, else empty.",
    },
)

def _targets(ctx, attribute):
    value = getattr(ctx.rule.attr, attribute, None)
    targets = value if type(value) == "list" else [value]
    return [target for target in targets if type(target) == "Target" and _MavenModuleInfo in target]

def _library(target, ctx):
    """The jars of a library target, or the module behind a compile-only target."""
    if MavenJarInfo in target:
        return _MavenModuleInfo(
            compile_only = False,
            jars = (target[MavenJarInfo].coordinates,),
            local = False,
            modules = depset(),
            name = "",
        )
    children = _targets(ctx, "jar") + _targets(ctx, "src") + _targets(ctx, "exports")
    jars = []
    for child in children:
        jars.extend([jar for jar in child[_MavenModuleInfo].jars if jar not in jars])
    names = [child[_MavenModuleInfo].name for child in children if child[_MavenModuleInfo].name]
    if names and (jars or len(names) > 1):
        fail("%s exports %s. A POM can state one module or the jars of a library, and not both" % (target.label, ", ".join(names + jars)))
    return _MavenModuleInfo(
        # The rules drop the run-time jars of a `neverlink` target.
        compile_only = JavaInfo in target and not target[JavaInfo].transitive_runtime_jars,
        jars = tuple(jars),
        local = not jars or any([child[_MavenModuleInfo].local for child in children]),
        modules = depset(transitive = [child[_MavenModuleInfo].modules for child in children]),
        name = names[0] if names else "",
    )

def _maven_module_aspect_impl(target, ctx):
    name = module_name(target)
    if not name:
        return [_library(target, ctx)]

    omitted = _OMITTED_DEPENDENCIES.get(name, [])
    compile_only = _PUBLISHED_COMPILE_ONLY_MODULES.get(name, [])
    stale = {dependency: True for dependency in omitted + compile_only}

    exported = {dependency.label: True for dependency in _targets(ctx, "exports")}
    dependencies = []
    modules = []
    seen = {}
    for attribute in ["deps", "exports", "associates", "runtime_deps"]:
        for dependency in _targets(ctx, attribute):
            info = dependency[_MavenModuleInfo]
            if dependency.label in seen:
                continue
            if info.name in omitted:
                stale.pop(info.name, None)
                continue
            if info.compile_only:
                if info.name not in compile_only:
                    continue
                stale.pop(info.name, None)
            seen[dependency.label] = True
            modules.append(info.modules)

            # A dependent compiles only against an exported dependency.
            scope = "compile" if dependency.label in exported else "runtime"
            if info.name:
                dependencies.append("%s=module %s" % (scope, info.name))
            elif info.local:
                dependencies.append("%s=local_library %s" % (scope, dependency.label))
            else:
                dependencies.append("%s=library %s" % (scope, " ".join(info.jars)))
    if stale:
        fail("%s has no such dependency: %s. Remove it from the lists of maven_artifacts_rules.bzl" % (name, ", ".join(stale)))
    sources = module_sources(ctx)
    jars = [jar for jar in target[JavaInfo].runtime_output_jars if jar.basename == target.label.name + ".jar"]
    module = struct(
        name = name,
        label = target.label,
        # The jar of a module without a file holds nothing to publish.
        jar = jars[0] if jars and (sources.sources or sources.resources) else None,
        sources = sources,
        dependencies = tuple(dependencies),
    )
    return [_MavenModuleInfo(
        compile_only = False,
        jars = (),
        local = False,
        modules = depset([module], transitive = modules),
        name = name,
    )]

_maven_module_aspect = aspect(
    doc = "Reads the modules, the libraries and the scopes of the dependencies that the POM of a module states.",
    implementation = _maven_module_aspect_impl,
    attr_aspects = ["deps", "exports", "associates", "runtime_deps", "jar", "src"],
    # The jar of a library is an output of a `copy_file` target.
    apply_to_generating_rules = True,
)

def _maven_artifacts_resources(_os, _inputs):
    return {"cpu": 8, "memory": 1024}

def _maven_artifacts_impl(ctx):
    manifest = ctx.actions.args()
    manifest.set_param_file_format("multiline")
    for key, targets in {
        "public": ctx.attr.modules,
        "squashed": ctx.attr.squashed_modules,
        "proprietary": ctx.attr.proprietary_modules,
    }.items():
        for target in targets:
            name = target[_MavenModuleInfo].name
            if not name:
                fail("%s is no module" % target.label)
            manifest.add("%s=%s" % (key, name))
    manifest.add_all(ctx.attr.scrambled_modules, format_each = "scrambled=%s")

    community = Label("//build").repo_name
    inputs = []
    for module in depset(transitive = [
        target[_MavenModuleInfo].modules
        for target in ctx.attr.modules + ctx.attr.squashed_modules + ctx.attr.proprietary_modules
    ]).to_list():
        is_community = module.label.repo_name == community
        publishes_sources = module.name in ctx.attr.modules_with_sources if ctx.attr.modules_with_sources else is_community
        manifest.add("module=" + module.name)
        manifest.add("community=true" if is_community else "community=false")
        manifest.add("publishes_sources=true" if publishes_sources else "publishes_sources=false")
        manifest.add_all(module.dependencies)
        if module.jar:
            manifest.add(module.jar, format = "jar=%s")
            inputs.append(module.jar)
        inputs.extend(add_module_sources(manifest, module.sources))

    manifest_file = ctx.actions.declare_file(ctx.label.name + ".manifest")
    ctx.actions.write(manifest_file, manifest)

    out = ctx.actions.declare_directory(ctx.label.name)
    arguments = ctx.actions.args()
    arguments.add(manifest_file, format = "--manifest=%s")
    arguments.add(ctx.file._build_number, format = "--build-number=%s")
    arguments.add(DIST_PINNED_BUILD_DATE_IN_SECONDS, format = "--mtime=%s")
    arguments.add(out.path, format = "--out=%s")
    ctx.actions.run(
        executable = ctx.executable._maven_artifacts,
        arguments = [arguments],
        inputs = [ctx.file._build_number, manifest_file] + inputs,
        outputs = [out],
        # Each build has another build number, and only the installer build reads the artifacts. A sandbox would link 30,000 files.
        execution_requirements = {"no-cache": "1", "no-remote-exec": "1", "no-sandbox": "1"},
        resource_set = _maven_artifacts_resources,
        mnemonic = "DistMavenArtifacts",
        progress_message = "Writing the Maven artifacts %{label}",
    )
    return [DefaultInfo(files = depset([out])), _MavenArtifactsInfo(manifest = manifest_file)]

_TOOL_ATTR = {
    "_maven_artifacts": attr.label(
        default = Label("//build/dist-tools/bins/maven-artifacts:maven-artifacts_opt"),
        executable = True,
        cfg = "exec",
    ),
}

_MODULES_ATTR = {"aspects": [_maven_module_aspect], "providers": [JavaInfo]}

maven_artifacts = rule(
    doc = """The directory with `maven-artifacts` and `proprietary-maven-artifacts`, two Maven repositories.

Each published module has a POM and a jar there, and so has each module that it needs at run time. The version is the
build number. The POM names each jar of a library and forbids its other dependencies, because the library of the project can
exclude or replace them. A dependent compiles against the exported dependencies only, and the others have the scope `runtime`.
The build fails when a published module needs a module or a library that no Maven repository can have.""",
    implementation = _maven_artifacts_impl,
    attrs = {
        "modules": attr.label_list(doc = "The modules of the public repository.", **_MODULES_ATTR),
        "modules_with_sources": attr.string_list(
            doc = "The names of the modules whose sources the repository holds too. By default, each module of the community half.",
        ),
        "proprietary_modules": attr.label_list(doc = "The modules of the private repository.", **_MODULES_ATTR),
        "scrambled_modules": attr.string_list(doc = "The names of the modules that the build publishes only scrambled."),
        "squashed_modules": attr.label_list(
            doc = "The modules with one more public artifact, which also holds the modules that they need.",
            **_MODULES_ATTR
        ),
        "_build_number": attr.label(
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
            allow_single_file = True,
        ),
    } | _TOOL_ATTR,
)

def _maven_artifacts_check_impl(ctx):
    manifest = ctx.attr.artifacts[_MavenArtifactsInfo].manifest
    out = ctx.actions.declare_file(ctx.label.name + ".checked")
    arguments = ctx.actions.args()
    arguments.add(manifest, format = "--manifest=%s")
    arguments.add(out, format = "--check=%s")
    ctx.actions.run(
        executable = ctx.executable._maven_artifacts,
        arguments = [arguments],
        inputs = [manifest],
        outputs = [out],
        mnemonic = "DistMavenArtifactsCheck",
        progress_message = "Checking the modules of the Maven artifacts %{label}",
    )
    return [DefaultInfo(files = depset([out]))]

maven_artifacts_check = rule(
    doc = """Fails for a module or a library that no Maven repository can have, as the action of `maven_artifacts` does.

It builds no jar, so a check before a merge can depend on it.""",
    implementation = _maven_artifacts_check_impl,
    attrs = {
        "artifacts": attr.label(doc = "The `maven_artifacts` target.", mandatory = True, providers = [_MavenArtifactsInfo]),
    } | _TOOL_ATTR,
)
