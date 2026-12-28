"""Packs one independently reusable module or platform jar of the distribution.

`content_module_jar` packs a jar after its owner module. `dist_platform_jar` packs a generated residual platform
jar. A plugin remainder uses the model-driven batch rule instead of a jar-specific rule.

A target of its own, next to the `jvm_library` whose module it is named after - not attributes on that library. It was
attributes until the packer moved into this module, and the reason it could not be a target then was the reason the whole
thing was wired through a flag: `jvm_library` belongs to `rules_jvm`, which may not name a label in a repository that
consumes it, so the tool had to be pushed in from a `.bazelrc` against a default that failed at execution time. With the
packer in `@community//build/dist-tools/bins/content-module-packer` the rule can name it directly, and a rule of its
own is then simply the better shape.

Three things the attribute form got wrong and this does not:

* **The owner is named, not implied.** `module` is the module whose jar this is, so the jar's name, its own output and
  the manifest decision all come off one label instead of being restated. `modules_before`/`modules_after` are merge
  order *around* that owner - which is what the layout says - rather than the workaround for a target being unable to
  name itself.
* **It works on both compile backends.** The attributes were dropped on the `kt_jvm_library` path, so a module packed
  nothing under the BTA backend. This reads `KtJvmInfo`, which both backends provide.
* **The recipe is readable without guessing.** `dist_content.bzl`'s aspect used to reach it with
  `getattr(ctx.rule.attr, "content_module_jar_libraries", None)` - a name-based read of another rule's attributes that
  answers `None` rather than failing when the name is wrong. They are this rule's own attributes now.

The point of packing here at all is what the action declares: the jars it merges, and nothing else. No component packs
these jars through a product layout, so no packing action declares the shared project-model tree.

**Source order is load-bearing.** The packer resolves an entry name offered by more than one source to the first source
offering it. To reproduce what the in-process `JarPackager` writes, every library jar comes before every module output,
libraries follow their module's `.iml` declaration order, and module outputs follow the platform layout's order.

The libraries arrive as the targets that group their jars, not as jar files, so no label here carries a version. The
rule expands each to its jars, in the order the library declares them, and drops a jar it has already seen.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", _jvm_platform_transition = "jvm_platform_transition")
load("@rules_jvm//:maven-jar.bzl", "MavenJarsInfo", "maven_jars_aspect")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load("//build:host_platforms.bzl", "HOST_PLATFORMS")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":native_files_signing.bzl", "NATIVE_FILES_SIGNING_ATTRS", "SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS", "add_signing_arguments", "check_native_files_signatures", "library_overlay_aspect", "library_overlays", "native_files_signing_for")
load(":runtime_module_facts.bzl", "ij_plugin_mode_reach_aspect", "runtime_facts")

ContentModuleJarInfo = provider(
    doc = """A packed `lib/<module>.jar` of the platform distribution, and what went into it.

    The recipe travels with the jar because everything downstream needs it and this is the only target that knows it. A
    component handed this jar must stop declaring the module jars and libraries whose bytes are now inside it, and the
    reference target that packs the same jars the `JarPackager` way declares exactly these two lists. Reading them here
    is what replaced `dist_content.bzl` asking another rule for attributes by name - `getattr(ctx.rule.attr,
    "content_module_jar_libraries", None)`, which answered `None` rather than failing when the name was wrong.""",
    fields = {
        "jar": "The packed `File`, `<target>/<module>.jar`.",
        "metadata": "The file hash metadata from the same packing action.",
        # The distribution's path for this jar is derived from the module name, so the name travels with the jar rather
        # than being re-derived from a label by every consumer.
        "module_name": "The JPS module the jar is named after.",
        # Derived from the module name. The packed file carries the same name, so the packer can check a `Boot-Class-Path`
        # against it. A field all the same: `DistPlatformJarInfo` carries a destination that can name a subdirectory,
        # and a consumer of both providers reads one field rather than deriving the flat case from the file and the
        # nested case from a provider.
        "relative_path": "string: the jar's destination, relative to the plugin's own `lib/`.",
        "member_jars": "tuple of File: the own jar of every merged module, this jar's own module included.",
        "member_modules": """tuple of string: the same members by JPS module name.

        The names, because that is what a payload is written in: a component's declared inputs are pruned by asking which
        module contributed each one, and a module name is the one key that means the same thing on both sides of the
        loading/analysis boundary - a label does not, since a repository rule writes `@community//...` where an
        analysis-time `Label` reads back canonically.""",
        "library_jars": """tuple of struct(label, jars, maven): the merged libraries, one entry per container.

        Grouped rather than flat, and not the same list the action merges: a library's manifest key is the container
        target's label, which is not derivable from the files. Deduplication is therefore within a container here, where
        the action's flat list dedups across them as well - the packer needs one copy of a jar, a manifest needs the
        container that offered it.""",
        # The jar leaves the native entries of its native library out, as `JarPackager` does. The tree of each platform is
        # an action of its own, so the jar does not depend on the platform and a consumer builds one tree only.
        "native_lib_dir": "string: the `lib/` subdirectory that receives the native tree, empty without natives.",
        "native_trees": """dict of string to struct(tree, metadata): the native tree of each `HOST_PLATFORMS` token, with
        the metadata of the action that wrote it. Empty without natives.""",
        "runtime_facts": "struct(modules, libraries): the runtime module facts of the merged modules, see `runtime_facts`.",
    },
)

# A module output whose module is one of the `intellij.libraries.*` wrappers is a descriptor rather than content: it is
# what `JarPackager` discounts when deciding whether a jar has exactly one meaningful source and may therefore keep that
# source's `META-INF/MANIFEST.MF`.
_LIB_MODULE_PREFIX = "intellij.libraries."

def library_entry(target, jars):
    """`struct(label, jars, maven)` of one library: its label, its jars and the `MavenJarInfo` of each jar that has one.

    The consumer applies `maven_jars_aspect` to the attribute of `target`. A library without `MavenJarsInfo`, such as a jar
    file of the repository, has an empty `maven`. Each value is a tuple, because a depset element must be immutable.
    """
    maven = target[MavenJarsInfo].jars.to_list() if MavenJarsInfo in target else []
    return struct(label = str(target.label), jars = tuple(jars), maven = tuple(maven))

def library_entries(ctx, libraries = None, attr_name = "libraries"):
    """One `library_entry` per library container, in merge order, deduped first-wins within the container.

    Public because `dev_plugin.bzl` expands the libraries of a plugin jar the same way. `libraries` defaults to
    `ctx.attr.libraries`, and `attr_name` names the attribute a failure points at.

    `transitive_runtime_jars` rather than another `JavaInfo` jar set, because it is the only one correct for all three
    shapes the library generator emits: a single-jar Maven library is a `jvm_import` whose `compile_jar` is the real jar,
    a multi-jar one is a srcs-less `java_library` re-exporting one `jvm_import` per jar, and a local library is a
    `java_import`. `full_compile_jars` would prepend the `java_library`'s own empty output jar - a `MANIFEST.MF` ahead of
    every real source - and `compile_jars` would hand back the `java_import`'s ijars.

    The label is the container's, so it carries no artifact version - see the `libraries` attribute.
    """
    if libraries == None:
        libraries = ctx.attr.libraries
    entries = []
    for dep in libraries:
        jars = []
        seen = {}
        for jar in dep[JavaInfo].transitive_runtime_jars.to_list():
            if jar.path not in seen:
                seen[jar.path] = True
                jars.append(jar)
        if not jars:
            fail(
                "%s contributes no runtime jars, so it would merge nothing into the jar. " % dep.label +
                "A `-provided` target is `neverlink` and never will - name the library itself.",
                attr = attr_name,
            )
        entries.append(library_entry(dep, jars))
    return entries

def merge_order_jars(library_entries):
    """The library jars the action merges: the entries flattened, deduped first-wins *across* containers too.

    Public for the same reason as `library_entries`.

    Two libraries of one module can name the same jar - `libraries/google-auth` shares `jsr305`, `commons-codec` and
    `listenablefuture` between two of its libraries - and the copy that ships must be the one placed first, because that
    is how the packer resolves an entry two sources both offer.
    """
    jars = []
    seen = {}
    for entry in library_entries:
        for jar in entry.jars:
            if jar.path not in seen:
                seen[jar.path] = True
                jars.append(jar)
    return jars

def _keep_manifest(library_jars, merged_module_names):
    """Whether the one library jar of the jar keeps its manifest: it is the one meaningful source.

    A module output keeps its manifest by the rule of the packer, so a module never asks for the flag. A module named
    `intellij.libraries.*` is a library under the name of a module, and it does not count.
    """
    significant_modules = [
        name
        for name in merged_module_names
        if not name.startswith(_LIB_MODULE_PREFIX)
    ]
    return len(library_jars) == 1 and not significant_modules

def module_output_jar(target):
    """The module target's declared `<name>.jar`, or None if the target did not declare one.

    This is the module's distribution jar, fetched in the uniformed way no matter which compilation backend is used:
    rules_jvm (JPS) or the underlying rules_kotlin (BTA)
    """
    jar_name = target.label.name + ".jar"
    for file in target[DefaultInfo].files.to_list():
        if file.basename == jar_name:
            return file
    return None

def _module(target, attr_name):
    """One merged module's own jar and JPS name.

    `jvm_library` always sets `KtJvmInfo.module_name`, deriving one from the label when the attribute is absent, and so
    does `kt_jvm_library`; a library container does not. So this is also what tells a module from something that only
    looks like one.
    """
    info = target[_KtJvmInfo]
    if not hasattr(info, "module_name") or not info.module_name:
        fail("%s is merged into this jar but is not a module" % target.label, attr = attr_name)
    jar = module_output_jar(target)
    if jar == None:
        fail("%s has a module name ('%s') but produced no output jar" % (target.label, info.module_name), attr = attr_name)
    return struct(jar = jar, name = info.module_name)

def declare_spans(ctx, name):
    """The action's span file, or `None` when the trace flag is off.

    Public because every rule that calls `pack_jar` declares its span file the same way.

    Named after what the caller states rather than after the jar, because two targets may write a jar of one name and a
    target name is unique in its package. `dist trace` joins a span file to an action through the action's primary
    output, so the jar and this file must not disagree about which action wrote them.
    """
    if not ctx.attr._trace_spans[BuildSettingInfo].value:
        return None
    return ctx.actions.declare_file(name + ".spans.json")

# What the scheduler books for one packing action, in CPUs and MiB. A replay of all 3 635 recipes on 2026-09-26 peaked
# at 76 MiB of physical footprint. On Windows the packer reads each source jar into the heap instead of mapping it.
def _packer_resources(os, _inputs_size):
    """One single-threaded packer process."""
    return {"cpu": 1, "memory": 192 if os == "windows" else 96}

def pack_jar(ctx, output, spans, module_jars, library_jars, merged_module_names, mnemonic, progress_message, extra_flags = [], descriptor = None, descriptor_module = None, descriptor_path = "META-INF/plugin.xml", patches = [], extra_files = [], keep_manifest = False, metadata = None, library_rules = {}, library_overlays = {}, main_jar_merge = None):
    """Runs the packer over one jar, for either of this file's two rules and for `dev_plugin.bzl`.

    The rules differ in the jar's identity - its path, its mnemonic and its provider - and in nothing the packer
    sees. So the flag file, the execution contract and the merge order are stated once here. The caller's rule must
    declare `_packer` and `_trace_spans`.

    The packer takes a flag file rather than arguments: a product packs hundreds of jars from thousands of inputs, and
    `--flagfile=` is the only argument it accepts. `output=` starts a group, so the order below is the grammar's own:
    the output, the trace file, the flags of the jar, then the libraries and then the module outputs. Libraries lead
    because that is `buildAsset`'s order, and the packer resolves an entry two sources both offer to the first one.

    An `extra_flags` entry is one line of the flag file, such as `native-lib=jna`.

    The packer keeps the manifest of a module output. A library manifest survives only with `keep-manifest=true`,
    which the caller writes when the library is the one meaningful source of the jar. The packer checks a
    `Boot-Class-Path` of a module manifest against the file name of `output`, so every caller declares the output
    under the name the jar has in the distribution.

    `descriptor` replaces `descriptor_path` in the output of `descriptor_module`. `patches` is a list of
    `struct(path, file)` that replaces more entries of the same module output. Each patch is a `patch=` line before the
    `module=` line of that module, so the packer takes the patch and not the entry of the module output.

    `library_rules` maps the path of a library jar to its `rename=` and `skip=` lines, which follow the `library=` line
    of that jar. `library_overlays` maps the path of a library jar to the overlay of its signed native entries, which
    `library_overlay_aspect` writes. The `overlay=` line follows the rule lines of that jar, and the packer writes the
    overlay entries in place of the jar entries. `main_jar_merge` is the merge of a plugin main jar, `struct(layout, candidates, unused_inputs_list)`:
    the layout file, the `struct(module, jar)` of each content module the jar can merge, and the unused inputs list.
    The packer reads the layout and merges the candidates it names, and the list gives Bazel the other candidates.
    """
    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("--flagfile=%s", use_always = True)
    args.add(output, format = "output=%s")
    if metadata == None:
        metadata = ctx.actions.declare_file(ctx.label.name + ".metadata.json")
    args.add(metadata, format = "metadata-file=%s")

    outputs = [output, metadata]
    if spans:
        # Inside the flag file, as a `trace-file=` line, because the action passes only `--flagfile=`. Every other
        # producer of these span files takes a `--trace-file=` argument instead. It follows `output=`, because the
        # grammar takes that line first.
        #
        # The `File`, not `spans.path`: this argument travels in a param file that output path mapping may rewrite, and
        # only the `File` form is rewritten with it. `intellij_dist.bzl`'s `_declare_spans` passes the string,
        # because there the argument sits on a local-exec command line among neighbours that all pass strings.
        args.add(spans, format = "trace-file=%s")

        # Appended, never prepended: the jar stays this action's primary output, which is both its identity in a Bazel
        # profile and the key `dist trace` joins this file by.
        outputs.append(spans)
    merge_inputs = []
    if main_jar_merge != None:
        args.add(main_jar_merge.layout, format = "main-jar-layout=%s")
        args.add(main_jar_merge.unused_inputs_list, format = "unused-inputs-list=%s")
        for candidate in main_jar_merge.candidates:
            args.add(candidate.jar, format = "merge-candidate=" + candidate.module + "=%s")
        merge_inputs = [main_jar_merge.layout] + [candidate.jar for candidate in main_jar_merge.candidates]
        outputs.append(main_jar_merge.unused_inputs_list)

    if keep_manifest or (descriptor == None and _keep_manifest(library_jars, merged_module_names)):
        args.add("keep-manifest=true")
    args.add_all(extra_flags)

    for extra_file in extra_files:
        args.add(extra_file.file, format = "file=" + extra_file.path + "=%s")

    # Files, not `.path` strings, so path mapping can rewrite them. The module outputs come first and the libraries
    # after them, as `JarPackager` orders the same jar, so the module descriptor is the first entry.
    patch_files = ([struct(path = descriptor_path, file = descriptor)] if descriptor != None else []) + patches
    if patch_files and descriptor_module not in merged_module_names:
        fail("%s: the patched module '%s' is not merged into the jar" % (ctx.label, descriptor_module))
    for module_name, module_jar in zip(merged_module_names, module_jars):
        if module_name == descriptor_module:
            for patch in patch_files:
                args.add(patch.file, format = "patch=" + patch.path + "=%s")
        args.add(module_jar, format = "module=%s")
    overlay_files = []
    if library_rules or library_overlays:
        for jar in library_jars:
            args.add(jar, format = "library=%s")
            args.add_all(list(library_rules.get(jar.path, ())))
            overlay = library_overlays.get(jar.path)
            if overlay != None:
                args.add(overlay, format = "overlay=%s")
                overlay_files.append(overlay)
    else:
        args.add_all(library_jars, format_each = "library=%s")

    ctx.actions.run(
        # The mnemonic selects a strategy or an execution-info override for every pack action that carries it. Three
        # producers share `PackContentModuleJar`: the content-module jar, the platform jar and the unsigned native tree of
        # the native files tool. So one override reaches all three. `common.bazelrc` keeps `PackContentModuleJar` and
        # `PackPluginJar` out of the remote cache in a local build, and CI reads and writes them there.
        # `build/openspec/specs/cache/spec.md` states the policy.
        mnemonic = mnemonic,
        inputs = depset(library_jars + overlay_files + module_jars + [patch.file for patch in patch_files] + [extra_file.file for extra_file in extra_files] + merge_inputs),
        outputs = outputs,
        unused_inputs_list = main_jar_merge.unused_inputs_list if main_jar_merge != None else None,
        executable = ctx.executable._packer,
        tools = dist_tool_inputs(ctx.attr._packer),
        # One process per action, not a persistent worker: the memory of each action is freed when it exits, and
        # `resource_set` states it to the scheduler. See decision 2026-11-19-ci-packs-use-the-remote-cache. The action reads only its declared inputs and writes
        # only its declared outputs, so a local build skips the sandbox. `--config=ci` removes `no-sandbox` and checks it.
        execution_requirements = {"no-sandbox": "1"},
        resource_set = _packer_resources,
        arguments = [args],
        progress_message = progress_message,
    )
    return metadata

# The private names this file's own rules call.
_library_entries = library_entries
_merge_order_jars = merge_order_jars
_declare_spans = declare_spans
_pack = pack_jar

# The tree's base name. The packer writes the tree's inventory under this key, and the packed-jars component's
# catalogue names the tree by it. So the two spell it once, here.
_NATIVE_TREE_NAME = "native"

def _natives(ctx):
    """The natives mode as `struct(lib, lib_dir)`, or `None` when both attributes are empty.

    Both or none. The library's name finds the native files, and the `lib/` subdirectory receives them. One without the
    other would place nothing or place it nowhere, so it is refused rather than guessed at. The directory is one name,
    with no separator and no relative element, because the composer places the tree under `lib/<name>/`.
    """
    lib = ctx.attr.native_lib
    lib_dir = ctx.attr.native_lib_dir
    if not lib and not lib_dir:
        return None
    if not lib or not lib_dir:
        fail("natives mode needs both native_lib and native_lib_dir", attr = "native_lib" if not lib else "native_lib_dir")
    if "/" in lib_dir or lib_dir == "." or lib_dir == "..":
        fail("'%s' is not one directory name under `lib/`" % lib_dir, attr = "native_lib_dir")
    return struct(lib = lib, lib_dir = lib_dir)

def _lib_name_from_file(file_name):
    """`nativelib::lib_name_from_file`: the Maven artifact name before the first dash-separated part that has a dot."""
    parts = []
    for part in file_name.split("-"):
        if "." in part:
            break
        parts.append(part)
    return "-".join(parts)

def _native_library(natives, library_jars):
    """The one library jar of the native library, by the Maven artifact name of its file name.

    Zero or two are refused: with zero, the tree has no source, and with two, the natives of one library would come from
    two jars.
    """
    jars = [jar for jar in library_jars if _lib_name_from_file(jar.basename) == natives.lib]
    if len(jars) != 1:
        fail("the native library '%s' needs one library jar, and the libraries give %s" % (natives.lib, [jar.basename for jar in jars]), attr = "native_lib")
    return jars[0]

def _native_trees(ctx, natives, library_jars):
    """Declares the native tree of each `HOST_PLATFORMS` token, one action per platform.

    One action per platform, not one for all: a consumer builds the tree of its own platform only. The native files tool
    reads the jar of the native library alone, so neither a module edit nor another library rebuilds the trees.

    With the signing of `native_files_signing.bzl` on, the tool signs the files of a macOS and a Windows tree, and of
    each tree of async-profiler, in the action `SignNativeFiles`. A validation action checks the signatures of each
    signed tree.

    Returns:
        `struct(trees, checks)`: the tree of each platform, and the stamps of the checks.
    """
    library = _native_library(natives, library_jars)
    trees = {}
    checks = []
    for platform in HOST_PLATFORMS:
        prefix = ctx.label.name + ".native_" + platform
        tree = ctx.actions.declare_directory(prefix + "/" + _NATIVE_TREE_NAME)
        metadata = ctx.actions.declare_file(prefix + ".metadata.json")
        signed_files = None
        args = ctx.actions.args()
        args.add(library, format = "--library=%s")
        args.add(natives.lib, format = "--native-lib=%s")
        args.add(platform, format = "--platform=%s")

        # `add_all` without directory expansion, because `add` refuses a directory: the option names the tree itself,
        # not its members, and the tool writes them.
        args.add_all([tree], format_each = "--tree=%s", expand_directories = False)
        args.add(metadata, format = "--metadata-file=%s")
        signing = native_files_signing_for(ctx, platform, natives.lib)
        if signing:
            signed_files = ctx.actions.declare_file(prefix + ".signed_files.txt")
            add_signing_arguments(args, signing, signed_files)
        tools = dist_tool_inputs(ctx.attr._native_files)
        ctx.actions.run(
            # Unsigned, the mnemonic of the packer, so the strategy and the cache policy of `PackContentModuleJar` reach
            # the tree too. Signed, a mnemonic of its own, whose output the remote cache keeps.
            # `build/openspec/specs/cache/spec.md` states the policy.
            mnemonic = "SignNativeFiles" if signing else "PackContentModuleJar",
            inputs = depset([library], transitive = [signing.inputs] if signing else []),
            outputs = [tree, metadata, signed_files] if signing else [tree, metadata],
            executable = ctx.executable._native_files,
            tools = tools,
            # The action reads only its declared input and writes only its declared outputs, as a packing action does.
            # A signing action also reads the credentials file and the network.
            execution_requirements = SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS if signing else {"no-sandbox": "1"},
            arguments = [args],
            progress_message = ("Selecting and signing the %s natives of %%{label}" if signing else "Selecting the %s natives of %%{label}") % platform,
        )
        trees[platform] = struct(tree = tree, metadata = metadata)
        if signing:
            checks.append(check_native_files_signatures(
                ctx,
                signing,
                prefix + ".signatures",
                [struct(output = tree, signed_files = signed_files)],
                ctx.executable._native_files,
                tools,
            ))
    return struct(trees = trees, checks = checks)

def _maybe_merge_kotlin_classes(ctx, merged_targets, merged, stem = None):
    """Runs the deterministic per-outer-class Kotlin horizontal class merger when `merge_kotlin_classes` is enabled."""
    if not ctx.attr._merge_kotlin_classes[BuildSettingInfo].value:
        return [module.jar for module in merged]
    if len(merged_targets) != len(merged):
        fail("merged_targets and merged lengths differ: %d != %d" % (len(merged_targets), len(merged)))
    prefix = stem if stem != None else ctx.label.name
    result = []
    for target, module in zip(merged_targets, merged):
        merged_jar = ctx.actions.declare_file(prefix + ".merged/" + module.name + ".jar")
        base_args = ctx.actions.args()
        base_args.add(module.jar)
        base_args.add(merged_jar)
        arguments = [base_args]
        if JavaInfo in target:
            cp_jars = target[JavaInfo].transitive_compile_time_jars
            cp_args = ctx.actions.args()
            cp_args.use_param_file("--classpath-file=%s", use_always = True)
            cp_args.set_param_file_format("multiline")
            cp_args.add_all(cp_jars)
            arguments.append(cp_args)
            inputs = depset([module.jar], transitive = [cp_jars])
        else:
            inputs = depset([module.jar])
        ctx.actions.run(
            mnemonic = "MergeKotlinClasses",
            inputs = inputs,
            outputs = [merged_jar],
            executable = ctx.executable._kotlin_class_merger,
            arguments = arguments,
            progress_message = "Merging Kotlin synthetic classes in %{input}",
        )
        result.append(merged_jar)
    return result

def _content_module_jar_impl(ctx):
    merged_targets = list(ctx.attr.modules_before) + [ctx.attr.module] + list(ctx.attr.modules_after)
    before = [_module(target, "modules_before") for target in ctx.attr.modules_before]
    owner = _module(ctx.attr.module, "module")
    after = [_module(target, "modules_after") for target in ctx.attr.modules_after]
    merged = before + [owner] + after

    module_name = owner.name
    module_jars = [module.jar for module in merged]
    packed_module_jars = _maybe_merge_kotlin_classes(ctx, merged_targets, merged)
    merged_module_names = [module.name for module in merged]

    library_entries = _library_entries(ctx)
    library_jars = _merge_order_jars(library_entries)
    natives = _natives(ctx)
    overlays = library_overlays(ctx.label, ctx.attr.libraries, library_jars, _native_library(natives, library_jars) if natives else None)

    # The jar is written under its distribution name, so the packer checks a `Boot-Class-Path` against the file name. The
    # plan files and the plugin chain name the jar by the label of this target, whose `DefaultInfo` it is.
    output = ctx.actions.declare_file(ctx.label.name + "/" + module_name + ".jar")
    spans = _declare_spans(ctx, ctx.label.name + ".production")
    metadata = _pack(
        ctx,
        output = output,
        spans = spans,
        metadata = ctx.actions.declare_file(ctx.label.name + "/" + module_name + ".metadata.json"),
        module_jars = packed_module_jars,
        library_jars = library_jars,
        merged_module_names = merged_module_names,
        mnemonic = "PackContentModuleJar",
        progress_message = "Packing distribution jar of %{label}",
        extra_flags = ["merge-entities=true"] + (["native-lib=" + natives.lib] if natives else []),
        descriptor = ctx.file.descriptor,
        descriptor_module = module_name,
        descriptor_path = ctx.attr.descriptor_path,
        library_overlays = overlays.files,
    )
    natives_result = _native_trees(ctx, natives, library_jars) if natives else struct(trees = {}, checks = [])
    native_trees = natives_result.trees
    return [
        DefaultInfo(files = depset([output])),
        # Deliberately not a field of `ContentModuleJarInfo`: everything in that provider is read to *declare* something,
        # and a span file must never be declared. The group is here for symmetry and for an explicit request; a dist
        # build needs neither, because the jar and its spans are outputs of the same action and Bazel writes both.
        OutputGroupInfo(
            trace_spans = depset([spans] if spans else []),
            file_metadata = depset([metadata]),
            _validation = depset(natives_result.checks + overlays.checks),
            **{
                "native_tree_" + platform: depset([native.tree, native.metadata])
                for platform, native in native_trees.items()
            }
        ),
        ContentModuleJarInfo(
            jar = output,
            metadata = metadata,
            module_name = module_name,
            relative_path = module_name + ".jar",
            member_jars = tuple(module_jars),
            member_modules = tuple(merged_module_names),
            library_jars = tuple(library_entries),
            native_lib_dir = natives.lib_dir if natives else "",
            native_trees = native_trees,
            runtime_facts = runtime_facts(merged_targets, "module"),
        ),
    ]

_content_module_jar = rule(
    doc = """Packs one content module's `lib/` jar of a platform distribution.

