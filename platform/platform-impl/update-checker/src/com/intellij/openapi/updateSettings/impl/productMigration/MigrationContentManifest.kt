// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.openapi.application.productMigration.DEFAULT_REDIRECT_WIDTH
import com.intellij.openapi.application.productMigration.MAX_REDIRECT_WIDTH
import com.intellij.openapi.application.productMigration.MIN_REDIRECT_WIDTH
import com.intellij.openapi.application.productMigration.MigrationRedirectTexts
import com.intellij.openapi.util.NlsSafe
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlin.math.floor

/** The system property that lets the manifest, its images and the distribution use `file:` URLs. It is for local debugging only. */
private const val ALLOW_FILE_CONTENT_URLS_PROPERTY = "ide.update.migration.allow.file.urls"

private const val SUPPORTED_SCHEMA_MAJOR = 1
private const val ALLOWED_HOST = "jetbrains.com"

/** A redirect can end on a regional mirror, for example `download-cdn.clf.jetbrains.com.cn`. The feed never names a mirror. */
private val ALLOWED_FINAL_HOSTS = listOf(ALLOWED_HOST, "jetbrains.com.cn")

@ApiStatus.Internal
class MigrationImage(val light: String, val dark: String)

@ApiStatus.Internal
class MigrationImages(val sourceLogo: MigrationImage, val targetLogo: MigrationImage, val background: MigrationImage?)

@ApiStatus.Internal
class MigrationLink(val text: @NlsSafe String, val url: String)

/**
 * A benefit of the move: a title, an optional second line, and an optional icon.
 * A benefit with no [icon] shows with a bullet.
 */
@ApiStatus.Internal
class MigrationBenefit(
  val title: @NlsSafe String,
  val detail: @NlsSafe String?,
  /** An icon from the server. It wins over [platformIcon]. */
  val icon: MigrationImage?,
  /** The path of an icon of the IDE, for example `expui/general/language.svg`. */
  val platformIcon: String?,
)

/**
 * The texts of the migration offer in one locale. Each text is plain text, not HTML.
 */
@ApiStatus.Internal
class MigrationOfferTexts(
  val title: @NlsSafe String,
  val body: @NlsSafe String,
  val bullets: List<@NlsSafe String>,
  val learnMore: MigrationLink?,
  val primaryButton: @NlsSafe String,
  val secondaryButton: @NlsSafe String,
  /** When it is not empty, the dialog shows it instead of [bullets]. An older IDE does not know it and shows [bullets]. */
  val benefits: List<MigrationBenefit> = emptyList(),
  /** The width of the offer window in points. The client keeps it between [MIN_OFFER_WIDTH] and [MAX_OFFER_WIDTH]. */
  val width: Int = DEFAULT_OFFER_WIDTH,
)

internal const val MIN_OFFER_WIDTH = 400
internal const val MAX_OFFER_WIDTH = 600
internal const val DEFAULT_OFFER_WIDTH = 500

/**
 * The texts of the notification after the install, in one locale. Each text is plain text, not HTML.
 */
@ApiStatus.Internal
class MigrationReadyTexts(val title: @NlsSafe String, val action: @NlsSafe String)

@ApiStatus.Internal
sealed interface MigrationManifestParseResult {
  /**
   * [ready] is `null` when no locale has a valid `ready` section. The client then uses its generic texts.
   * [redirect] is `null` when no locale has a valid `redirect` section. Then no redirect window shows after the migration.
   */
  class Valid(
    val offer: MigrationOfferTexts,
    val ready: MigrationReadyTexts?,
    val redirect: MigrationRedirectTexts?,
    val images: MigrationImages,
  ) : MigrationManifestParseResult

  class Invalid(val reason: String) : MigrationManifestParseResult
}

