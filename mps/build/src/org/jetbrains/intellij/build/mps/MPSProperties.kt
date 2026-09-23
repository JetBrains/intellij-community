package org.jetbrains.intellij.build.mps

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.plus
import kotlinx.collections.immutable.toPersistentList
import org.jetbrains.intellij.build.ApplicationInfoProperties
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.jetbrains.intellij.build.CompatibleBuildRange
import org.jetbrains.intellij.build.FileSet
import org.jetbrains.intellij.build.JavaPluginLayout
import org.jetbrains.intellij.build.JetBrainsProductProperties
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LinuxDistributionCustomizer
import org.jetbrains.intellij.build.MacDistributionCustomizer
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.WindowsDistributionCustomizer
import org.jetbrains.intellij.build.impl.BuildUtils.checkedReplace
import org.jetbrains.intellij.build.impl.DescriptorMarker
import org.jetbrains.intellij.build.impl.DescriptorMarkerPatcher
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.PluginVersionEvaluatorResult
import org.jetbrains.intellij.build.productLayout.CommunityModuleSets
import org.jetbrains.intellij.build.productLayout.CommunityProductFragments
import org.jetbrains.intellij.build.productLayout.ProductModulesContentSpec
import org.jetbrains.intellij.build.productLayout.productModules
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.extension

private val javaCompiler: (PlatformLayout) -> Unit = { layout ->
    for (name in listOf(
        "intellij.java.compiler.antTasks",
        "intellij.java.guiForms.compiler",
        "intellij.java.compiler.instrumentationUtil",
        "intellij.java.compiler.instrumentationUtil.java8"
    )) {
        layout.withModule(name, "javac2.jar")
    }
}

class MPSProperties : JetBrainsProductProperties() {

    init {
        platformPrefix = "MPS"
        applicationInfoModule = "intellij.mps.resources"
        scrambleMainJar = false
        /* main module for JetBrains Client isn't available in the intellij-community project,
           so this property is set only when PyCharm Community is built from the intellij-ultimate project. */
        embeddedFrontendRootModule = null
        customCompatibleBuildRange = CompatibleBuildRange.RESTRICTED_TO_SAME_RELEASE

        productLayout.productImplementationModules = listOf(
            "intellij.platform.starter",
            "intellij.idea.community.customization",
            "intellij.java.ide.resources",
            "intellij.platform.buildData",
            "intellij.platform.configurationStore.impl",
            "intellij.platform.diagnostic.startUpPerformanceReporter",
            "intellij.platform.jps.build.javac.rt",
            "intellij.java.compiler.externalJavac",
            "intellij.platform.resources",
            "intellij.platform.resources.en",
            "intellij.platform.ide.codeinsight.inline",
            "intellij.platform.ide.recentProjects",
            "intellij.platform.ide.util.netty",
            "intellij.platform.util.diff",
            "intellij.platform.util.text.matching",
            "intellij.platform.syntax.psi",
            "intellij.json.syntax",
        )

        productLayout.addPlatformSpec(javaCompiler)

        productLayout.bundledPluginModules +=
        sequenceOf(
            "intellij.java.plugin",
            "intellij.java.basic.plugin",
            "intellij.java.ide.customization",
            "intellij.json.plugin",
            "intellij.copyright",
            "intellij.mcpserver.plugin",
            "intellij.properties.plugin",
            "intellij.terminal",
            "intellij.vcs.git",
            "intellij.vcs.github.plugin",
            "intellij.vcs.git.commit.modal",
            //"intellij.ant",
            "intellij.sh.plugin",
            "intellij.markdown.plugin",
            "intellij.mermaid",
            "intellij.yaml.plugin",
            "intellij.grazie",
        )

        // A plugin from intellij-community may refer to some additional modules located in the ultimate
        // part of the project, and they should be skipped while building from intellij-community sources
        productLayout.skipUnresolvedContentModules = true
        productLayout.prepareCustomPluginRepositoryForPublishedPlugins = false
        productLayout.buildAllCompatiblePlugins = false
        productLayout.compatiblePluginsToIgnore = JavaPluginLayout.ALL_MAIN_MODULE_NAMES

        val previousPluginLayouts = productLayout.pluginLayouts
        productLayout.pluginLayouts = lazy {
            val javaLayouts = JavaPluginLayout.javaPluginLayouts(addition = patchPluginXml(), basicAddition = patchJavaBasicPluginXml())
            (previousPluginLayouts.value + javaLayouts).toPersistentList()
        }

        productLayout.addPlatformSpec { layout ->
            val listOf = listOf("intellij.platform.testFramework",
                                "intellij.platform.testFramework.common",
                                "intellij.java.testFramework",
                                "intellij.platform.testFramework.core",
                                "intellij.platform.jps.build.testFramework",
                                "intellij.platform.testFramework.teamCity")
          for (moduleName in listOf) {
              layout.withModule(moduleName, "testFramework.jar")
            }
            // To be used in the app classpath
            layout.withModule("intellij.java.rt", "idea_rt.jar")

            // Contains the expanded plugin.xml inside
            layout.withModule("intellij.mps.resources", "mps-resources.zip")

            layout.withModule("intellij.tools.testsBootstrap")

            layout.excludeFromModule("intellij.platform.testFramework", "mockito-extensions/**")

            layout.withModuleLibrary("ecj", "intellij.java.libraries.eclipse", "lib.jar")
            // the JPS build process reads the library from lib/; the wrapper module itself ships with the aether dependency resolver plugin
            layout.withModuleLibrary("maven-resolver-provider", "intellij.libraries.maven.resolver.provider", "")
        }

        modulesToCompileTests = persistentListOf(
            "intellij.platform.jps.build",
            "intellij.platform.jps.build.tests",
            "intellij.platform.jps.model.tests",
            "intellij.platform.jps.model.serialization.tests")

        buildSourcesArchive = true
    }

