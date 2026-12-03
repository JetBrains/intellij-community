// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.intellij.openapi.util.JDOMUtil
import com.intellij.util.xml.dom.readXmlAsModel
import org.jdom.Element
import org.jdom.Namespace
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.intellij.build.impl.BuildUtils
import org.jetbrains.intellij.build.impl.SnapshotBuildNumber
import org.jetbrains.intellij.build.impl.logging.reportBuildProblem
import org.jetbrains.jps.model.JpsProject
import java.nio.file.Files
import java.nio.file.Path
import java.text.MessageFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.name

private val BUILD_DATE_PATTERN = DateTimeFormatter.ofPattern("uuuuMMddHHmm")

@VisibleForTesting
internal val MAJOR_RELEASE_DATE_PATTERN: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuuMMdd")

@Suppress("KotlinRedundantDiagnosticSuppress", "UNNECESSARY_LATEINIT")
internal class ApplicationInfoPropertiesImpl(
  project: JpsProject,
  productProperties: ProductProperties,
  buildOptions: BuildOptions,
) : ApplicationInfoProperties {
  override lateinit var majorVersion: String
  override lateinit var minorVersion: String
  override val microVersion: String
  override val patchVersion: String
  override val fullVersionFormat: String
  override val isEAP: Boolean
  override val versionSuffix: String?
  override val minorVersionMainPart: String
  override val shortProductName: String
  override lateinit var productCode: String
  override val fullProductName: String
  override val majorReleaseDate: String
  override val edition: String?
  override val motto: String?
  override val companyName: String
  override val shortCompanyName: String
  override val svgRelativePath: String?
  override val svgProductIcons: List<String>
  override val launcherName: String

  override val releaseVersionForLicensing: String
    get() = "${majorVersion}${minorVersionMainPart}00"

  override val fullVersion: String
    get() = MessageFormat.format(fullVersionFormat, majorVersion, minorVersion, microVersion, patchVersion)

  override val productNameWithEdition: String
    get() = if (edition == null) fullProductName else "$fullProductName $edition"

  init {
    val appInfoXml = Files.readString(findApplicationInfoInSources(project, productProperties))
    val replacedAppInfoXml = productProperties.appInfoXmlReplacements
                               ?.let { BuildUtils.replaceAll(appInfoXml, it) } ?: appInfoXml
    val root = readXmlAsModel(replacedAppInfoXml.encodeToByteArray())

    @Suppress("DEPRECATION")
    val applicationInfoOverrides = productProperties.applicationInfoOverride(project)
    val versionTag = root.getChild("version")!!
    majorVersion = applicationInfoOverrides?.majorVersion ?: versionTag.getAttributeValue("major")!!
    minorVersion = applicationInfoOverrides?.minorVersion ?: versionTag.getAttributeValue("minor") ?: "0"
    microVersion = applicationInfoOverrides?.microVersion ?: versionTag.getAttributeValue("micro") ?: "0"
    patchVersion = applicationInfoOverrides?.patchVersion ?: versionTag.getAttributeValue("patch") ?: "0"
    fullVersionFormat = applicationInfoOverrides?.fullVersionFormat ?: versionTag.getAttributeValue("full") ?: "{0}.{1}"
    isEAP = (System.getProperty(BuildOptions.INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_IS_EAP)
             ?: applicationInfoOverrides?.eap
             ?: versionTag.getAttributeValue("eap")).toBoolean()
    versionSuffix = (System.getProperty(BuildOptions.INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_SUFFIX)
                     ?: applicationInfoOverrides?.versionSuffix
                     ?: versionTag.getAttributeValue("suffix")) ?: (if (isEAP) "EAP" else null)
    minorVersionMainPart = minorVersion.takeWhile { it != '.' }
    val namesTag = root.getChild("names")!!
    shortProductName = namesTag.getAttributeValue("product")!!
    val buildTag = root.getChild("build")!!
    val buildNumber = buildTag.getAttributeValue("number")!!
    val productCodeSeparator = buildNumber.indexOf('-')
    var productCode: String? = null
    if (productCodeSeparator != -1) {
      productCode = buildNumber.substring(0, productCodeSeparator)
    }
    @Suppress("DEPRECATION")
    if (productProperties.customProductCode != null) {
      productCode = productProperties.customProductCode
    }
    else if (productProperties.productCode != null && productCode == null) {
      productCode = productProperties.productCode
    }
    this.productCode = productCode!!
    this.majorReleaseDate = run {
      val majorReleaseDate = (System.getProperty(BuildOptions.INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_MAJOR_RELEASE_DATE)
                              ?: applicationInfoOverrides?.majorReleaseDate
                              ?: buildTag.getAttributeValue("majorReleaseDate"))?.takeIf { it.isNotEmpty() }
      when {
        isEAP -> {
          // A launched-only distribution stamps no build date at all (see `computeAppInfoXml`), so its `buildDateInSeconds` -
          // pinned for reproducible archive entries - says nothing about whether the IDE will start.
          if (!buildOptions.isDevDistribution) {
            eapBuildExpirationProblem(
              buildTime = Instant.ofEpochSecond(buildOptions.buildDateInSeconds),
              now = Instant.ofEpochMilli(System.currentTimeMillis()),
            )?.let { problem ->
              reportBuildProblem("Supplied build date is unusable: $problem; distribution won't be able to start")
            }
          }
        }
        !buildOptions.isDevDistribution && (majorReleaseDate == null || majorReleaseDate.startsWith("__")) -> {
          error("majorReleaseDate may be omitted only for EAP")
        }
      }
      formatMajorReleaseDate(majorReleaseDateRaw = majorReleaseDate, buildDateInSeconds = buildOptions.buildDateInSeconds)
    }
    fullProductName = applicationInfoOverrides?.fullProductName ?: namesTag.getAttributeValue("fullname") ?: shortProductName
    edition = (applicationInfoOverrides?.editionName ?: namesTag.getAttributeValue("edition"))?.takeIf { it.isNotEmpty() }
    motto = applicationInfoOverrides?.motto ?: namesTag.getAttributeValue("motto")
    launcherName = namesTag.getAttributeValue("script")!!
    val companyTag = root.getChild("company")!!
    companyName = companyTag.getAttributeValue("name")!!
    shortCompanyName = companyTag.getAttributeValue("shortName") ?: shortenCompanyName(companyName)
    val svgPath = root.getChild("icon")?.getAttributeValue("svg")?.takeIf { it.isNotEmpty() }
    svgRelativePath = if (isEAP) (root.getChild("icon-eap")?.getAttributeValue("svg") ?: svgPath) else svgPath
    svgProductIcons = sequenceOf(root.getChild("icon"), root.getChild("icon-eap"))
      .filterNotNull()
      .flatMap { listOf(it.getAttributeValue("svg"), it.getAttributeValue("svg-small")) }
      .filterNotNull()
      .toList()
  }
}

