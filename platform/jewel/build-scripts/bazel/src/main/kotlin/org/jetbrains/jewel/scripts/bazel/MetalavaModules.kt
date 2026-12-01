@file:Suppress("IO_FILE_USAGE")

package org.jetbrains.jewel.scripts.bazel

import java.io.File

/** The directory of a module that holds its Metalava API dumps and baselines. */
internal const val METALAVA_DIRECTORY_NAME = "metalava"

/**
 * A Jewel module with Metalava API dumps, and the inputs that Metalava needs to read the API of the module.
 *
 * @property name The name of the module directory. It is the prefix of each dump file of the module.
 * @property directory The directory of the module.
 * @property sourceRoots The roots of the package hierarchy of the sources that the library target of the module
 *   compiles.
 * @property classpath The jars that the library target compiles against, without the jars of that target.
 */
internal class MetalavaModule(
    val name: String,
    val directory: File,
    val sourceRoots: List<File>,
    val classpath: List<File>,
)

/**
 * The Jewel modules with Metalava API dumps, as paths relative to the Jewel root, in the order of the checks.
 *
 * The commands check a module only when it is in this list. A run for all modules fails when a module of the list has
 * no `metalava` directory, or when a directory outside the list has one. To add a module, add its path here, then run
 * `update --module <path>`.
 */
internal val METALAVA_MODULE_PATHS: List<String> =
    listOf(
        "decorated-window",
        "foundation",
        "ide-laf-bridge",
        "int-ui/int-ui-decorated-window",
        "int-ui/int-ui-standalone",
        "markdown/core",
        "markdown/extensions/autolink",
        "markdown/extensions/front-matter",
        "markdown/extensions/gfm-alerts",
        "markdown/extensions/gfm-strikethrough",
        "markdown/extensions/gfm-tables",
        "markdown/extensions/images",
        "markdown/ide-laf-bridge-styling",
        "markdown/int-ui-standalone-styling",
        "ui",
    )

private const val MODULE_LIST_HINT = "The list is METALAVA_MODULE_PATHS in MetalavaModules.kt."

// A walk for module directories does not enter these. None of them holds a module, and `build` holds a `metalava`
// reports directory that is not a module.
private val NOT_MODULE_DIRECTORIES = setOf("build", "buildSrc", "generated", "out", "src", METALAVA_DIRECTORY_NAME)

/** Finds each directory under [jewelRoot] that has a `metalava` directory, in a stable order. */
internal fun findMetalavaModuleDirectories(jewelRoot: File): List<File> =
    jewelRoot
        .walkTopDown()
        .onEnter { it == jewelRoot || (it.name !in NOT_MODULE_DIRECTORIES && !it.name.startsWith(".")) }
        .filter { it.isDirectory && File(it, METALAVA_DIRECTORY_NAME).isDirectory }
        .sortedBy { it.relativeTo(jewelRoot).invariantSeparatorsPath }
        .toList()

/**
 * Turns the value of `--module` into a module path relative to the Jewel root.
 *
 * It accepts the Gradle project path (`:markdown:core`, `markdown:core`) and the directory path (`markdown/core`).
 */
internal fun normalizeModulePath(module: String): String = module.trim().replace(':', '/').replace('\\', '/').trim('/')

/**
 * Returns the directory of the module that [module] names, or the directories of all of [modulePaths] when [module] is
 * `null`. Fails when [modulePaths] and the `metalava` directories under [jewelRoot] do not agree.
 *
 * Without [module], each module of [modulePaths] must have a `metalava` directory, and no other directory can have one.
 * With [module], only that module is checked: it must be in [modulePaths] and have a `metalava` directory.
 *
 * @param allowMissingDumps With [module], accepts a module that has a directory but no `metalava` directory. The
 *   `update` command sets it, so that it can write the first dumps of a new module.
 */
