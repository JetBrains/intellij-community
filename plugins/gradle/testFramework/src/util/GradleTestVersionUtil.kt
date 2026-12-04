// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.testFramework.util

import com.intellij.gradle.testFramework.GradleTestVersions.SUPPORTED_GRADLE_VERSIONS
import org.gradle.util.GradleVersion

fun getOldestSupportedGradleVersions(count: Int): List<GradleVersion> {
  if (count >= SUPPORTED_GRADLE_VERSIONS.size) {
    throw IllegalArgumentException("Cannot take $count of ${SUPPORTED_GRADLE_VERSIONS.size} supported Gradle versions")
  }
  return SUPPORTED_GRADLE_VERSIONS.subList(0, count).map(GradleVersion::version)
}

fun getOldestSupportedGradleVersion(): GradleVersion = getOldestSupportedGradleVersions(1).first()