internal fun computeAppInfoXml(appInfo: ApplicationInfoProperties, context: BuildContext): String {
  val appInfoXmlPath = findApplicationInfoInSources(context.project, context.productProperties)
  val snapshotBuildNumber = SnapshotBuildNumber.VALUE.takeWhile { it != '.' }
  check("${appInfo.majorVersion}${appInfo.minorVersion}".removePrefix("20").take(snapshotBuildNumber.count()) == snapshotBuildNumber) {
    "'major=${appInfo.majorVersion}' and 'minor=${appInfo.minorVersion}' attributes of '$appInfoXmlPath' don't match snapshot build number '$snapshotBuildNumber'"
  }

  val artifactServer = context.proprietaryBuildTools.artifactsServer
  var builtinPluginsRepoUrl = ""
  if (artifactServer != null && context.productProperties.productLayout.prepareCustomPluginRepositoryForPublishedPlugins) {
    builtinPluginsRepoUrl = artifactServer.urlToArtifact(context, "${context.nonBundledPlugins.name}/plugins.xml")!!
    check(!builtinPluginsRepoUrl.startsWith("http:")) {
      "Insecure artifact server: $builtinPluginsRepoUrl"
    }
  }

  val buildDate = ZonedDateTime.ofInstant(Instant.ofEpochSecond(context.options.buildDateInSeconds), ZoneOffset.UTC)
  var patchedAppInfo = BuildUtils.replaceAll(
    text = Files.readString(appInfoXmlPath),
    replacements = buildMap {
      // A launched-only distribution deliberately stamps no build date. It is launched rather than shipped, and it is reused for as
      // long as its inputs are unchanged - so any date written here is a countdown to the day the IDE refuses to start:
      // an EAP build is expired both when it is older than `EAPProfile.getExpirationPeriodDays()` and when its date is
      // more than a day in the future (see `com.intellij.ide.license.impl.UnifiedLicenseManager.initLicenses`).
      // Leaving the placeholder is the platform's own "this build has no build date": `ApplicationInfoImpl.readBuildInfo`
      // skips it and `getBuildTime()` answers the startup time, so such an IDE is always inside its budget.
      // Such a distribution stamps no build number either. `BuildNumber.fromString` treats `__BUILD__` and
      // `__BUILD_NUMBER__` as placeholders and reads the number from `build.txt` of the IDE home.
      if (!context.options.isDevDistribution) {
        put("BUILD_NUMBER", "${appInfo.productCode}-${context.buildNumber}")
        put("BUILD_DATE", buildDate.format(BUILD_DATE_PATTERN))
        put("BUILD", context.buildNumber)
      }
      put("BUILTIN_PLUGINS_URL", builtinPluginsRepoUrl)
    }
      .let { base ->
        context.productProperties.appInfoXmlReplacements?.let { it + base } ?: base
      },
    marker = "__"
  )

  val isEapOverride = System.getProperty(BuildOptions.INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_IS_EAP)
  val suffixOverride = System.getProperty(BuildOptions.INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_SUFFIX)

  val isBranchDefault = System.getProperty(BuildOptions.TEAMCITY_BUILD_BRANCH_IS_DEFAULT, "true").toBoolean()
  val branchName = System.getProperty(BuildOptions.TEAMCITY_BUILD_BRANCH)

  @Suppress("DEPRECATION")
  val appInfoOverride = context.productProperties.applicationInfoOverride(context.project)
  if (isEapOverride != null || suffixOverride != null || appInfoOverride != null || (context.isNightlyBuild && !isBranchDefault && branchName != null)) {
    patchedAppInfo = applyApplicationInfoOverrides(
      originalPatchedAppInfo = patchedAppInfo,
      isEapOverride = isEapOverride,
      suffixOverride = suffixOverride,
      appInfoXmlPath = appInfoXmlPath,
      appInfoOverride = appInfoOverride,
      branchName = branchName,
    )
  }
  return patchedAppInfo
}