    override fun copyAdditionalFiles(targetDir: Path, context: BuildContext) {
        val communityHome = COMMUNITY_ROOT.communityRoot
        FileSet(Path.of("$communityHome/lib/ant")).includeAll().copyToDir(Path.of("$targetDir/lib/ant"))

        // copy binaries
        FileSet(Path.of("$communityHome/bin/linux/")).includeAll().copyToDir(Path.of("$targetDir/bin/linux/"))
        FileSet(Path.of("$communityHome/bin/mac/")).includeAll().copyToDir(Path.of("$targetDir/bin/mac/"))
        FileSet(Path.of("$communityHome/bin/win/")).includeAll().copyToDir(Path.of("$targetDir/bin/win/"))

        // copy Window restarter
        copyFileToDir(NativeBinaryDownloader.getRestarter(context, OsFamily.WINDOWS, JvmArchitecture.x64), Path.of("$targetDir/bin/win/amd64"))
        copyFileToDir(NativeBinaryDownloader.getRestarter(context, OsFamily.WINDOWS, JvmArchitecture.aarch64), Path.of("$targetDir/bin/win/aarch64"))

        copyExecutables(context, targetDir)

        // copy jre version
        FileSet(Path.of("$communityHome/build/dependencies")).include("dependencies.properties").copyToDir(Path.of("$targetDir/build/dependencies/"))

        //for compatibility with users projects which refer to IDEA_HOME/lib/annotations.jar
        File("$targetDir/lib/annotations-java5.jar").renameTo(File("$targetDir/lib/annotations.jar"))

        // scripts needed for mac signing
        FileSet(Path.of("$communityHome/platform/build-scripts/tools/mac/scripts/")).includeAll().copyToDir(Path.of("$targetDir/build/tools/mac/scripts/"))

        generateBuildTxt(context, Path.of("$targetDir/lib"))
    }

