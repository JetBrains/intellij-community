// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import com.intellij.platform.icons.ImageResourceLocation
import com.intellij.platform.icons.impl.patchers.AUTHORED_STROKE_VARIANT_SUFFIX
import com.intellij.platform.icons.impl.rendering.DefaultImageModifiers
import com.intellij.platform.icons.rendering.ImageModifiers
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.foundation.InternalJewelApi

// TODO: Replace with ModuleImageResourceLocation and custom Loader for it
/**
 * An [ImageResourceLocation] that loads image bytes from a classpath resource at [path] using [classLoader], applying
 * dark-mode path modifiers.
 */
@InternalJewelApi
@ApiStatus.Internal
public class PathImageResourceLocation(public val path: String, public val classLoader: ClassLoader?) :
    ImageResourceLocation {
    /**
     * Loads and returns the raw bytes of the image resource, applying dark-mode path modifiers from [imageModifiers] if
     * present.
     *
     * @param imageModifiers Optional image modifiers (e.g., dark mode) used to select the correct resource path.
     */
    public fun loadData(imageModifiers: ImageModifiers?): ByteArray = resolve(imageModifiers).data

    /** Resolves which of this location's files [imageModifiers] calls for, and reads it. */
    internal fun resolve(imageModifiers: ImageModifiers?): ResolvedImageResource {
        val knownMods =
            imageModifiers as? DefaultImageModifiers
                ?: return ResolvedImageResource(
                    data = readOrNull(path) ?: error("Resource not found: $path"),
                    isAuthoredStrokeVariant = false,
                )
        return resolve(stroked = knownMods.stroke != null, isDark = knownMods.isDark)
    }

    /**
     * Resolves the file a stroked or dark icon is read from.
     *
     * A stroked icon prefers its hand-authored stroke variant, which is a separate drawing of the same glyph rather
     * than a recolor of this one, and falls back to the base file for the icons that ship no such variant. Either way
     * it loads light artwork, matching the Swing frontend: the stroke palette describes the light variants, so a
     * `_dark` variant would come back with colors it does not know and would be left in its authored color instead of
     * being recolored.
     *
     * A dark icon without its own `_dark` file takes the base file, as the legacy icons do.
     */
    internal fun resolve(stroked: Boolean, isDark: Boolean): ResolvedImageResource {
        if (stroked) {
            val strokeData = resolveStrokeVariant()
            if (strokeData != null) return ResolvedImageResource(strokeData, isAuthoredStrokeVariant = true)
        }

        if (isDark && !stroked) {
            val darkData = readOrNull(variantPath(DARK_SUFFIX))
            if (darkData != null) return ResolvedImageResource(darkData, isAuthoredStrokeVariant = false)
        }
        val data = readOrNull(path) ?: error("Resource not found: $path")
        return ResolvedImageResource(data, isAuthoredStrokeVariant = false)
    }

    /** Reads the hand-authored stroke variant of this location, or gives `null` if it does not exist. */
    internal fun resolveStrokeVariant(): ByteArray? = readOrNull(variantPath(AUTHORED_STROKE_VARIANT_SUFFIX))

    /**
     * Resolves the bitmap files of this location for a normal and a retina display, in the order of the legacy icon
     * loader (`ImageDescriptor.kt`). A retina display prefers a `@2x` file, and a normal display prefers a file without
     * `@2x`. A dark icon prefers a dark file and falls back to a light file. This function reads each file one time at
     * most.
     *
     * The retina bitmap is only a `@2x` file of a normal bitmap that is not `@2x`. Thus a dark icon with a `_dark` file
     * and only a light `@2x` file has no retina bitmap, and the paint does not mix dark and light artwork.
     *
     * @return `null` if no file exists
     */
    internal fun resolveBitmaps(isDark: Boolean): ResolvedBitmaps? {
        // a file that does not exist is kept as null, so it is not read again
        val reads = HashMap<String, ByteArray?>()
        fun read(suffix: String): ByteArray? =
            if (suffix in reads) reads[suffix] else readOrNull(variantPath(suffix)).also { reads[suffix] = it }

        fun first(suffixes: List<String>): ResolvedBitmap? =
            suffixes.firstNotNullOfOrNull { suffix ->
                read(suffix)?.let { ResolvedBitmap(it, scale = if (RETINA_SUFFIX in suffix) 2 else 1) }
            }

        val normalDark = listOf(DARK_SUFFIX, DARK_SUFFIX + RETINA_SUFFIX, RETINA_SUFFIX + DARK_SUFFIX)
        val retinaDark = listOf(RETINA_SUFFIX + DARK_SUFFIX, DARK_SUFFIX + RETINA_SUFFIX, DARK_SUFFIX)
        val normalLight = listOf("", RETINA_SUFFIX)
        val retinaLight = listOf(RETINA_SUFFIX, "")
        val normal = first(if (isDark) normalDark + normalLight else normalLight) ?: return null
        val retina =
            if (normal.scale == 1)
                first(if (isDark) retinaDark + retinaLight else retinaLight)?.takeIf { it.scale == 2 }
            else null
        return ResolvedBitmaps(normal, retina)
    }

    /**
     * The path of the variant of this location with [suffix] before the extension, for example `icons/run_dark.png` for
     * `icons/run.png`. An empty [suffix] gives [path] as it is. A path in the root of the class loader stays without a
     * leading slash, because a class loader does not find a resource path with a leading slash.
     */
    private fun variantPath(suffix: String): String {
        if (suffix.isEmpty()) return path
        val nameStart = path.lastIndexOf('/') + 1
        val dot = path.lastIndexOf('.')
        return if (dot < nameStart) path + suffix else path.substring(0, dot) + suffix + path.substring(dot)
    }

    /** Whether the base file of this location exists. A `_dark` or `_stroke` variant of it is not checked. */
    internal fun exists(): Boolean {
        val url = if (classLoader != null) classLoader.getResource(path) else ClassLoader.getSystemResource(path)
        return url != null
    }

    private fun readOrNull(path: String): ByteArray? {
        val resourceStream =
            if (classLoader != null) {
                classLoader.getResourceAsStream(path)
            } else ClassLoader.getSystemResourceAsStream(path)
        return resourceStream?.use { it.readBytes() }
    }
}

/** The bytes a [PathImageResourceLocation] resolved to, and which of its files they came from. */
internal class ResolvedImageResource(val data: ByteArray, val isAuthoredStrokeVariant: Boolean)

/** The bytes of a bitmap file and its [scale]: 2 for a `@2x` file, 1 for another file. */
internal class ResolvedBitmap(val data: ByteArray, val scale: Int)

/** The [normal] bitmap of a location, and its [retina] bitmap, or `null` if it has none. */
internal class ResolvedBitmaps(val normal: ResolvedBitmap, val retina: ResolvedBitmap?)

/** The suffix of the file name of a dark variant, for example `run_dark.svg`. */
internal const val DARK_SUFFIX: String = "_dark"

/** The suffix of the file name of a bitmap for a retina display, for example `run@2x.png`. */
internal const val RETINA_SUFFIX: String = "@2x"