internal fun applyApplicationInfoOverrides(
  originalPatchedAppInfo: String,
  isEapOverride: String?,
  suffixOverride: String?,
  appInfoXmlPath: Path,
  @Suppress("DEPRECATION") appInfoOverride: ProductProperties.ApplicationInfoOverrides?,
  branchName: String?,
): String {
  val element = JDOMUtil.load(originalPatchedAppInfo)

  @Suppress("HttpUrlsUsage")
  val namespace = Namespace.getNamespace("http://jetbrains.org/intellij/schema/application-info")

  fun replaceAttribute(element: Element, tag: String, override: String?) {
    if (override != null) {
      element.setAttribute(tag, override)
    }
    else {
      element.removeAttribute(tag)
    }
  }

  if (appInfoOverride != null) {
    val names = element.getChildren("names", namespace).singleOrNull()
                ?: error("Could not find or more than one child element 'names' under root of '$appInfoXmlPath'")

    val version = element.getChildren("version", namespace).singleOrNull()
                  ?: error("Could not find or more than one child element 'version' under root of '$appInfoXmlPath'")

    val build = element.getChildren("build", namespace).singleOrNull()
                ?: error("Could not find or more than one child element 'build' under root of '$appInfoXmlPath'")

    names.setAttribute("fullname", appInfoOverride.fullProductName)
    replaceAttribute(names, "edition", appInfoOverride.editionName)
    replaceAttribute(names, "motto", appInfoOverride.motto)

    replaceAttribute(version, "eap", appInfoOverride.eap)
    replaceAttribute(version, "major", appInfoOverride.majorVersion)
    replaceAttribute(version, "minor", appInfoOverride.minorVersion)
    replaceAttribute(version, "micro", appInfoOverride.microVersion)
    replaceAttribute(version, "patch", appInfoOverride.patchVersion)
    replaceAttribute(version, "full", appInfoOverride.fullVersionFormat)
    replaceAttribute(version, "suffix", appInfoOverride.versionSuffix)

    replaceAttribute(build, "majorReleaseDate", appInfoOverride.majorReleaseDate)

    element.removeChildren("keymap", namespace)
    appInfoOverride.reassignAltClickToMultipleCarets?.let {
      element.addContent(Element("keymap", names.namespace).setAttribute("reassignAltClickToMultipleCarets", it))
    }
  }

  if (isEapOverride != null || suffixOverride != null) {
    val version = element.getChildren("version", namespace).singleOrNull()
                  ?: error("Could not find child element 'version' under root of '$appInfoXmlPath'")
    replaceAttribute(version, "eap", isEapOverride)
    replaceAttribute(version, "suffix", suffixOverride)
  }

  if (branchName != null) {
    val build = element.getChildren("build", namespace).singleOrNull() // for <component xmlns="http://jetbrains.org/intellij/schema/application-info">
                ?: element.getChildren("build").singleOrNull() // for <component>
                ?: error("Could not find child element 'build' under root of '$appInfoXmlPath'")
    replaceAttribute(build, "branchName", branchName)
  }

  return JDOMUtil.write(element)
}