    private fun copyExecutables(context: BuildContext, targetDirectory: Path) {
        Files.createDirectories(Path.of("$targetDirectory/build/resources"))
        for (osFamily in OsFamily.ALL) {
            for (arch in JvmArchitecture.entries) {
                val (execPath, _) = NativeBinaryDownloader.getLauncher(context, osFamily, arch)
                var ext = execPath.extension
                ext = if (ext.isEmpty()) "" else ".$ext"
                Files.copy(
                    execPath,
                    Path.of("$targetDirectory/build/resources/$baseFileName-${osFamily.dirName}-${arch.fileSuffix}$ext"),
                    StandardCopyOption.COPY_ATTRIBUTES)
            }
        }
    }

    private fun generateBuildTxt(context: BuildContext, targetDirectory: Path) {
        Files.writeString(targetDirectory.resolve("build.txt"), context.fullBuildNumber)
    }

    override val baseFileName: String
        get() = "mps"

    override val customProductCode: String
        get() = "MPS"

    override fun getProductContentDescriptor(): ProductModulesContentSpec = productModules {
        alias("com.intellij.modules.java-capable")

        include(CommunityProductFragments.platformCoreFragment())

        moduleSet(CommunityModuleSets.ideCommon())
        // the bundled Compose plugin needs the Compose runtime
        moduleSet(CommunityModuleSets.composeRuntime())
        moduleSet(CommunityModuleSets.popups())
        moduleSet(CommunityModuleSets.platformResourceDefaults())

        module("intellij.platform.whatsNew")
        module("intellij.ide.startup.importSettings")
        // the sqlite JDBC driver `importSettings` needs; private, so plugins bundle their own copy of it
        privateModule("intellij.libraries.sqlite")

        // `productImplementationModules` holds `intellij.platform.jps.build.javac.rt`, which depends on this wrapper.
        // The declaration keeps the plugin model the only truth for packaging, so `validateImplicitPlatformModule` passes.
        embeddedModule("intellij.libraries.jps.javac.extension")

        // The platform layout holds `intellij.tools.testsBootstrap`, which depends on these wrappers. The same rule applies.
        embeddedModule("intellij.libraries.hamcrest")
        embeddedModule("intellij.libraries.junit4")
        embeddedModule("intellij.libraries.junit6")
        embeddedModule("intellij.libraries.junit6.jupiter")
        embeddedModule("intellij.libraries.junit6.launcher")
        embeddedModule("intellij.libraries.junit6.vintage")
        embeddedModule("intellij.libraries.opentest4j")

        module("intellij.platform.customization.min")
        module("intellij.idea.customization.base")

        embeddedModule("intellij.idea.community.ide.customization")

      module("intellij.platform.ide.nonModalWelcomeScreen")
      module("intellij.platform.ide.nonModalWelcomeScreen.frontend")
      module("intellij.platform.ide.nonModalWelcomeScreen.backend")
    }

    override fun getSystemSelector(appInfo: ApplicationInfoProperties, buildNumber: String): String {
        return "MPS${appInfo.majorVersion}.${appInfo.minorVersionMainPart}"
    }

    override fun getBaseArtifactName(appInfo: ApplicationInfoProperties, buildNumber: String): String = "platform"

    override fun createWindowsCustomizer(projectHome: Path): WindowsDistributionCustomizer {
        return MPSWindowsDistributionCustomizer(MPSBuilder.MPS_HOME)
    }

    override fun createLinuxCustomizer(projectHome: Path): LinuxDistributionCustomizer? = null

    override fun createMacCustomizer(projectHome: Path): MacDistributionCustomizer? = null

    private class MPSWindowsDistributionCustomizer(projectHome: Path) : WindowsDistributionCustomizer() {
        override val fileAssociations: List<String>
            get() = listOf("mps", "mpsr", "model")

        override val associateIpr: Boolean
            get() = false

        init {
            icoPath = projectHome.resolve("build/resources/mps.ico")
            icoPathForEAP = projectHome.resolve("build/resources/mps.ico")
            // The following properties are required by the build script but are only used when building installers
            // We ignore installer artifacts in Platform builds but set these to reasonable values anyway
            installerImagesPath = projectHome.resolve("build/resources")
        }
    }