One `PackContentModuleJar` action writes `<target>/<module>.jar` and `<target>/<module>.metadata.json`. The jar is
`DefaultInfo`, and the plan files and the plugin chain name it by that label. The destination `<module>.jar` travels
in `ContentModuleJarInfo.relative_path`, and the file carries the same name. The action merges the entity lists of its
sources.

With `native_lib` and `native_lib_dir` set, the jar leaves the native entries of that native library out, and one
action per `HOST_PLATFORMS` token writes the platform's native files into `<target>.native_<platform>/native`. A consumer
places the tree of its platform under `lib/<native_lib_dir>/`, the way `JarPackager` extracts the natives.""",
    implementation = _content_module_jar_impl,
    attrs = {
        "module": attr.label(
            doc = """The module this jar belongs to: it is named `<module_name>.jar` and its output is merged in place.

A label rather than a name, so the jar's name, its own output and the significant-source count all come off one
attribute. `KtJvmInfo.module_name` is what carries the name, which both the JPS and the `kt_jvm_library` backend set.""",
            mandatory = True,
            providers = [_KtJvmInfo],
            aspects = [ij_plugin_mode_reach_aspect],
        ),
        "modules_before": attr.label_list(
            doc = "Modules whose output is merged before the owner's own, in merge order.",
            providers = [_KtJvmInfo],
            aspects = [ij_plugin_mode_reach_aspect],
        ),
        "modules_after": attr.label_list(
            doc = "Modules whose output is merged after the owner's own, in merge order.",
            providers = [_KtJvmInfo],
            aspects = [ij_plugin_mode_reach_aspect],
        ),
        "libraries": attr.label_list(
            doc = """Libraries merged into the jar, in merge order.