/**
 * The application-info scalars of the distribution of [productProperties], with no build context.
 *
 * The distribution descriptor plan stamps `release_date`, `release_version` and the EAP flag into every produced
 * plugin descriptor, and the assembly stamps the same three from [BuildContext.applicationInfo]. One reader, so the
 * two cannot disagree.
 *
 * [buildDateInSeconds] is the value the descriptor action pins, because an EAP product states no `majorReleaseDate`
 * and [formatMajorReleaseDate] then formats the build date instead.
 */
@Internal
fun loadDevDistributionApplicationInfo(
  project: JpsProject,
  productProperties: ProductProperties,
  buildDateInSeconds: Long,
): ApplicationInfoProperties {
  return ApplicationInfoPropertiesImpl(
    project = project,
    productProperties = productProperties,
    // `isDevDistribution` holds back the EAP expiration report: a distribution launched from Bazel stamps no build date, so a pinned
    // one that is months old says nothing about whether the IDE starts.
    buildOptions = BuildOptions(buildDateInSeconds = buildDateInSeconds, isDevDistribution = true),
  )
}

//copy of ApplicationInfoImpl.shortenCompanyName
private fun shortenCompanyName(name: String) = name.removeSuffix(" s.r.o.").removeSuffix(" Inc.")

fun findApplicationInfoInSources(project: JpsProject, productProperties: ProductProperties): Path {
  val module = checkNotNull(project.findModuleByName(productProperties.applicationInfoModule)) {
    "Cannot find required '${productProperties.applicationInfoModule}' module"
  }
  val appInfoRelativePath = "idea/${productProperties.platformPrefix ?: ""}ApplicationInfo.xml"
  return checkNotNull(module.sourceRoots.asSequence().map { it.path.resolve(appInfoRelativePath) }.firstOrNull { Files.exists(it) }) {
    "Cannot find $appInfoRelativePath in '${module.name}' module"
  }
}

/**
 * The SVG icon of the product in the sources, the file that `layoutShared` of `BuildTasksImpl.kt` copies to
 * `bin/<base>.svg`, for an EAP build when [isEap] is set. `null` when the application info names no icon, or when no
 * file has the name: `findBrandingResource` then fails the build of the product.
 *
 * The application info names the icon as `svgRelativePath` does. The file is in the sources of the application info
 * module, else in a [ProductProperties.brandingResourcePaths] directory, as `findBrandingResource` looks for it.
 */
@Internal
fun findProductSvgIconInSources(project: JpsProject, productProperties: ProductProperties, isEap: Boolean): Path? {
  val appInfoXml = Files.readString(findApplicationInfoInSources(project, productProperties))
  val root = readXmlAsModel((productProperties.appInfoXmlReplacements?.let { BuildUtils.replaceAll(appInfoXml, it) } ?: appInfoXml).encodeToByteArray())
  val svgPath = root.getChild("icon")?.getAttributeValue("svg")?.takeIf { it.isNotEmpty() }
  val relativePath = (if (isEap) root.getChild("icon-eap")?.getAttributeValue("svg") ?: svgPath else svgPath)?.removePrefix("/") ?: return null
  val module = checkNotNull(project.findModuleByName(productProperties.applicationInfoModule))
  val candidates = module.sourceRoots.asSequence().map { it.path } + productProperties.brandingResourcePaths.asSequence()
  return candidates.map { it.resolve(relativePath) }.firstOrNull { Files.exists(it) }
}

@VisibleForTesting
@JvmOverloads
fun formatMajorReleaseDate(majorReleaseDateRaw: String?, buildDateInSeconds: Long = (System.currentTimeMillis() / 1000)): String {
  if (majorReleaseDateRaw == null || majorReleaseDateRaw.startsWith("__")) {
    val buildDate = ZonedDateTime.ofInstant(Instant.ofEpochSecond(buildDateInSeconds), ZoneOffset.UTC)
    return buildDate.format(MAJOR_RELEASE_DATE_PATTERN)
  }
  else {
    try {
      MAJOR_RELEASE_DATE_PATTERN.parse(majorReleaseDateRaw)
      return majorReleaseDateRaw
    }
    catch (_: Exception) {
      return MAJOR_RELEASE_DATE_PATTERN.format(BUILD_DATE_PATTERN.parse(majorReleaseDateRaw))
    }
  }
}
