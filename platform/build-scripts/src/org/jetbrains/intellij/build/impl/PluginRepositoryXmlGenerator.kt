// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.text.NaturalComparator
import com.intellij.util.xml.dom.readXmlAsModel
import com.intellij.xml.util.XmlStringUtil
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.intellij.build.productLayout.PluginBundleSpec
import tools.jackson.jr.ob.JSON
import java.io.BufferedWriter
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.TreeMap
import kotlin.io.path.createDirectories

/**
 * @param buildNumber build number to use in place of since-build/until-build for plugins which do not specify these constraints
 */
internal fun generatePluginRepositoryMetaFile(
  pluginSpecs: List<PluginRepositorySpec>,
  targetDir: Path,
  buildNumber: String,
  bundleSpecs: List<PluginBundleSpec> = emptyList(),
): Path {
  val categories = TreeMap<String, MutableList<Plugin>>()
  for (spec in pluginSpecs) {
    val p = readPlugin(pluginZip = spec.pluginZip, pluginXml = spec.pluginXml, buildNumber = buildNumber, targetDirectory = targetDir)
    categories.computeIfAbsent(p.category) { mutableListOf() }.add(p)
  }
  val bundleIds = HashSet<String>()
  for (bundle in bundleSpecs) {
    require(bundleIds.add(bundle.id.lowercase())) { "Duplicate plugin bundle file for '${bundle.id}'" }
  }
  for (bundle in bundleSpecs) {
    writeBundleDescriptor(targetDir, bundle, buildNumber)
  }
  val result = targetDir.resolve("plugins.xml")
  writePluginsXml(result, categories, bundleSpecs.sortedBy { it.id }, buildNumber)
  return result
}

private fun writePluginsXml(target: Path, categories: Map<String, List<Plugin>>, bundles: List<PluginBundleSpec>, buildNumber: String) {
  target.parent.createDirectories()
  Files.newBufferedWriter(target).use { out ->
    out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    out.write("<plugin-repository>\n")
    for (it in categories.keys) {
      out.write("  <category name=\"$it\">\n")
      val sortedPlugins = categories.get(it)!!.sortedWith { o1, o2 -> NaturalComparator.INSTANCE.compare(o1.id, o2.id) }
      for (p in sortedPlugins) {
        out.write("""
          <idea-plugin size="${p.size}">
            <name>${XmlStringUtil.escapeString(p.name)}</name>
            <id>${XmlStringUtil.escapeString(p.id ?: p.name)}</id>
            <version>${p.version}</version>
            <idea-version since-build="${p.sinceBuild}" until-build="${p.untilBuild}"/>
            <vendor>${XmlStringUtil.escapeString(p.vendor)}</vendor>
            <download-url>${XmlStringUtil.escapeString(getRelativeFileUrl(p))}</download-url>
            ${p.description?.let { "<description>${XmlStringUtil.wrapInCDATA(p.description)}</description>" } ?: ""}
            ${p.depends}
          </idea-plugin>
        """.trimIndent())
      }
      out.write("  </category>\n")
    }
    for (bundle in bundles) {
      out.writeBundleRecord(bundle, buildNumber)
    }
    out.write("</plugin-repository>\n")
  }
}

private fun writeBundleDescriptor(targetDir: Path, bundle: PluginBundleSpec, buildNumber: String) {
  val descriptor = buildMap {
    put("id", bundle.id)
    put("name", bundle.name)
    put("vendor", bundle.vendor)
    put("description", bundle.description)
    put("version", buildNumber)
    put("since", buildNumber)
    put("until", buildNumber)
    put("included", bundle.included)
    put("recommended", bundle.recommended)
    bundle.iconSvg?.let {
      put("icon", "data:image/svg+xml;base64,${Base64.getEncoder().encodeToString(Files.readAllBytes(it))}")
    }
    bundle.productCode?.let { put("productCode", it) }
    bundle.replaces?.let { put("replaces", it) }
  }
  val file = targetDir.resolve(bundleDescriptorPath(bundle))
  file.parent.createDirectories()
  Files.writeString(file, JSON.std.asString(descriptor) + "\n")
}