Each is the target that groups a library's jars - the `jvm_import`, `java_library` or `java_import` the module already
names in its `deps`/`runtime_deps`/`exports` - and the rule expands it to those jars. A target rather than a jar file so
that the label carries no version: a library version bump rewrites the jar file names, and a per-jar label would strand
every `BUILD.bazel` that named one.

The libraries precede every module output, and the order within decides which copy of an entry two libraries both carry
ends up in the jar.""",
            providers = [[JavaInfo]],
            # The jar is the same for each target platform, as in `packed_deps`. So each consumer reaches one
            # configured library target, and one `SignNativeFiles` action signs the jar for all of them.
            cfg = _jvm_platform_transition,
            aspects = [library_overlay_aspect, maven_jars_aspect],
        ),
        "descriptor": attr.label(
            doc = "The product descriptor that replaces `META-INF/plugin.xml` in the owner module output.",
            allow_single_file = True,
        ),
        "descriptor_path": attr.string(
            doc = "The path of the product descriptor in the owner module output.",
            default = "META-INF/plugin.xml",
        ),
        "native_lib": attr.string(
            doc = "The Maven artifact name of the native library whose native files the jar leaves out, such as `jna`. Empty means no natives mode.",
        ),
        "native_lib_dir": attr.string(
            doc = "The `lib/` subdirectory that receives the native tree, `presignedNativeLibs[native_lib]`. One directory name, no `/`.",
        ),
        "_packer": attr.label(
            default = "//platform/build-scripts/bazel-rules:content_module_packer",
            executable = True,
            cfg = "exec",
        ),
        "_native_files": attr.label(
            default = "//platform/build-scripts/bazel-rules:native_files",
            executable = True,
            cfg = "exec",
        ),
        # Whether to declare a span output per packed jar. Off by default and off means absent - see the flag's own
        # comment in this package's `BUILD.bazel`.
        "_trace_spans": attr.label(
            default = "//platform/build-scripts/bazel-rules:trace_spans",
            providers = [BuildSettingInfo],
        ),
        "_merge_kotlin_classes": attr.label(
            default = "//platform/build-scripts/bazel-rules:merge_kotlin_classes",
            providers = [BuildSettingInfo],
        ),
        "_kotlin_class_merger": attr.label(
            default = "//platform/build-scripts/bazel-rules/kotlin-class-merger:kotlin_class_merger",
            executable = True,
            cfg = "exec",
        ),
    } | NATIVE_FILES_SIGNING_ATTRS,
)

def _relative_output_file(ctx):
    """The jar's `lib/`-relative destination, refused rather than repaired when it cannot be one.

    Four shapes a generator can produce that would silently place a jar somewhere else, and every one of them is cheaper
    to refuse here than to find in a distribution: an absolute path, a `..` element, a `lib/` prefix on a token that is
    already `lib/`-relative, and a name that is not a jar at all.
    """
    path = ctx.attr.relative_output_file
    if not path.endswith(".jar"):
        fail("'%s' is not a jar name" % path, attr = "relative_output_file")
    if path.startswith("/"):
        fail("'%s' is absolute; state the path relative to the plugin's own `lib/`" % path, attr = "relative_output_file")
    if path.startswith("lib/"):
        fail("'%s' is already relative to the plugin's `lib/`, so it states no `lib/` itself" % path, attr = "relative_output_file")
    for element in path.split("/"):
        if element == "" or element == "." or element == "..":
            fail("'%s' holds an empty or relative path element" % path, attr = "relative_output_file")
    return path

DistPlatformJarInfo = provider(
    fields = {
        "jar": "The packed `File`.",
        "metadata": "The file hash metadata from the same packing action.",
        # The jar's own file name says where the jar goes only while every destination is flat. A platform jar can name
        # a subdirectory of the plugin's `lib/`, so the destination travels with the jar. The consumers that place it
        # and the component that stops packing it must agree on `ext/platform-main.jar`, not on `platform-main.jar`.
        "relative_path": "string: the jar's destination, relative to the plugin's own `lib/`.",
        "member_jars": "tuple of File: the own jar of every merged module.",
        "member_modules": "tuple of string: the same members by JPS module name.",
        "library_jars": "tuple of struct(label, jars, maven): the merged libraries, one entry per container.",
        "runtime_facts": "struct(modules, libraries): the runtime module facts of the merged modules, see `runtime_facts`.",
    },
)

def _patches(ctx, members):
    """The `patches` attribute as `struct(path, file)` entries, and the member module they replace entries of."""
    patches = []
    for target, path in ctx.attr.patches.items():
        files = target.files.to_list()
        if len(files) != 1:
            fail("%s provides %d files. A patch must provide one" % (target.label, len(files)), attr = "patches")
        patches.append(struct(path = path, file = files[0]))
    if not patches:
        return struct(patches = [], module = None)
    module = ctx.attr.patched_module or (members[0].name if members else "")
    if module not in [member.name for member in members]:
        fail("the patched module '%s' is not a member of the jar" % module, attr = "patched_module")
    return struct(patches = patches, module = module)

def _dist_platform_jar_impl(ctx):
    members = [_module(target, "modules") for target in ctx.attr.modules]
    destination = _relative_output_file(ctx)
    libraries = _library_entries(ctx)
    if not members and not libraries:
        fail("a platform jar merges at least one module or library", attr = "modules")
    patches = _patches(ctx, members)
    library_jars = _merge_order_jars(libraries)
    overlays = library_overlays(ctx.label, ctx.attr.libraries, library_jars)
    output = ctx.actions.declare_file(ctx.label.name + "/" + destination)
    spans = _declare_spans(ctx, ctx.label.name)
    metadata = _pack(
        ctx,
        output = output,
        spans = spans,
        module_jars = [member.jar for member in members],
        library_jars = library_jars,
        merged_module_names = [member.name for member in members],
        mnemonic = "PackContentModuleJar",
        progress_message = "Packing the platform jar of %{label}",
        # A residual jar with a module member carries no native file: a module with a native library packs as a
        # `content_module_jar`. A library-only jar keeps the native files of its libraries, as `JarPackager` does for a
        # library that the layout places.
        extra_flags = ["merge-entities=true"] + (["reject-native-entries=true"] if members else []),
        descriptor_module = patches.module,
        patches = patches.patches,
        library_overlays = overlays.files,
    )
    return [
        DefaultInfo(files = depset([output])),
        OutputGroupInfo(trace_spans = depset([spans] if spans else []), file_metadata = depset([metadata]), _validation = depset(overlays.checks)),
        DistPlatformJarInfo(
            jar = output,
            metadata = metadata,
            relative_path = destination,
            member_jars = tuple([member.jar for member in members]),
            member_modules = tuple([member.name for member in members]),
            library_jars = tuple(libraries),
            runtime_facts = runtime_facts(ctx.attr.modules, "modules"),
        ),
    ]

dist_platform_jar = rule(
    doc = """Packs one generated residual platform jar of the distribution.

