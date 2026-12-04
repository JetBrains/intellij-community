// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.jvmcompat

import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.util.lang.JavaVersion
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.util.Ranges
import org.jetbrains.plugins.gradle.util.range

@State(name = "GradleJvmSupportMatrix", storages = [Storage(StoragePathMacros.CACHE_FILE)])
class GradleJvmSupportMatrix : IdeVersionedDataStorage<GradleCompatibilityState>(
  parser = GradleCompatibilityDataParser,
  defaultState = DEFAULT_DATA
) {
  /**
   * This list only contains the latest patch of each supported Gradle version.
   */
  @Volatile
  private var supportedGradleVersions: List<GradleVersion> = emptyList()

  @Volatile
  private var supportedJavaVersions: List<JavaVersion> = emptyList()

  @Volatile
  private var compatibility: List<Pair<Ranges<JavaVersion>, Ranges<GradleVersion>>> = emptyList()

  @Volatile
  private var vulnerableGradleVersions: Ranges<GradleVersion> = range()

  private fun applyState(state: GradleCompatibilityState) {
    compatibility = getCompatibilityRanges(state)
    supportedGradleVersions = state.supportedGradleVersions.map(GradleVersion::version)
    supportedJavaVersions = state.supportedJavaVersions.mapNotNull(JavaVersion::tryParse)
    vulnerableGradleVersions = IdeVersionedDataParser.parseRange(state.vulnerableGradleVersions, GradleVersion::version)
  }

  init {
    applyState(DEFAULT_DATA)
  }

  override fun newState(): GradleCompatibilityState = GradleCompatibilityState()

  private fun getCompatibilityRanges(data: GradleCompatibilityState): List<Pair<Ranges<JavaVersion>, Ranges<GradleVersion>>> {
    return data.compatibility.mapNotNull { entry ->
      val gradleVersionInfo = entry.gradleVersionInfo ?: ""
      val javaVersionInfo = entry.javaVersionInfo ?: ""
      val gradleRange = IdeVersionedDataParser.parseRange(gradleVersionInfo.split(','), GradleVersion::version)
      val javaRange = runCatching {
        IdeVersionedDataParser.parseRange(javaVersionInfo.split(','), JavaVersion::parse)
      }.getOrNull() ?: return@mapNotNull null
      javaRange to gradleRange
    }
  }

  override fun onStateChanged(newState: GradleCompatibilityState) {
    applyState(newState)
  }

  private fun isSupportedImpl(gradleVersion: GradleVersion, javaVersion: JavaVersion): Boolean {
    return compatibility.any { (javaVersions, gradleVersions) ->
      javaVersion in javaVersions && gradleVersion.baseVersion in gradleVersions
    }
  }

  private fun isJavaSupportedByIdeaImpl(javaVersion: JavaVersion): Boolean {
    return getAllSupportedJavaVersionsByIdeaImpl().min() <= javaVersion
  }

  private fun isGradleSupportedByIdeaImpl(gradleVersion: GradleVersion): Boolean {
    return supportedGradleVersions.min().takeMajorMinor() <= gradleVersion.baseVersion
  }

  private fun isGradleDeprecatedByIdeaImpl(gradleVersion: GradleVersion): Boolean {
    return gradleVersion.baseVersion < GradleVersion.version(OLDEST_NON_DEPRECATED_GRADLE_VERSION_STRING)
  }

  private fun isGradleVulnerableImpl(gradleVersion: GradleVersion): Boolean {
    return gradleVersion.baseVersion in vulnerableGradleVersions
  }

  private fun getSupportedGradleVersionsImpl(javaVersion: JavaVersion): List<GradleVersion> {
    return getSuggestedGradleVersionsImpl().filter {
      isSupportedImpl(it, javaVersion)
    }
  }

  private fun getSupportedJavaVersionsImpl(gradleVersion: GradleVersion): List<JavaVersion> {
    return getAllSupportedJavaVersionsByIdeaImpl().filter {
      isSupportedImpl(gradleVersion, it)
    }
  }

  private fun suggestLatestGradleVersionImpl(javaVersion: JavaVersion): GradleVersion? {
    return getSupportedGradleVersionsImpl(javaVersion).lastOrNull()
  }

  private fun suggestLatestJavaVersionImpl(gradleVersion: GradleVersion): JavaVersion? {
    return getSupportedJavaVersionsImpl(gradleVersion).lastOrNull()
  }

  private fun suggestOldestCompatibleGradleVersionImpl(javaVersion: JavaVersion): GradleVersion? {
    return getSupportedGradleVersionsImpl(javaVersion).firstOrNull()
  }

  private fun suggestOldestCompatibleJavaVersionImpl(gradleVersion: GradleVersion): JavaVersion? {
    return getSupportedJavaVersionsImpl(gradleVersion).firstOrNull()
  }

  private fun getSuggestedGradleVersionsImpl(): List<GradleVersion> {
    return supportedGradleVersions.filterNot { isGradleVulnerableImpl(it) }
  }

  private fun getAllSupportedJavaVersionsByIdeaImpl(): List<JavaVersion> {
    return supportedJavaVersions
  }

  private fun suggestOldestSupportedGradleVersionByIdeaImpl(): GradleVersion {
    return getSuggestedGradleVersionsImpl().min()
  }

  private fun suggestLatestSupportedGradleVersionByIdeaImpl(): GradleVersion {
    return getSuggestedGradleVersionsImpl().max()
  }

  private fun suggestOldestNonDeprecatedGradleVersionByIdeaImpl(): GradleVersion {
    return getSuggestedGradleVersionsImpl().filterNot { isGradleDeprecatedByIdeaImpl(it) }.min()
  }

  private fun suggestRecommendedGradleVersionByIdeaImpl(): GradleVersion {
    return suggestLatestSupportedGradleVersionByIdeaImpl()
  }

  private fun suggestOldestSupportedJavaVersionByIdeaImpl(): JavaVersion {
    return getAllSupportedJavaVersionsByIdeaImpl().min()
  }

  private fun suggestLatestMinorGradleVersionImpl(major: Int): GradleVersion? {
    return getSuggestedGradleVersionsImpl().filter { it.majorVersion == major }.maxOrNull()
  }

  @TestOnly
  fun resetState() {
    onStateChanged(newState())
  }

  companion object {

    const val OLDEST_NON_DEPRECATED_GRADLE_VERSION_STRING: String = "8.14"

    @JvmStatic
    fun getInstance(): GradleJvmSupportMatrix {
      return service<GradleJvmSupportMatrix>()
    }

    /**
     * Checks that Gradle [gradleVersion] supports execution on Java [javaVersion].
     */
    @JvmStatic
    fun isSupported(gradleVersion: GradleVersion, javaVersion: JavaVersion): Boolean {
      return getInstance().isSupportedImpl(gradleVersion, javaVersion)
    }

    /**
     * Checks that current Idea supports integration with any Gradle which executes on Java [javaVersion].
     */
    @JvmStatic
    fun isJavaSupportedByIdea(javaVersion: JavaVersion): Boolean {
      return getInstance().isJavaSupportedByIdeaImpl(javaVersion)
    }

    /**
     * Checks that current Idea supports integration with Gradle which executes on any Java.
     */
    @JvmStatic
    fun isGradleSupportedByIdea(gradleVersion: GradleVersion): Boolean {
      return getInstance().isGradleSupportedByIdeaImpl(gradleVersion)
    }

    @JvmStatic
    fun isGradleDeprecatedByIdea(gradleVersion: GradleVersion): Boolean {
      return getInstance().isGradleDeprecatedByIdeaImpl(gradleVersion)
    }

    @JvmStatic
    fun isGradleVulnerable(gradleVersion: GradleVersion): Boolean {
      return getInstance().isGradleVulnerableImpl(gradleVersion)
    }

    fun getSupportedGradleVersions(javaVersion: JavaVersion): List<GradleVersion> {
      return getInstance().getSupportedGradleVersionsImpl(javaVersion)
    }

    fun getSupportedJavaVersions(gradleVersion: GradleVersion): List<JavaVersion> {
      return getInstance().getSupportedJavaVersionsImpl(gradleVersion)
    }

    fun suggestLatestSupportedGradleVersion(javaVersion: JavaVersion): GradleVersion? {
      return getInstance().suggestLatestGradleVersionImpl(javaVersion)
    }

    fun suggestLatestSupportedJavaVersion(gradleVersion: GradleVersion): JavaVersion? {
      return getInstance().suggestLatestJavaVersionImpl(gradleVersion)
    }

    fun suggestOldestSupportedGradleVersion(javaVersion: JavaVersion): GradleVersion? {
      return getInstance().suggestOldestCompatibleGradleVersionImpl(javaVersion)
    }

    fun suggestOldestSupportedJavaVersion(gradleVersion: GradleVersion): JavaVersion? {
      return getInstance().suggestOldestCompatibleJavaVersionImpl(gradleVersion)
    }

    fun getSuggestedGradleVersions(): List<GradleVersion> {
      return getInstance().getSuggestedGradleVersionsImpl()
    }

    @Deprecated("The list skips the versions with known vulnerabilities", ReplaceWith("getSuggestedGradleVersions()"))
    fun getAllSupportedGradleVersionsByIdea(): List<GradleVersion> {
      return getSuggestedGradleVersions()
    }

    /**
     * Returns sorted list (from min to max) of Java versions which supported by current Idea.
     */
    fun getAllSupportedJavaVersionsByIdea(): List<JavaVersion> {
      return getInstance().getAllSupportedJavaVersionsByIdeaImpl()
    }

    fun suggestOldestSupportedGradleVersionByIdea(): GradleVersion {
      return getInstance().suggestOldestSupportedGradleVersionByIdeaImpl()
    }

    fun suggestLatestSupportedGradleVersionByIdea(): GradleVersion {
      return getInstance().suggestLatestSupportedGradleVersionByIdeaImpl()
    }

    @JvmStatic
    fun suggestRecommendedGradleVersionByIdea(): GradleVersion {
      return getInstance().suggestRecommendedGradleVersionByIdeaImpl()
    }

    fun suggestOldestNonDeprecatedGradleVersionByIdea(): GradleVersion {
      return getInstance().suggestOldestNonDeprecatedGradleVersionByIdeaImpl()
    }

    fun suggestOldestSupportedJavaVersionByIdea(): JavaVersion {
      return getInstance().suggestOldestSupportedJavaVersionByIdeaImpl()
    }

    /**
     * Returns the latest known Gradle version of the [major] version.
     * Returns `null` when the compatibility data has no version of the [major] version.
     */
    @JvmStatic
    fun suggestLatestMinorGradleVersion(major: Int): GradleVersion? {
      return getInstance().suggestLatestMinorGradleVersionImpl(major)
    }

    private fun GradleVersion.takeMajorMinor(): GradleVersion {
      this.baseVersion.version.split('.').take(2).joinToString(".").let { return GradleVersion.version(it) }
    }
  }
}