// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.maven.dom.schema

import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus

/**
 * The kind of a Maven XML file: a project file (POM), a `profiles.xml` file or a settings file.
 * The checks read only the PSI and the file name. They do not use the Maven project model.
 */
@ApiStatus.Internal
object MavenSchemaFiles {
  private const val POM_XML = "pom.xml"
  private const val SUPER_POM_4_0_XML = "pom-4.0.0.xml"
  private const val PROFILES_XML = "profiles.xml"
  private const val POM_NAMESPACE_PREFIX = "http://maven.apache.org/POM/"
  private const val POM_NAMESPACE_PREFIX_HTTPS = "https://maven.apache.org/POM/"

  /** The child tags of a settings file, see https://maven.apache.org/settings.html. */
  private val SUBTAGS_IN_SETTINGS_FILE = setOf(
    "localRepository", "interactiveMode", "usePluginRegistry", "offline", "pluginGroups",
    "servers", "mirrors", "proxies", "profiles", "activeProfiles",
  )

  @JvmStatic
  fun isMavenFile(file: PsiFile): Boolean {
    return isProjectFile(file) || isProfilesFile(file) || isSettingsFile(file)
  }

  @JvmStatic
  fun isProjectFile(file: PsiFile?): Boolean {
    if (file !is XmlFile) return false

    val rootTag = file.rootTag
    if (rootTag == null || "project" != rootTag.name) return false

    val xmlns = rootTag.getAttributeValue("xmlns")
    if (xmlns != null && xmlns.startsWith(POM_NAMESPACE_PREFIX)) {
      return true
    }

    return isPomFileName(file.name)
  }

  @JvmStatic
  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  fun getXmlProjectModelVersion(file: PsiFile?): @NlsSafe String? {
    if (file !is XmlFile) return null

    val rootTag = file.rootTag
    if (rootTag == null || "project" != rootTag.name) return null

    return rootTag.getSubTagText("modelVersion") ?: inferModelVersionFromNamespace(rootTag.getAttributeValue("xmlns"))
  }

  @JvmStatic
  fun isProfilesFile(file: PsiFile?): Boolean {
    if (file !is XmlFile) return false

    return PROFILES_XML == file.name
  }

  @JvmStatic
  fun getXmlSettingsNameSpace(file: PsiFile?): @NlsSafe String? {
    if (file !is XmlFile) return null

    val rootTag = file.rootTag
    if (rootTag == null || "settings" != rootTag.name) return null

    return rootTag.getAttributeValue("xmlns")
  }

  @JvmStatic
  fun isSettingsFile(file: PsiFile?): Boolean {
    if (file !is XmlFile) return false

    val rootTag = file.rootTag
    if (rootTag == null || "settings" != rootTag.name) return false

    val xmlns = rootTag.getAttributeValue("xmlns")
    if (xmlns != null) {
      return xmlns.contains("maven")
    }

    var hasTag = false

    var e = rootTag.firstChild
    while (e != null) {
      if (e is XmlTag) {
        if (SUBTAGS_IN_SETTINGS_FILE.contains(e.name)) return true
        hasTag = true
      }
      e = e.nextSibling
    }

    return !hasTag
  }

  @JvmStatic
  fun isPomFileName(fileName: String): Boolean {
    return fileName == POM_XML ||
           fileName.endsWith(".pom") || fileName.startsWith("pom.") ||
           fileName == SUPER_POM_4_0_XML
  }

  /**
   * MNG-7805: Since Maven 4.0.0-alpha-7, modelVersion is optional and inferred from namespace.
   * @return inferred modelVersion from xmlns, or null if not inferrable
   */
  @JvmStatic
  fun inferModelVersionFromNamespace(xmlns: String?): String? {
    if (xmlns == null) return null
    return when {
      xmlns.startsWith(POM_NAMESPACE_PREFIX) -> xmlns.removePrefix(POM_NAMESPACE_PREFIX)
      xmlns.startsWith(POM_NAMESPACE_PREFIX_HTTPS) -> xmlns.removePrefix(POM_NAMESPACE_PREFIX_HTTPS)
      else -> null
    }
  }
}
