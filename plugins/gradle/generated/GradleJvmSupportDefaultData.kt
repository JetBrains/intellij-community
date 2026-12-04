// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.plugins.gradle.jvmcompat;

import com.intellij.openapi.application.ApplicationInfo
import org.jetbrains.plugins.gradle.jvmcompat.GradleCompatibilityState

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND,
 * update gradle/resources/compatibility/compatibility.json and run "Generate Gradle Compatibility Matrix" configuration instead
 */
internal val DEFAULT_DATA = GradleCompatibilityState(
  supportedJavaVersions = listOf(
    "8", "9", "10", "11", "12", "13", "14", "15", "16", "17", "18", "19", "20", "21", "22", "23", "24", "25", "26", "27"
  ),
  supportedGradleVersions = listOf(
    "4.6", "4.7", "4.8.1", "4.9", "4.10.3",
    "5.0", "5.1.1", "5.2.1", "5.3.1", "5.4.1", "5.5.1", "5.6.4",
    "6.0.1", "6.1.1", "6.2.2", "6.3", "6.4.1", "6.5.1", "6.6.1", "6.7.1", "6.8.3", "6.9.4",
    "7.0.2", "7.1.1", "7.2", "7.3.3", "7.4.2", "7.5.1", "7.6.6",
    "8.0.2", "8.1.1", "8.2.1", "8.3", "8.4", "8.5", "8.6", "8.7", "8.8", "8.9", "8.10.2", "8.11.1", "8.12.1", "8.13", "8.14.8",
    "9.0.0", "9.1.0", "9.2.1", "9.3.1", "9.4.1", "9.5.1", "9.6.1", "9.7.1", "9.8.2", "9.9.3"
  ),
  vulnerableGradleVersions = listOf(
    "7.0-8.14.7", "9.0.0-9.9.1"
  ),
  compatibility = listOf(
    VersionMapping(java = "6-8", gradle = "INF-5.0"),
    VersionMapping(java = "8-9", gradle = "INF-9.0.0"),
    VersionMapping(java = "9-10", gradle = "4.3-9.0.0"),
    VersionMapping(java = "10-11", gradle = "4.7-9.0.0"),
    VersionMapping(java = "11-12", gradle = "5.0-9.0.0"),
    VersionMapping(java = "12-13", gradle = "5.4-9.0.0"),
    VersionMapping(java = "13-14", gradle = "6.0-9.0.0"),
    VersionMapping(java = "14-15", gradle = "6.3-9.0.0"),
    VersionMapping(java = "15-16", gradle = "6.7-9.0.0"),
    VersionMapping(java = "16-17", gradle = "7.0-9.0.0"),
    VersionMapping(java = "17-18", gradle = "7.2-INF"),
    VersionMapping(java = "18-19", gradle = "7.5-INF"),
    VersionMapping(java = "19-20", gradle = "7.6-INF"),
    VersionMapping(java = "20-21", gradle = "8.3-INF"),
    VersionMapping(java = "21-22", gradle = "8.5-INF"),
    VersionMapping(java = "22-23", gradle = "8.8-INF"),
    VersionMapping(java = "23-24", gradle = "8.10-INF"),
    VersionMapping(java = "24-25", gradle = "8.14-INF"),
    VersionMapping(java = "25-26", gradle = "9.1.0-INF"),
    VersionMapping(java = "26-27", gradle = "9.4.0-INF"),
    VersionMapping(java = "27-28", gradle = "9.8.0-INF")
  )
);