One `PackContentModuleJar` action writes the jar at `<target>/<relative_output_file>` and its metadata. A jar with a
module member holds no native file. A library-only jar merges no module and keeps the native files of its libraries. The
application-info module jar replaces two entries of the module output with `patches`: the product descriptor and the
stamped application info.""",
    implementation = _dist_platform_jar_impl,
    attrs = {
        "relative_output_file": attr.string(mandatory = True),
        "modules": attr.label_list(providers = [_KtJvmInfo], aspects = [ij_plugin_mode_reach_aspect], doc = "The merged modules. Empty for a library-only jar."),
        "libraries": attr.label_list(providers = [[JavaInfo]], cfg = _jvm_platform_transition, aspects = [library_overlay_aspect, maven_jars_aspect]),
        "patches": attr.label_keyed_string_dict(
            allow_files = True,
            doc = "Files that replace entries of the module output, keyed by target and valued by the entry path.",
        ),
        "patched_module": attr.string(
            doc = "The JPS name of the member whose output `patches` replaces entries of. Empty for the first member.",
        ),
        "_packer": attr.label(default = "//platform/build-scripts/bazel-rules:content_module_packer", executable = True, cfg = "exec"),
        "_trace_spans": attr.label(default = ":trace_spans", providers = [BuildSettingInfo]),
    },
)

def _content_module_jar_aspect_impl(target, ctx):
    if ContentModuleJarInfo in target or DistPlatformJarInfo in target:
        return []
    if _KtJvmInfo not in target:
        return []
    owner = _module(target, "module")
    module_name = owner.name
    module_jars = [owner.jar]
    stem = ctx.label.name + "_content_module_jar"
    packed_module_jars = _maybe_merge_kotlin_classes(ctx, [target], [owner], stem = stem)
    merged_module_names = [module_name]
    output = ctx.actions.declare_file(stem + "/" + module_name + ".jar")
    spans = _declare_spans(ctx, stem + ".production")
    metadata = _pack(
        ctx,
        output = output,
        spans = spans,
        metadata = ctx.actions.declare_file(stem + "/" + module_name + ".metadata.json"),
        module_jars = packed_module_jars,
        library_jars = [],
        merged_module_names = merged_module_names,
        mnemonic = "PackContentModuleJar",
        progress_message = "Packing distribution jar of %{label}",
        extra_flags = ["merge-entities=true"],
    )
    return [
        OutputGroupInfo(
            trace_spans = depset([spans] if spans else []),
            file_metadata = depset([metadata]),
        ),
        ContentModuleJarInfo(
            jar = output,
            metadata = metadata,
            module_name = module_name,
            relative_path = module_name + ".jar",
            member_jars = tuple(module_jars),
            member_modules = tuple(merged_module_names),
            library_jars = (),
            native_lib_dir = "",
            native_trees = {},
            runtime_facts = runtime_facts([target], "module"),
        ),
    ]

content_module_jar_aspect = aspect(
    doc = """Packs a trivial `lib/<module>.jar` directly on a module target without an explicit `content_module_jar`.

