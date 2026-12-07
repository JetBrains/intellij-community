// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.maven.configuration

import com.intellij.maven.testFramework.fixtures.MavenVersionArguments
import com.intellij.maven.testFramework.fixtures.createModulePom
import com.intellij.maven.testFramework.fixtures.createProjectPom
import com.intellij.maven.testFramework.fixtures.importProjectAsync
import com.intellij.maven.testFramework.fixtures.importProjectsAsync
import com.intellij.maven.testFramework.fixtures.setRawPomFile
import com.intellij.maven.testFramework.fixtures.testRootDisposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.modules
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.psi.PsiFile
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.lang.JavaVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.configuration.NotificationMessageCollector
import org.jetbrains.kotlin.idea.configuration.NotificationMessageCollector.Companion.create
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.maven.KotlinMavenImportingTestBase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ArgumentsSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.seconds

@TestApplication
@ParameterizedClass
@ArgumentsSource(MavenVersionArguments::class)
class KotlinJavaMavenConfiguratorCompilerLevelTest(mavenVersion: String, modelVersion: String) :
    KotlinMavenImportingTestBase(mavenVersion, modelVersion, withJdkSources = false) {

    // Kotlin 2.3+ automatically enables extensions, so use 2.2.20 for cases without extensions.
    private val kotlinVersionWithoutExtensions = IdeKotlinVersion.get("2.2.20")

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = [
        "jdk8", "jdk17", "jdk21", "jdk21Release", "jdk26", "jdk27",
        "preserveJvmTarget", "resolveJvmTargetProperty", "preserveUnresolvedJvmTarget"
    ])
    fun `compiler levels from POM`(testName: String) = timeoutRunBlocking(timeout = 30.seconds) {
        val testData = KotlinRoot.DIR.toPath().resolve("maven/tests/testData/configurator/compilerLevel/$testName")
        val pomContent = testData.resolve("pom.xml").readText()
        val jdkVersion = InTextDirectivesUtils.findStringWithPrefixes(pomContent, "// JDK:")!!.toInt()
        val version = IdeKotlinVersion.get(InTextDirectivesUtils.findStringWithPrefixes(pomContent, "// VERSION:")!!)
        maven.setRawPomFile(pomContent)
        maven.importProjectAsync(maven.projectPom)

        val configuredPom = withContext(Dispatchers.EDT) {
            val module = project.modules.first { it.name == "project" }
            setModuleSdk(module, jdkVersion)
            assertEquals(jdkVersion, JavaVersion.tryParse(ModuleRootManager.getInstance(module).sdk?.versionString)?.feature)
            val configured = configureAndGetPomText(module, version)
            assertEquals(configured, configureAndGetPomText(module, version))
            configured
        }

        assertEquals(testData.resolve("pom_after.xml").readText(), configuredPom)
    }

    @Test
    fun `uses release property as Kotlin JVM target`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings("<maven.compiler.release>11</maven.compiler.release>")
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, kotlinVersionWithoutExtensions)

        assertTrue(configuredPom.contains($$"<jvmTarget>${maven.compiler.release}</jvmTarget>"))
    }

    @Test
    fun `resolves referenced release property value when selecting Kotlin JVM target`() = timeoutRunBlocking {
        val properties = $$"<java.version>11</java.version><maven.compiler.release>${java.version}</maven.compiler.release>"
        val pomContent = projectPomWithCompilerSettings(properties)
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, kotlinVersionWithoutExtensions)

        assertTrue(configuredPom.contains($$"<jvmTarget>${maven.compiler.release}</jvmTarget>"))
    }

    @Test
    fun `resolves referenced compiler property when selecting Kotlin JVM target`() = timeoutRunBlocking {
        val properties = $$"<jdk.release>11</jdk.release><maven.compiler.release>${jdk.release}</maven.compiler.release>"
        val pomContent = projectPomWithCompilerSettings(properties)
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, kotlinVersionWithoutExtensions)

        assertTrue(configuredPom.contains($$"<jvmTarget>${maven.compiler.release}</jvmTarget>"))
    }

    @Test
    fun `trims target property before using it as Kotlin JVM target`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings("<maven.compiler.target> 11 </maven.compiler.target>")
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, kotlinVersionWithoutExtensions)

        assertTrue(configuredPom.contains($$"<jvmTarget>${maven.compiler.target}</jvmTarget>"), configuredPom)
    }

    @Test
    fun `release eight keeps SDK default Kotlin JVM target`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings("<maven.compiler.release>8</maven.compiler.release>")
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, kotlinVersionWithoutExtensions)

        assertTrue(configuredPom.contains("<jvmTarget>1.8</jvmTarget>"))
    }

    @Test
    fun `uses release property inherited from parent as Kotlin JVM target`() = timeoutRunBlocking {
        val parentPom = maven.createProjectPom(
            """
            <groupId>org.example</groupId>
            <artifactId>parent</artifactId>
            <version>1.0-SNAPSHOT</version>
            <packaging>pom</packaging>
            <properties><maven.compiler.release>11</maven.compiler.release></properties>
            <modules><module>child</module></modules>
            """.trimIndent()
        )
        val childPom = maven.createModulePom(
            "child", """
            <parent>
                <groupId>org.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0-SNAPSHOT</version>
            </parent>
            <artifactId>child</artifactId>
            ${kotlinPlugin(extensions = false)}
            """.trimIndent()
        )

        maven.importProjectsAsync(parentPom, childPom)
        setModuleSdk(project.modules.first { it.name == "child" }, 17)
        val configuredPom = configureAndGetPomText(
            project.modules.first { it.name == "child" }, kotlinVersionWithoutExtensions
        )

        assertTrue(configuredPom.contains($$"<jvmTarget>${maven.compiler.release}</jvmTarget>"))
    }

    @Test
    fun `does not add Java compiler level when configured JVM target exceeds SDK`() = timeoutRunBlocking {
        val configuredPom = configureProjectAndGetPomText(
            projectPomWithCompilerSettings("", extensions = true, kotlinConfiguration = "<jvmTarget>21</jvmTarget>"), 17
        )

        assertTrue(configuredPom.contains("<jvmTarget>21</jvmTarget>"))
        assertEquals(1, Regex("<jvmTarget>").findAll(configuredPom).count())
        assertCompilerReleaseNotAdded(configuredPom)
    }

    @Test
    fun `keeps configured JVM target unchanged`() = timeoutRunBlocking {
        val configuredPom = configureProjectAndGetPomText(
            projectPomWithCompilerSettings("", kotlinConfiguration = "<jvmTarget>11</jvmTarget>"), 17
        )

        assertTrue(configuredPom.contains("<jvmTarget>11</jvmTarget>"))
        assertEquals(1, Regex("<jvmTarget>").findAll(configuredPom).count())
    }

    @Test
    fun `omits redundant JVM target when Kotlin Maven plugin aligns it`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings(
            "<maven.compiler.target>11</maven.compiler.target>",
            extensions = true,
            pluginVersion = "2.4.0"
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains("<maven.compiler.target>11</maven.compiler.target>"))
        assertFalse(configuredPom.contains("<jvmTarget>"))
    }

    @ParameterizedTest(name = "Kotlin {0}")
    @ValueSource(strings = ["2.4.0", "2.4.0-RC"])
    fun `omits redundant JVM target for global compiler configuration`(version: String) = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerExecutions(
            compilerConfiguration = "<release>11</release>",
            kotlinPlugin = kotlinPluginEntry(extensions = true, pluginVersion = "2.3.10")
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get(version))

        assertTrue(configuredPom.contains("<release>11</release>"))
        assertFalse(configuredPom.contains("<jvmTarget>"))
    }

    @Test
    fun `does not omit JVM target for compiler configuration in execution`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerExecutions(
            compilerExecution("compile", "compile", "<target>11</target>"),
            kotlinPlugin = kotlinPluginEntry(extensions = true, pluginVersion = "2.4.0")
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains("<target>11</target>"))
        // The configurator does not read <executions>, so jvmTarget gets the SDK default.
        assertTrue(configuredPom.contains("<jvmTarget>1.8</jvmTarget>"), configuredPom)
        assertCompilerReleaseNotAdded(configuredPom)
    }

    @Test
    fun `does not omit JVM target for source in global compiler configuration`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerExecutions(
            compilerConfiguration = "<source>11</source>",
            kotlinPlugin = kotlinPluginEntry(extensions = true, pluginVersion = "2.4.0")
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains("<source>11</source>"))
        // The configurator does not read maven.compiler.source, so jvmTarget gets the SDK default.
        assertTrue(configuredPom.contains("<jvmTarget>1.8</jvmTarget>"), configuredPom)
        assertCompilerReleaseNotAdded(configuredPom)
    }

    @Test
    fun `uses requested Kotlin version when plugin version is managed in parent`() = timeoutRunBlocking {
        val parentPom = maven.createProjectPom(
            """
            <groupId>org.example</groupId>
            <artifactId>parent</artifactId>
            <version>1.0-SNAPSHOT</version>
            <packaging>pom</packaging>
            <modules><module>child</module></modules>
            <build>
                <pluginManagement>
                    <plugins>${kotlinPluginEntry(extensions = true, pluginVersion = "2.3.10")}</plugins>
                </pluginManagement>
            </build>
            """.trimIndent()
        )
        val childPom = maven.createModulePom(
            "child", """
            <parent>
                <groupId>org.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0-SNAPSHOT</version>
            </parent>
            <artifactId>child</artifactId>
            <properties><maven.compiler.release>11</maven.compiler.release></properties>
            """.trimIndent()
        )
        maven.importProjectsAsync(parentPom, childPom)
        val module = project.modules.first { it.name == "child" }
        setModuleSdk(module, 17)

        val configuredPom = configureAndGetPomText(module, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains("<kotlin.version>2.4.0</kotlin.version>"))
        assertFalse(configuredPom.contains("<jvmTarget>"))
    }

    @Test
    fun `uses requested Kotlin version after a version change`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings(
            "<maven.compiler.target>11</maven.compiler.target>",
            extensions = true,
            pluginVersion = "2.4.0"
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.3.10"))

        assertTrue(configuredPom.contains($$"<jvmTarget>${maven.compiler.target}</jvmTarget>"), configuredPom)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["kotlin.compiler.jvmTarget", "kotlin.compiler.jdkRelease"])
    fun `preserves explicit Kotlin compiler properties`(propertyName: String) = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings(
            "<$propertyName>11</$propertyName>",
            extensions = true,
            pluginVersion = "2.4.0"
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains("<$propertyName>11</$propertyName>"))
        assertFalse(configuredPom.contains("<jvmTarget>"))
        assertTrue(configuredPom.contains("<maven.compiler.release>11</maven.compiler.release>"), configuredPom)
    }

    @Test
    fun `uses jdkRelease tag as Java compiler level`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings(
            "",
            extensions = true,
            kotlinConfiguration = "<jdkRelease>11</jdkRelease>",
            pluginVersion = "2.4.0"
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains("<jdkRelease>11</jdkRelease>"))
        assertFalse(configuredPom.contains("<jvmTarget>"))
        assertTrue(configuredPom.contains("<maven.compiler.release>11</maven.compiler.release>"), configuredPom)
    }

    @Test
    fun `prefers jvmTarget tag over Kotlin compiler property`() = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings(
            "<kotlin.compiler.jvmTarget>11</kotlin.compiler.jvmTarget>",
            extensions = true,
            kotlinConfiguration = "<jvmTarget>17</jvmTarget>",
            pluginVersion = "2.4.0"
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertEquals(1, Regex("<jvmTarget>").findAll(configuredPom).count())
        assertTrue(configuredPom.contains("<maven.compiler.release>17</maven.compiler.release>"), configuredPom)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["kotlin.compiler.jvmTarget", "kotlin.compiler.jdkRelease"])
    fun `does not add Java compiler level when Kotlin compiler property exceeds SDK`(propertyName: String) = timeoutRunBlocking {
        val pomContent = projectPomWithCompilerSettings(
            "<$propertyName>21</$propertyName>",
            extensions = true,
            pluginVersion = "2.4.0"
        )
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains("<$propertyName>21</$propertyName>"))
        assertFalse(configuredPom.contains("<jvmTarget>"))
        assertCompilerReleaseNotAdded(configuredPom)
    }

    @Test
    fun `does not add Java compiler level when Kotlin compiler property is unresolved`() = timeoutRunBlocking {
        val property = $$"<kotlin.compiler.jvmTarget>${undefined.jvm.target}</kotlin.compiler.jvmTarget>"
        val pomContent = projectPomWithCompilerSettings(property, extensions = true, pluginVersion = "2.4.0")
        val configuredPom = configureProjectAndGetPomText(pomContent, 17, IdeKotlinVersion.get("2.4.0"))

        assertTrue(configuredPom.contains(property))
        assertFalse(configuredPom.contains("<jvmTarget>"))
        assertCompilerReleaseNotAdded(configuredPom)
    }

    @Test
    fun `uses Kotlin compiler property inherited from parent as Java compiler level`() = timeoutRunBlocking {
        val parentPom = maven.createProjectPom(
            """
            <groupId>org.example</groupId>
            <artifactId>parent</artifactId>
            <version>1.0-SNAPSHOT</version>
            <packaging>pom</packaging>
            <properties><kotlin.compiler.jvmTarget>11</kotlin.compiler.jvmTarget></properties>
            <modules><module>child</module></modules>
            """.trimIndent()
        )
        val childPom = maven.createModulePom(
            "child", """
            <parent>
                <groupId>org.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0-SNAPSHOT</version>
            </parent>
            <artifactId>child</artifactId>
            ${kotlinPlugin(extensions = true, pluginVersion = "2.4.0")}
            """.trimIndent()
        )

        maven.importProjectsAsync(parentPom, childPom)
        val module = project.modules.first { it.name == "child" }
        setModuleSdk(module, 17)
        val configuredPom = configureAndGetPomText(module, IdeKotlinVersion.get("2.4.0"))

        assertFalse(configuredPom.contains("<jvmTarget>"))
        assertTrue(configuredPom.contains("<maven.compiler.release>11</maven.compiler.release>"), configuredPom)
    }

    @Test
    fun `does not add compiler release when compiler property is inherited from repository parent`() = timeoutRunBlocking {
        val compilerSetting = "<maven.compiler.release>17</maven.compiler.release>"
        val parentPom = maven.repositoryPath.resolve("org/example/external-parent/1.0/external-parent-1.0.pom")
        Files.createDirectories(parentPom.parent)
        Files.writeString(
            parentPom, """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
                <modelVersion>4.0.0</modelVersion>
                <groupId>org.example</groupId>
                <artifactId>external-parent</artifactId>
                <version>1.0</version>
                <packaging>pom</packaging>
                <properties>$compilerSetting</properties>
            </project>
            """.trimIndent()
        )

        val configuredPom = configureProjectAndGetPomText(
            """
            <parent>
                <groupId>org.example</groupId>
                <artifactId>external-parent</artifactId>
                <version>1.0</version>
                <relativePath/>
            </parent>
            <artifactId>project</artifactId>
            <version>1.0-SNAPSHOT</version>
            """.trimIndent()
        )

        assertKotlinConfigured(configuredPom)
        assertCompilerReleaseNotAdded(configuredPom)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["release", "source", "target"])
    fun `does not add compiler release when compiler level is configured in an execution`(compilerOption: String) = timeoutRunBlocking {
        val compilerSetting = "<$compilerOption>17</$compilerOption>"
        val configuredPom = configureProjectAndGetPomText(
            projectPomWithCompilerExecutions(compilerExecution("compile", "compile", compilerSetting))
        )

        assertKotlinConfigured(configuredPom)
        assertCompilerReleaseNotAdded(configuredPom)
        assertTrue(configuredPom.contains(compilerSetting))
    }

    @Test
    fun `does not add compiler release when compiler level is inherited in a plugin execution`() = timeoutRunBlocking {
        val compilerSetting = "<target>17</target>"
        val parentPom = maven.createProjectPom(
            """
            <groupId>org.example</groupId>
            <artifactId>parent</artifactId>
            <version>1.0-SNAPSHOT</version>
            <packaging>pom</packaging>
            <modules><module>child</module></modules>
            <build>
                <plugins>
                    <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <executions>${compilerExecution("compile", "compile", compilerSetting)}</executions>
                    </plugin>
                </plugins>
            </build>
            """.trimIndent()
        )
        val childPom = maven.createModulePom(
            "child", """
            <parent>
                <groupId>org.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0-SNAPSHOT</version>
            </parent>
            <artifactId>child</artifactId>
            """.trimIndent()
        )

        maven.importProjectsAsync(parentPom, childPom)
        val configuredPom = configureAndGetPomText(project.modules.first { it.name == "child" })

        assertKotlinConfigured(configuredPom)
        assertCompilerReleaseNotAdded(configuredPom)
    }

    @Test
    fun `does not add compiler release when compiler level is configured in the second execution`() = timeoutRunBlocking {
        val compilerSetting = "<target>17</target>"
        // Keep the compiler level only in the second execution to catch implementations that inspect just the first one.
        val configuredPom = configureProjectAndGetPomText(
            projectPomWithCompilerExecutions(
                compilerExecution("compile", "compile", "<debug>true</debug>"),
                compilerExecution("test-compile", "testCompile", compilerSetting)
            )
        )

        assertKotlinConfigured(configuredPom)
        assertCompilerReleaseNotAdded(configuredPom)
        assertTrue(configuredPom.contains(compilerSetting))
    }

    private fun projectPomWithCompilerExecutions(
        vararg executions: String,
        compilerConfiguration: String? = null,
        kotlinPlugin: String? = null
    ): String = """
        <groupId>org.example</groupId>
        <artifactId>project</artifactId>
        <version>1.0-SNAPSHOT</version>
        <build>
            <plugins>
                <plugin>
                    <groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-compiler-plugin</artifactId>
                    ${compilerConfiguration?.let { "<configuration>$it</configuration>" }.orEmpty()}
                    <executions>${executions.joinToString("")}</executions>
                </plugin>
                ${kotlinPlugin.orEmpty()}
            </plugins>
        </build>
    """.trimIndent()

    private fun compilerExecution(id: String, goal: String, configuration: String): String = """
        <execution>
            <id>$id</id>
            <goals><goal>$goal</goal></goals>
            <configuration>$configuration</configuration>
        </execution>
    """.trimIndent()

    private suspend fun configureProjectAndGetPomText(
        pomContent: String,
        sdkVersion: Int? = null,
        version: IdeKotlinVersion = IdeKotlinVersion.get("2.3.10")
    ): String {
        val pom = maven.createProjectPom(pomContent)
        maven.importProjectAsync(pom)
        val module = project.modules.first { it.name == "project" }
        if (sdkVersion != null) setModuleSdk(module, sdkVersion)
        return configureAndGetPomText(module, version)
    }

    private suspend fun setModuleSdk(module: Module, sdkVersion: Int) = withContext(Dispatchers.EDT) {
        val jdk = IdeaTestUtil.getMockJdk(JavaVersion.compose(sdkVersion))
        WriteAction.runAndWait<RuntimeException> { ProjectJdkTable.getInstance().addJdk(jdk, maven.testRootDisposable) }
        ModuleRootModificationUtil.setModuleSdk(module, jdk)
    }

    private fun projectPomWithCompilerSettings(
        properties: String,
        extensions: Boolean = false,
        kotlinConfiguration: String = "",
        pluginVersion: String = "2.3.10"
    ): String = """
        <groupId>org.example</groupId>
        <artifactId>project</artifactId>
        <version>1.0-SNAPSHOT</version>
        ${if (properties.isNotEmpty()) "<properties>$properties</properties>" else ""}
        ${kotlinPlugin(extensions, kotlinConfiguration, pluginVersion)}
    """.trimIndent()

    private fun kotlinPlugin(extensions: Boolean, configuration: String = "", pluginVersion: String = "2.3.10"): String = """
        <build>
            <plugins>
                ${kotlinPluginEntry(extensions, configuration, pluginVersion)}
            </plugins>
        </build>
    """.trimIndent()

    private fun kotlinPluginEntry(extensions: Boolean, configuration: String = "", pluginVersion: String = "2.3.10"): String = """
        <plugin>
            <groupId>org.jetbrains.kotlin</groupId>
            <artifactId>kotlin-maven-plugin</artifactId>
            <version>$pluginVersion</version>
            ${if (extensions) "<extensions>true</extensions>" else ""}
            ${if (configuration.isNotEmpty()) "<configuration>$configuration</configuration>" else ""}
        </plugin>
    """.trimIndent()

    private suspend fun configureAndGetPomText(
        module: Module,
        version: IdeKotlinVersion = IdeKotlinVersion.get("2.3.10")
    ): String = withContext(Dispatchers.EDT) {
        val contentEntryPath = ModuleRootManager.getInstance(module).contentEntries.single().file!!.path
        val pomFile = File(contentEntryPath, "pom.xml")

        val pom = readAction {
            pomFile.toPsiFile(project)!!
        }

        val collector = create(project)
        runConfigurator(module, pom, version, collector)
        collector.showNotification()

        readAction {
            pomFile.toPsiFile(project)!!.text
        }
    }

    private fun runConfigurator(
        module: Module,
        pom: PsiFile,
        version: IdeKotlinVersion,
        collector: NotificationMessageCollector,
    ) {
        val configured = WriteCommandAction.runWriteCommandAction<Boolean>(module.project) {
            KotlinJavaMavenConfigurator().configureModule(module, pom, version, collector)
        }
        assertTrue(configured)
    }

    private fun assertKotlinConfigured(pom: String) {
        assertTrue(pom.contains("<artifactId>kotlin-maven-plugin</artifactId>"))
        assertTrue(pom.contains("<extensions>true</extensions>"))
    }

    private fun assertCompilerReleaseNotAdded(pom: String) {
        assertFalse(pom.contains("<maven.compiler.release>"))
    }
}