private fun BufferedWriter.writeBundleRecord(bundle: PluginBundleSpec, buildNumber: String) {
  val attributes = buildMap {
    put("id", bundle.id)
    put("name", bundle.name)
    put("vendor", bundle.vendor)
    put("version", buildNumber)
    put("since-build", buildNumber)
    put("until-build", buildNumber)
    put("download-url", bundleDescriptorPath(bundle))
    bundle.replaces?.let { put("replaces", it) }
  }
  write("  <bundle")
  for ((name, value) in attributes) {
    write(" $name=\"${escapeBundleAttribute(value)}\"")
  }
  write(">\n")
  writeBundleMembers("included-plugin", bundle.included)
  writeBundleMembers("recommended-plugin", bundle.recommended)
  write("  </bundle>\n")
}

private fun BufferedWriter.writeBundleMembers(tag: String, pluginIds: List<String>) {
  for (id in pluginIds) {
    write("    <$tag id=\"${escapeBundleAttribute(id)}\"/>\n")
  }
}

private fun escapeBundleAttribute(value: String): String = XmlStringUtil.escapeString(value, true, false)

private fun bundleDescriptorPath(bundle: PluginBundleSpec): String = "bundles/${bundle.id}.json"

private fun readPlugin(pluginZip: Path, pluginXml: ByteArray, buildNumber: String, targetDirectory: Path): Plugin {
  val plugin = try {
    val xml = readXmlAsModel(pluginXml)
    val versionNode = xml.getChild("idea-version")
    val depends = StringBuilder()
    xml.getChild("depends")?.children?.forEach {
      if (!it.attributes.containsKey("optional")) {
        depends.append("<depends>").append(it.content).append("</depends>")
      }
    }
    xml.getChild("dependencies")?.children("plugin")?.iterator()?.forEach {
      depends.append("<depends>").append(it.getAttributeValue("id")).append("</depends>")
    }

    val name = xml.getChild("name")?.content
    Plugin(
      id = xml.getChild("id")?.content ?: name,
      name = name,
      category = xml.getChild("category")?.content ?: "Misc",
      vendor = xml.getChild("vendor")?.content,
      sinceBuild = versionNode?.attributes?.get("since-build") ?: buildNumber,
      untilBuild = versionNode?.attributes?.get("until-build") ?: buildNumber,
      version = xml.getChild("version")?.content,
      description = xml.getChild("description")?.content,
      relativeFilePath = FileUtilRt.toSystemIndependentName(targetDirectory.relativize(pluginZip).toString()),
      size = Files.size(pluginZip),
      depends = depends.toString()
    )
  }
  catch (e: Throwable) {
    throw IllegalStateException("Unable to read: ${pluginXml.decodeToString()}", e)
  }

  // todo this check never worked correctly because `new XmlParser().parse(pluginXml).description.text()` returns empty string if no value
  // the issue - xi:include is not handled
  // so, we exclude `"description"` for now
  sequenceOf("id" to plugin.id, "name" to plugin.name, "vendor" to plugin.vendor)
    .filter { it.second == null }
    .map { it.first }
    .forEach { propertyName ->
      if (propertyName == "name" &&
          (plugin.id!!.startsWith("com.intellij.appcode.") || plugin.id == "com.intellij.mobile.AppleGradlePluginGenerator")) {
        return@forEach
      }
      throw RuntimeException("Cannot generate plugin repository file: '$propertyName' isn't specified in ${pluginXml.decodeToString()}")
    }

  return plugin
}

private data class Plugin(
  @JvmField val id: String?,
  @JvmField val name: String?,
  @JvmField val vendor: String?,
  @JvmField val version: String?,
  @JvmField val sinceBuild: String,
  @JvmField val untilBuild: String,
  @JvmField val category: String,
  @JvmField val description: String?,
  @JvmField val size: Long,
  @JvmField val relativeFilePath: String?,
  @JvmField val depends: String?,
)

/** url-encodes relative path */
private fun getRelativeFileUrl(plugin: Plugin): String? {
  if (plugin.relativeFilePath == null) {
    return null
  }
  return URI(/* scheme = */ null, /* host = */ null, /* path = */ plugin.relativeFilePath, /* fragment = */ null).toString()
}

@VisibleForTesting
fun generatePluginRepositoryMetaFileForTests(
  pluginSpecs: List<PluginRepositorySpec>,
  targetDir: Path,
  buildNumber: String,
  bundleSpecs: List<PluginBundleSpec> = emptyList(),
): Path {
  return generatePluginRepositoryMetaFile(pluginSpecs, targetDir, buildNumber, bundleSpecs)
}


