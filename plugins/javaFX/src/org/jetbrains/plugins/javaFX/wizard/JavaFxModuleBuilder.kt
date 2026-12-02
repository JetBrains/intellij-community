// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.javaFX.wizard

import com.intellij.icons.AllIcons
import com.intellij.ide.fileTemplates.FileTemplateManager
import com.intellij.ide.starters.local.DependencyConfig
import com.intellij.ide.starters.local.GeneratorAsset
import com.intellij.ide.starters.local.GeneratorTemplateFile
import com.intellij.ide.starters.local.Library
import com.intellij.ide.starters.local.StandardAssetsProvider
import com.intellij.ide.starters.local.Starter
import com.intellij.ide.starters.local.StarterModuleBuilder
import com.intellij.ide.starters.local.StarterPack
import com.intellij.ide.starters.shared.CustomizedMessages
import com.intellij.ide.starters.shared.GRADLE_PROJECT
import com.intellij.ide.starters.shared.GROOVY_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.JAVA_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.JUNIT_TEST_RUNNER
import com.intellij.ide.starters.shared.KOTLIN_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.LibraryLink
import com.intellij.ide.starters.shared.LibraryLinkType
import com.intellij.ide.starters.shared.MAVEN_PROJECT
import com.intellij.ide.starters.shared.StarterLanguage
import com.intellij.ide.starters.shared.StarterProjectType
import com.intellij.ide.starters.shared.StarterTestRunner
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.pom.java.LanguageLevel
import com.intellij.util.lang.JavaVersion
import org.jetbrains.plugins.javaFX.JavaFXBundle
import javax.swing.Icon

/** Maps a library ID to the first JDK version of each release train that the version catalog defines for it. */
private val LIBRARY_RELEASE_TRAINS: Map<String, List<Int>> = mapOf(
  "fxgl" to listOf(11, 17, 21, 25),
  "tilesfx" to listOf(11, 17, 21),
)

internal class JavaFxModuleBuilder : StarterModuleBuilder() {
  override fun getBuilderId(): String = "javafx"
  override fun getNodeIcon(): Icon = AllIcons.FileTypes.UiForm
  override fun getPresentableName(): String = JavaFXBundle.JAVA_FX
  override fun getDescription(): String = JavaFXBundle.message("javafx.module.builder.description")
  override fun getWeight(): Int = super.getWeight() + 1

  override fun getMinJavaVersion(): JavaVersion = LanguageLevel.JDK_11.toJavaVersion()

  override fun getProjectTypes(): List<StarterProjectType> {
    return listOf(MAVEN_PROJECT, GRADLE_PROJECT)
  }

  override fun getLanguages(): List<StarterLanguage> {
    return listOf(
      JAVA_STARTER_LANGUAGE,
      KOTLIN_STARTER_LANGUAGE,
      GROOVY_STARTER_LANGUAGE
    )
  }

  override fun getTestFrameworks(): List<StarterTestRunner> {
    return listOf(JUNIT_TEST_RUNNER)
  }

  override fun getStarterPack(): StarterPack {
    return StarterPack("javafx", listOf(
      Starter("javafx", JavaFXBundle.JAVA_FX, getDependencyConfig("/starters/javafx.pom"), listOf(
        Library("bootstrapfx", null, "BootstrapFX", JavaFXBundle.message("library.bootstrapfx.description"),
                "org.kordamp.bootstrapfx", "bootstrapfx-core", listOf(
          LibraryLink(LibraryLinkType.WEBSITE, "https://github.com/kordamp/bootstrapfx")
        )),
        Library("controlsfx", null, "ControlsFX", JavaFXBundle.message("library.controlsfx.description"),
                "org.controlsfx", "controlsfx", listOf(
          LibraryLink(LibraryLinkType.WEBSITE, "https://controlsfx.github.io/")
        )),
        Library("formsfx", null, "FormsFX", JavaFXBundle.message("library.formsfx.description"),
                "com.dlsc.formsfx", "formsfx-core", listOf(
          LibraryLink(LibraryLinkType.WEBSITE, "https://github.com/dlsc-software-consulting-gmbh/FormsFX/")
        )),
        Library("fxgl", null, "FXGL", JavaFXBundle.message("library.fxgl.description"),
                "com.github.almasb", "fxgl", listOf(
          LibraryLink(LibraryLinkType.WEBSITE, "https://github.com/AlmasB/FXGL")
        )),
        Library("ikonli", null, "Ikonli", JavaFXBundle.message("library.ikonli.description"),
                "org.kordamp.ikonli", "ikonli-javafx", listOf(
          LibraryLink(LibraryLinkType.REFERENCE, "https://kordamp.org/ikonli/")
        )),
        Library("tilesfx", null, "TilesFX", JavaFXBundle.message("library.tilesfx.description"),
                "eu.hansolo", "tilesfx", listOf(
          LibraryLink(LibraryLinkType.WEBSITE, "https://github.com/HanSolo/tilesfx")
        )),
        Library("validatorfx", null, "ValidatorFX", JavaFXBundle.message("library.validatorfx.description"),
                "net.synedra", "validatorfx", listOf(
          LibraryLink(LibraryLinkType.WEBSITE, "https://github.com/effad/ValidatorFX")
        ))
      ))
    ))
  }

  override fun getFilePathsToOpen(): List<String> {
    val files = mutableListOf<String>()
    if (starterContext.projectType == MAVEN_PROJECT) {
      files.add("pom.xml")
    }
    else if (starterContext.projectType == GRADLE_PROJECT) {
      files.add("build.gradle.kts")
    }

    val packagePath = getPackagePath(starterContext.group, starterContext.artifact)
    val samplesLanguage = starterContext.language.id
    val samplesExt = getSamplesExt(starterContext.language)

    files.add("src/main/resources/${packagePath}/hello-view.fxml")
    files.add("src/main/${samplesLanguage}/${packagePath}/HelloController.${samplesExt}")
    files.add("src/main/${samplesLanguage}/${packagePath}/HelloApplication.${samplesExt}")
    files.add("src/main/${samplesLanguage}/${packagePath}/Launcher.${samplesExt}")

    return files
  }