internal fun selectModuleDirectories(
    jewelRoot: File,
    module: String?,
    allowMissingDumps: Boolean = false,
    modulePaths: List<String> = METALAVA_MODULE_PATHS,
): List<File> {
    check(modulePaths.isNotEmpty()) { "The list of modules with Metalava API dumps is empty. $MODULE_LIST_HINT" }

    if (module == null) {
        val foundPaths =
            findMetalavaModuleDirectories(jewelRoot).map { it.relativeTo(jewelRoot).invariantSeparatorsPath }
        val withoutDumps = modulePaths - foundPaths.toSet()
        val notListed = foundPaths - modulePaths.toSet()
        check(withoutDumps.isEmpty() && notListed.isEmpty()) {
            buildString {
                appendLine("The list of modules with Metalava API dumps does not match the `metalava` directories.")
                if (withoutDumps.isNotEmpty()) {
                    appendLine("In the list, but without a `metalava` directory: ${withoutDumps.joinToString(", ")}")
                }
                if (notListed.isNotEmpty()) {
                    appendLine("With a `metalava` directory, but not in the list: ${notListed.joinToString(", ")}")
                }
                append(MODULE_LIST_HINT)
            }
        }
        return modulePaths.map { File(jewelRoot, it) }
    }

    val wanted = normalizeModulePath(module)
    check(wanted in modulePaths) {
        "The module '$wanted' is not in the list of modules with Metalava API dumps. $MODULE_LIST_HINT " +
            "The modules are: ${modulePaths.joinToString(", ")}"
    }
    val directory = File(jewelRoot, wanted)
    if (allowMissingDumps) {
        check(directory.isDirectory) { "The module '$wanted' has no directory at ${directory.absolutePath}." }
    } else {
        check(File(directory, METALAVA_DIRECTORY_NAME).isDirectory) {
            "The module '$wanted' has no `metalava` directory. " +
                "For a new module, run `update --module $wanted` to write its first API dumps."
        }
    }
    return listOf(directory)
}

/**
 * Reads from Bazel the target, the source roots and the classpath of each of [moduleDirectories].
 *
 * It builds the targets first. `query` and `cquery` run no build action, so without a build the classpath can name a
 * jar that does not exist or that is old. The build downloads all outputs: by default Bazel leaves a jar in its cache
 * when no local action needs the file, and Metalava needs every jar of the classpath on disk.
 */
internal fun resolveMetalavaModules(
    moduleDirectories: List<File>,
    workspaceDir: File,
    bazel: BazelCommand,
): List<MetalavaModule> {
    if (moduleDirectories.isEmpty()) return emptyList()

    val packages = moduleDirectories.associateBy { "//" + it.relativeTo(workspaceDir).invariantSeparatorsPath }
    val targetByPackage = parseLibraryTargets(bazel("query", libraryTargetsQuery(packages.keys)), packages.keys)
    val targets = targetByPackage.values.toTypedArray()

    bazel("build", "--remote_download_outputs=all", *targets)

    val outputRoots = readBazelOutputRoots(bazel)
    val classpathByTarget =
        parseClasspaths(
            bazel("cquery", targets.joinToString(" + "), "--output=starlark", "--starlark:expr=$CLASSPATH_EXPRESSION")
        )
    val sourcesByPackage =
        parseSourceFiles(bazel("query", "labels(srcs, ${targets.joinToString(" + ")})"), workspaceDir)

    return packages.map { (packageLabel, directory) ->
        val target = targetByPackage.getValue(packageLabel)
        val classpath = checkNotNull(classpathByTarget[target]) { "Bazel returned no classpath for $target." }
        MetalavaModule(
            name = directory.name,
            directory = directory,
            sourceRoots = findSourceRoots(sourcesByPackage[packageLabel].orEmpty()),
            classpath = classpath.map { File(outputRoots.resolve(it)) },
        )
    }
}

/**
 * The query for the library target of each package: a JVM library rule that is not `testonly`. The test library of a
 * module is in the same package, and it is `testonly`.
 */
