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
internal fun normalizeModulePath(module: String): String =
    module.trim().replace(':', '/').replace('\\', '/').trim('/')

/** Keeps the directories of [moduleDirectories] that [module] names, or all of them when [module] is `null`. */
internal fun selectModuleDirectories(moduleDirectories: List<File>, jewelRoot: File, module: String?): List<File> {
    if (module == null) return moduleDirectories

    val wanted = normalizeModulePath(module)
    val selected = moduleDirectories.filter { it.relativeTo(jewelRoot).invariantSeparatorsPath == wanted }
    check(selected.isNotEmpty()) {
        val known = moduleDirectories.joinToString(", ") { it.relativeTo(jewelRoot).invariantSeparatorsPath }
        "No module with Metalava API dumps at '$wanted'. The modules are: $known"
    }
    return selected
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
// jars of the target are not in the line: Gradle gives Metalava the compile classpath of a module, and that classpath
// does not hold the classes of the module.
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
 * A source file label names its package but not the target that compiles it. Each package here has one library
 * target, so the package is enough.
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
 * The root of a file is its directory without the directories of its package. Metalava takes the roots, not the
 * files, the same as with Gradle. A file whose directory does not end with its package has no such root, so this
 * fails for it.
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