  override fun getGeneratorContextProperties(sdk: Sdk?, dependencyConfig: DependencyConfig): Map<String, String> {
    val properties = HashMap(super.getGeneratorContextProperties(sdk, dependencyConfig))

    val sdkFeatureVersion = selectedJdkVersion?.maxLanguageLevel?.feature()

    if (sdkFeatureVersion == null) {
      properties["javafx.version"] = getUnknownFxVersion(dependencyConfig)
    }
    else {
      val targetVersion = dependencyConfig.properties["fx${sdkFeatureVersion}.version"]
      properties["javafx.version"] = targetVersion ?: getUnknownFxVersion(dependencyConfig)
    }

    for ([libraryId, firstJdkVersions] in LIBRARY_RELEASE_TRAINS) {
      getReleaseTrainVersion(libraryId, firstJdkVersions, dependencyConfig)?.let { properties["$libraryId.version"] = it }
    }

    return properties
  }

  override fun getLibraryVersion(library: Library, dependencyConfig: DependencyConfig): String? {
    val firstJdkVersions = LIBRARY_RELEASE_TRAINS[library.id] ?: return super.getLibraryVersion(library, dependencyConfig)
    return getReleaseTrainVersion(library.id, firstJdkVersions, dependencyConfig)
  }

  private fun getReleaseTrainVersion(libraryId: String, firstJdkVersions: List<Int>, dependencyConfig: DependencyConfig): String? {
    val sdkFeatureVersion = selectedJdkVersion?.maxLanguageLevel?.feature() ?: 0
    val releaseTrain = firstJdkVersions.lastOrNull { it <= sdkFeatureVersion } ?: firstJdkVersions.first()
    return dependencyConfig.properties["$libraryId$releaseTrain.version"]
  }

  private fun getUnknownFxVersion(dependencyConfig: DependencyConfig): String? {
    return dependencyConfig.properties["fx.default.version"]
  }

  override fun getCustomizedMessages(): CustomizedMessages {
    return CustomizedMessages().apply {
      dependenciesLabel = JavaFXBundle.message("javafx.module.additional.libraries")
    }
  }

  override fun getAssets(starter: Starter): List<GeneratorAsset> {
    val ftManager = FileTemplateManager.getInstance(ProjectManager.getInstance().defaultProject)
    val standardAssetsProvider = StandardAssetsProvider()

    val assets = mutableListOf<GeneratorAsset>()
    if (starterContext.projectType == GRADLE_PROJECT) {
      assets.add(GeneratorTemplateFile("build.gradle.kts", ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_BUILD_GRADLE_KTS)))
      assets.add(GeneratorTemplateFile("settings.gradle.kts", ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_SETTINGS_GRADLE_KTS)))
      assets.add(GeneratorTemplateFile(standardAssetsProvider.gradleWrapperPropertiesLocation,
                                       ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_GRADLEW_PROPERTIES)))
      assets.addAll(standardAssetsProvider.getGradlewAssets())
      if (starterContext.isCreatingNewProject) {
        assets.addAll(standardAssetsProvider.getGradleIgnoreAssets())
      }
    }
    else if (starterContext.projectType == MAVEN_PROJECT) {
      assets.add(GeneratorTemplateFile("pom.xml", ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_POM_XML)))

      assets.add(GeneratorTemplateFile(standardAssetsProvider.mavenWrapperPropertiesLocation,
                                       ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_MVNW_PROPERTIES)))
      assets.addAll(standardAssetsProvider.getMvnwAssets())
      if (starterContext.isCreatingNewProject) {
        assets.addAll(standardAssetsProvider.getMavenIgnoreAssets())
      }
    }

    val packagePath = getPackagePath(starterContext.group, starterContext.artifact)
    val samplesLanguage = starterContext.language.id
    val samplesExt = getSamplesExt(starterContext.language)

    if (starterContext.projectType == MAVEN_PROJECT) {
      // kotlin in Maven uses single src/main/kotlin source root
      assets.add(GeneratorTemplateFile("src/main/${samplesLanguage}/module-info.java",
                                       ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_MODULE_INFO_JAVA)))
    }
    else {
      assets.add(GeneratorTemplateFile("src/main/java/module-info.java",
                                       ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_MODULE_INFO_JAVA)))
    }

    assets.add(GeneratorTemplateFile("src/main/${samplesLanguage}/${packagePath}/Launcher.${samplesExt}",
                                     ftManager.getJ2eeTemplate("javafx-Launcher-${samplesLanguage}.${samplesExt}")))
    assets.add(GeneratorTemplateFile("src/main/${samplesLanguage}/${packagePath}/HelloApplication.${samplesExt}",
                                     ftManager.getJ2eeTemplate("javafx-HelloApplication-${samplesLanguage}.${samplesExt}")))
    assets.add(GeneratorTemplateFile("src/main/${samplesLanguage}/${packagePath}/HelloController.${samplesExt}",
                                     ftManager.getJ2eeTemplate("javafx-HelloController-${samplesLanguage}.${samplesExt}")))
    assets.add(GeneratorTemplateFile("src/main/resources/${packagePath}/hello-view.fxml",
                                     ftManager.getJ2eeTemplate(JavaFxModuleTemplateGroup.JAVAFX_HELLO_VIEW_FXML)))

    return assets
  }
}