Skips targets that already provide `ContentModuleJarInfo` or `DistPlatformJarInfo`. For a target providing `KtJvmInfo`,
runs the same `PackContentModuleJar` action as `content_module_jar(module = ...)` and provides `ContentModuleJarInfo`.""",
    implementation = _content_module_jar_aspect_impl,
    requires = [ij_plugin_mode_reach_aspect],
    attrs = {
        "_packer": attr.label(
            default = "//platform/build-scripts/bazel-rules:content_module_packer",
            executable = True,
            cfg = "exec",
        ),
        "_trace_spans": attr.label(
            default = "//platform/build-scripts/bazel-rules:trace_spans",
            providers = [BuildSettingInfo],
        ),
        "_merge_kotlin_classes": attr.label(
            default = "//platform/build-scripts/bazel-rules:merge_kotlin_classes",
            providers = [BuildSettingInfo],
        ),
        "_kotlin_class_merger": attr.label(
            default = "//platform/build-scripts/bazel-rules/kotlin-class-merger:kotlin_class_merger",
            executable = True,
            cfg = "exec",
        ),
    },
)

def content_module_jar_target_name(module):
    """The packing target's name, from the owner's label - `":core-impl"` gives `"core-impl_content_module_jar"`.

    Public because generated product content refers to this target by label.
    """
    return module.rpartition(":")[2] + "_content_module_jar"

def content_module_jar(module, name = None, tags = [], visibility = ["//visibility:public"], **kwargs):
    """Packs one content module's `lib/` jar, as a target excluded from wildcard builds.

    Two things the macro derives rather than have them restated 2 524 times over. `name` comes from `module`, the way
    `dist_plugin_descriptor` derives its own from `main_module`; and `manual` is added, because the jar is this
    target's `DefaultInfo` and `bazel build //...` would otherwise pack all of them. Under the attribute form the jar sat
    in an output group and a wildcard build packed nothing; `manual` is what keeps that exactly true. Explicit labels and
    `bazel query` still see these targets, which is all the distribution needs.

    Args:
        module: the module whose jar this is - see the rule's own `module`.
        tags: extra tags. `manual` is added.
        visibility: public by default. A generated component can use a target from another package.
        **kwargs: see `_content_module_jar`.
    """
    _content_module_jar(
        name = name or content_module_jar_target_name(module),
        module = module,
        tags = tags + ["manual"],
        visibility = visibility,
        **kwargs
    )