internal fun libraryTargetsQuery(packages: Collection<String>): String {
    val allTargets = packages.joinToString(" + ") { "$it:all" }
    return """kind(".*jvm_library.* rule", $allTargets) except attr(testonly, 1, $allTargets)"""
}

/**
 * Maps each package of [packages] to its one library target in [queryOutput]. Fails for a package with none or with
 * more than one.
 */
internal fun parseLibraryTargets(queryOutput: String, packages: Collection<String>): Map<String, String> {
    val targetsByPackage =
        queryOutput.lineSequence().map { it.trim() }.filter { it.startsWith("//") }.groupBy { it.substringBefore(':') }

    return packages.associateWith { packageLabel ->
        val targets = targetsByPackage[packageLabel].orEmpty()
        check(targets.size == 1) {
            "Expected exactly one JVM library target that is not testonly in $packageLabel, but found $targets."
        }
        targets.single()
    }
}

// One line for each target: the label, then the jars that the target compiles against, with tabs between them. The
// jars of the target itself are not in the line, because Metalava reads the module from its sources.
private const val CLASSPATH_EXPRESSION =
    """str(target.label) + "\t" + "\t".join([f.path for f in providers(target)["$JAVA_INFO_KEY"]""" +
        """.transitive_compile_time_jars.to_list() if f.path not in [j.path for o in providers(target)""" +
        """["$JAVA_INFO_KEY"].java_outputs for j in [o.class_jar, o.compile_jar] if j]])"""

/** Maps each target label to its jar paths, from the output of the `cquery` with [CLASSPATH_EXPRESSION]. */
internal fun parseClasspaths(cqueryOutput: String): Map<String, List<String>> =
    cqueryOutput
        .lineSequence()
        .filter { it.isNotBlank() }
        .associate { line ->
            val fields = line.split('\t')
            fields.first().toWorkspaceLabel() to fields.drop(1).filter { it.isNotBlank() }
        }

/**
 * Maps each package label to its source files, from the output of a `labels(srcs, ...)` query.
 *
 * A source file label names its package but not the target that compiles it. Each package here has one library target,
 * so the package is enough.
 */
internal fun parseSourceFiles(queryOutput: String, workspaceDir: File): Map<String, List<File>> =
    queryOutput
        .lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("//") && (it.endsWith(".kt") || it.endsWith(".java")) }
        .groupBy(
            keySelector = { it.substringBefore(':') },
            valueTransform = { File(workspaceDir, it.removePrefix("//").replace(':', '/')) },
        )

// Bazel prints the label of a target of the main repository as `@@//package:name`.
private fun String.toWorkspaceLabel(): String = trimStart('@')

private val PACKAGE_DECLARATION = Regex("""^\s*package\s+([\w.`]+)""", RegexOption.MULTILINE)

/**
 * Finds the roots of the package hierarchy of [sourceFiles], in a stable order.
 *
 * The root of a file is its directory without the directories of its package. Metalava takes source roots, not source
 * files. A file whose directory does not end with its package has no such root, so this fails for it.
 */
internal fun findSourceRoots(sourceFiles: List<File>): List<File> =
    sourceFiles.map { sourceRootOf(it) }.distinct().sortedBy { it.invariantSeparatorsPath }

private fun sourceRootOf(sourceFile: File): File {
    val packageName =
        PACKAGE_DECLARATION.find(sourceFile.readText())?.groupValues?.get(1)?.replace("`", "")
            ?: return sourceFile.parentFile
    val packagePath = packageName.replace('.', '/')
    val directory = sourceFile.parentFile.invariantSeparatorsPath
    check(directory == packagePath || directory.endsWith("/$packagePath")) {
        "The directory of $sourceFile does not match its package '$packageName', so it has no source root."
    }
    return File(directory.removeSuffix(packagePath).trimEnd('/'))
}