    private fun patchPluginXml(): (PluginLayout.PluginLayoutSpec) -> Unit = { spec ->
      setMpsJavaPluginVersion(spec)
      spec.withRawPluginXmlPatcher { text, _ -> replaceJavaPluginTail(text) }
    }

    private fun patchJavaBasicPluginXml(): (PluginLayout.PluginLayoutSpec) -> Unit = { spec ->
      setMpsJavaPluginVersion(spec)
      spec.withRawPluginXmlPatcher(DescriptorMarkerPatcher(javaBasicContentMarkers))
    }
}

/**
 * Gives a plugin of the Java support the MPS version, which marks the plugin as the MPS copy.
 *
 * The MPS version is not SemVer and not the IDE build scheme, so the descriptor version check must not run on it.
 */
private fun setMpsJavaPluginVersion(spec: PluginLayout.PluginLayoutSpec) {
  spec.semanticVersioning = false
  spec.withCustomVersion { _, context ->
    PluginVersionEvaluatorResult(pluginVersion = mpsJavaPluginVersion(context.pluginBuildNumber))
  }
}

/**
 * Gives each content module of `com.intellij.java.basic` an empty descriptor, as the checked-in manifest of the Java plugin
 * does for its modules. MPS then registers no extension of these modules.
 *
 * Each marker states the `<module>` element of the source descriptor. A module that the source descriptor adds keeps its
 * own descriptor, so add a marker for it.
 */
private val javaBasicContentMarkers: List<DescriptorMarker> = listOf(
  emptyContentModuleDescriptor("intellij.java.syntax"),
  emptyContentModuleDescriptor("intellij.java.frontback.psi"),
  emptyContentModuleDescriptor("intellij.java.frontback.psi.impl"),
  emptyContentModuleDescriptor("intellij.java.psi"),
  emptyContentModuleDescriptor("intellij.java.psi.impl"),
  emptyContentModuleDescriptor("intellij.java.frontback.impl"),
  emptyContentModuleDescriptor("intellij.java.basic.frontend", embedded = false),
)

/**
 * Replaces the `<module>` element of [moduleName] with one that has an empty inline descriptor. The build embeds no
 * descriptor into a `<module>` element that has a body.
 */
private fun emptyContentModuleDescriptor(moduleName: String, embedded: Boolean = true): DescriptorMarker {
  val attributes = if (embedded) " loading=\"embedded\"" else ""
  return DescriptorMarker(
    literal = """<module name="$moduleName"$attributes/>""",
    replacement = """<module name="$moduleName"$attributes><![CDATA[<idea-plugin visibility="public"></idea-plugin>]]></module>""",
  )
}

/** `X.Y.Z` becomes `X.100Y.Z-MPS`. */
private fun mpsJavaPluginVersion(ideBuildVersion: String): String {
  return checkedReplace(oldText = ideBuildVersion, regex = """([^.]+)\.([^.]+)\.?(.*)""", newText = "$1.100$2.$3-MPS")
}

/**
 * Replaces the source descriptor from `<content namespace="jetbrains">` to the end with the tail of the checked-in
 * manifest. The tail states every content module with an inline descriptor, so the build embeds nothing into it.
 */
private fun replaceJavaPluginTail(text: String): String {
  val regex = """(?m)(?s)(.*)<content namespace="jetbrains">(.+)</idea-plugin>(\n*)"""
  val patchedManifestContent = MPSProperties::class.java.classLoader.getResourceAsStream("java-impl.jar/META-INF/plugin.xml")?.use {
    it.bufferedReader().readText()
  } ?: throw IllegalStateException("Failed to resolve plugin xml")
  val matchResult = Regex(regex).matchEntire(patchedManifestContent) ?: throw IllegalStateException("Failed to match regex")
  return checkedReplace(
    oldText = text,
    regex = regex,
    newText = """$1<content namespace="jetbrains">${matchResult.groups[2]?.value}</idea-plugin>$3""",
  )
}