/** Parses the content manifest of the migration and selects the offer, the ready and the redirect texts for [locale]. */
@ApiStatus.Internal
fun parseMigrationManifest(
  text: String,
  locale: Locale,
  allowFileUrls: Boolean = isFileContentUrlAllowed(),
): MigrationManifestParseResult {
  val manifest = try {
    json.decodeFromString<ManifestDto>(text)
  }
  catch (e: IllegalArgumentException) {
    return MigrationManifestParseResult.Invalid("malformed JSON: ${e.message}")
  }

  return try {
    val schemaVersion = manifest.schemaVersion ?: invalid("no 'schemaVersion'")
    if (floor(schemaVersion).toInt() != SUPPORTED_SCHEMA_MAJOR) invalid("unsupported 'schemaVersion': ${schemaVersion}")
    val defaultLocale = manifest.defaultLocale?.takeIf { it.isNotBlank() } ?: invalid("no 'defaultLocale'")
    val images = manifest.images?.toModel(allowFileUrls) ?: invalid("no 'images'")
    val candidates = localeCandidates(manifest.locales, locale, defaultLocale)
    val offer = candidates.firstNotNullOfOrNull { it.offer?.toModel(allowFileUrls) }
                ?: invalid("no valid 'offer' for ${locale.toLanguageTag()}")
    val ready = candidates.firstNotNullOfOrNull { it.ready?.toModel() }
    val redirect = candidates.firstNotNullOfOrNull { it.redirect?.toModel() }
    MigrationManifestParseResult.Valid(offer, ready, redirect, images)
  }
  catch (e: InvalidManifestException) {
    MigrationManifestParseResult.Invalid(e.message!!)
  }
}

/**
 * Accepts `https` URLs on `jetbrains.com` and its subdomains. Accepts `file:` URLs only when [allowFileUrls] is true.
 */
@ApiStatus.Internal
fun isAllowedContentUrl(url: String, allowFileUrls: Boolean = isFileContentUrlAllowed()): Boolean =
  isAllowedUrl(url, listOf(ALLOWED_HOST), allowFileUrls)

/**
 * Accepts the final URL of a download after the redirects. It accepts more hosts than [isAllowedContentUrl], so a URL of the feed
 * must pass [isAllowedContentUrl] first.
 */
@ApiStatus.Internal
fun isAllowedFinalContentUrl(url: String, allowFileUrls: Boolean = isFileContentUrlAllowed()): Boolean =
  isAllowedUrl(url, ALLOWED_FINAL_HOSTS, allowFileUrls)

private fun isAllowedUrl(url: String, hosts: List<String>, allowFileUrls: Boolean): Boolean {
  val uri = try {
    URI(url)
  }
  catch (_: URISyntaxException) {
    return false
  }
  return when (uri.scheme?.lowercase(Locale.ROOT)) {
    "https" -> {
      val host = uri.host?.lowercase(Locale.ROOT) ?: return false
      hosts.any { host == it || host.endsWith(".${it}") }
    }
    "file" -> allowFileUrls
    else -> false
  }
}

internal fun isFileContentUrlAllowed(): Boolean = System.getProperty(ALLOW_FILE_CONTENT_URLS_PROPERTY).toBoolean()

/** The locale sections in the match order: the full tag, then the language, then [defaultLocale]. */
private fun localeCandidates(locales: Map<String, LocaleDto>, locale: Locale, defaultLocale: String): List<LocaleDto> {
  return listOf(locale.toLanguageTag(), locale.language, defaultLocale)
    .filter { it.isNotBlank() }
    .distinct()
    .mapNotNull { candidate -> locales.entries.find { it.key.replace('_', '-').equals(candidate, ignoreCase = true) }?.value }
}

private fun ImagesDto.toModel(allowFileUrls: Boolean): MigrationImages {
  return MigrationImages(
    sourceLogo = sourceLogo?.toModel("sourceLogo", allowFileUrls) ?: invalid("no 'images.sourceLogo'"),
    targetLogo = targetLogo?.toModel("targetLogo", allowFileUrls) ?: invalid("no 'images.targetLogo'"),
    background = background?.toModel("background", allowFileUrls),
  )
}

private fun ImageDto.toModel(name: String, allowFileUrls: Boolean): MigrationImage {
  return MigrationImage(
    light = checkedUrl(light ?: invalid("no 'images.${name}.light'"), allowFileUrls),
    dark = checkedUrl(dark ?: invalid("no 'images.${name}.dark'"), allowFileUrls),
  )
}

/**
 * Returns `null` when a text is missing, so that the next locale applies. A URL that is not allowed makes the whole manifest invalid.
 */
private fun OfferDto.toModel(allowFileUrls: Boolean): MigrationOfferTexts? {
  val learnMore = learnMore?.let { link ->
    val text = link.text?.takeIf { it.isNotBlank() } ?: return null
    MigrationLink(text, checkedUrl(link.url ?: return null, allowFileUrls))
  }
  val benefits = benefits.map { benefit ->
    MigrationBenefit(
      title = benefit.title?.takeIf { it.isNotBlank() } ?: return null,
      detail = benefit.detail?.takeIf { it.isNotBlank() },
      icon = benefit.icon?.toModel("benefits.icon", allowFileUrls),
      platformIcon = benefit.platformIcon?.takeIf { it.startsWith("expui/") && it.endsWith(".svg") && ".." !in it },
    )
  }
  return MigrationOfferTexts(
    title = title?.takeIf { it.isNotBlank() } ?: return null,
    body = body?.takeIf { it.isNotBlank() } ?: return null,
    bullets = bullets.takeIf { list -> list.none { it.isBlank() } } ?: return null,
    learnMore = learnMore,
    primaryButton = primaryButton?.takeIf { it.isNotBlank() } ?: return null,
    secondaryButton = secondaryButton?.takeIf { it.isNotBlank() } ?: return null,
    benefits = benefits,
    width = (width ?: DEFAULT_OFFER_WIDTH).coerceIn(MIN_OFFER_WIDTH, MAX_OFFER_WIDTH),
  )
}

/** Returns `null` when a text is missing, so that the next locale applies. */
private fun ReadyDto.toModel(): MigrationReadyTexts? {
  return MigrationReadyTexts(
    title = title?.takeIf { it.isNotBlank() } ?: return null,
    action = action?.takeIf { it.isNotBlank() } ?: return null,
  )
}

/** Returns `null` when a text is missing, so that the next locale applies. */
private fun RedirectDto.toModel(): MigrationRedirectTexts? {
  return MigrationRedirectTexts(
    windowTitle = windowTitle?.takeIf { it.isNotBlank() } ?: return null,
    title = title?.takeIf { it.isNotBlank() } ?: return null,
    body = body?.takeIf { it.isNotBlank() } ?: return null,
    primaryButton = primaryButton?.takeIf { it.isNotBlank() } ?: return null,
    width = (width ?: DEFAULT_REDIRECT_WIDTH).coerceIn(MIN_REDIRECT_WIDTH, MAX_REDIRECT_WIDTH),
    cancelButton = cancelButton?.takeIf { it.isNotBlank() },
  )
}

private fun checkedUrl(url: String, allowFileUrls: Boolean): String {
  if (!isAllowedContentUrl(url, allowFileUrls)) invalid("URL is not allowed: ${url}")
  return url
}

private class InvalidManifestException(reason: String) : Exception(reason)

private fun invalid(reason: String): Nothing = throw InvalidManifestException(reason)

private val json = Json { ignoreUnknownKeys = true }

@Serializable
private class ManifestDto(
  val schemaVersion: Double? = null,
  val defaultLocale: String? = null,
  val images: ImagesDto? = null,
  val locales: Map<String, LocaleDto> = emptyMap(),
)

@Serializable
private class ImagesDto(val sourceLogo: ImageDto? = null, val targetLogo: ImageDto? = null, val background: ImageDto? = null)

@Serializable
private class ImageDto(val light: String? = null, val dark: String? = null)

@Serializable
private class LocaleDto(val offer: OfferDto? = null, val ready: ReadyDto? = null, val redirect: RedirectDto? = null)

@Serializable
private class OfferDto(
  val title: String? = null,
  val body: String? = null,
  val bullets: List<String> = emptyList(),
  val benefits: List<BenefitDto> = emptyList(),
  val width: Int? = null,
  val learnMore: LinkDto? = null,
  val primaryButton: String? = null,
  val secondaryButton: String? = null,
)

@Serializable
private class BenefitDto(val title: String? = null, val detail: String? = null, val icon: ImageDto? = null, val platformIcon: String? = null)

@Serializable
private class ReadyDto(val title: String? = null, val action: String? = null)

@Serializable
private class RedirectDto(
  val windowTitle: String? = null,
  val title: String? = null,
  val body: String? = null,
  val primaryButton: String? = null,
  val width: Int? = null,
  val cancelButton: String? = null,
)

@Serializable
private class LinkDto(val text: String? = null, val url: String? = null)
