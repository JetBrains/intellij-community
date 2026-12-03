// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.platform.productMode.ProductMode
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.LinuxDistributionCustomizer
import org.jetbrains.intellij.build.MacDistributionCustomizer
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.WindowsDistributionCustomizer
import java.nio.file.Path
import kotlin.io.path.exists

internal fun locateIcoFileForWindowsLauncher(customizer: WindowsDistributionCustomizer, context: BuildContext): Path {
  return locateIcoFileForWindowsLauncher(customizer, context.productProperties, context.applicationInfo.isEAP)
}

/** The icon of the Windows launcher of [properties], `bin/<base>.ico`, for an EAP build when [isEap] is set. */
@Suppress("DEPRECATION")
@ApiStatus.Internal
fun locateIcoFileForWindowsLauncher(customizer: WindowsDistributionCustomizer, properties: ProductProperties, isEap: Boolean): Path {
  if (properties.productMode == ProductMode.FRONTEND) {
    val frontendIcoPath = locateFrontendImageFile(WINDOWS_ICO_FRONTEND_PATH, WINDOWS_ICO_FRONTEND_EAP_PATH, properties.imagesDirectoryPath, isEap)
    if (frontendIcoPath != null) {
      return frontendIcoPath
    }
  }
  if (isEap) {
    val eapIcoPath = customizer.icoPathForEAP ?: properties.imagesDirectoryPath?.resolve(WINDOWS_ICO_EAP_PATH)?.takeIf { it.exists() }
    if (eapIcoPath != null) {
      return eapIcoPath
    }
  }
  return customizer.icoPath ?: properties.imagesDirectoryPath?.resolve(WINDOWS_ICO_PATH)
         ?: error("Path to ico file is not specified")
}

/** The icon of the macOS app of [properties], for an EAP build when [isEap] is set. */
@Suppress("DEPRECATION")
internal fun locateIcnsForMacApp(customizer: MacDistributionCustomizer, properties: ProductProperties, isEap: Boolean): Path {
  if (properties.productMode == ProductMode.FRONTEND) {
    val frontendIcnsPath = locateIcnsForFrontendMacApp(properties.imagesDirectoryPath, isEap)
    if (frontendIcnsPath != null) {
      return frontendIcnsPath
    }
  }
  if (isEap) {
    val eapIcnsPath = customizer.icnsPathForEAP ?: properties.imagesDirectoryPath?.resolve(MAC_ICNS_EAP_PATH)?.takeIf { it.exists() }
    if (eapIcnsPath != null) {
      return eapIcnsPath
    }
  }
  return customizer.icnsPath ?: properties.imagesDirectoryPath?.resolve(MAC_ICNS_PATH) ?: error("Path to icns file is not specified")
}

internal fun locateIcnsForFrontendMacApp(context: BuildContext): Path? {
  return locateIcnsForFrontendMacApp(context.productProperties.imagesDirectoryPath, context.applicationInfo.isEAP)
}

/** The icon of the macOS app of the embedded frontend in [imagesDirectoryPath], or `null` without one. */
internal fun locateIcnsForFrontendMacApp(imagesDirectoryPath: Path?, isEap: Boolean): Path? {
  return locateFrontendImageFile(MAC_ICNS_FRONTEND_PATH, MAC_ICNS_FRONTEND_EAP_PATH, imagesDirectoryPath, isEap)
}

@Suppress("DEPRECATION")
internal fun locateDmgImageForMacApp(customizer: MacDistributionCustomizer, context: BuildContext): Path {
  if (context.applicationInfo.isEAP) {
    val eapDmgImagePath = customizer.dmgImagePathForEAP ?: context.productProperties.imagesDirectoryPath?.resolve(MAC_DMG_BACKGROUND_EAP_PATH)?.takeIf { it.exists() }
    if (eapDmgImagePath != null) {
      return eapDmgImagePath
    }
  }
  return customizer.dmgImagePath ?: context.productProperties.imagesDirectoryPath?.resolve(MAC_DMG_BACKGROUND_PATH)
         ?: error("Path to background image for DMG is not specified")
}

internal fun locateIconForLinuxLauncher(customizer: LinuxDistributionCustomizer, context: BuildContext): Path? {
  return locateIconForLinuxLauncher(customizer, context.productProperties, context.applicationInfo.isEAP)
}

/** The icon of the Linux launcher of [properties], `bin/<base>.png`, for an EAP build when [isEap] is set, or `null`. */
@Suppress("DEPRECATION")
@ApiStatus.Internal
fun locateIconForLinuxLauncher(customizer: LinuxDistributionCustomizer, properties: ProductProperties, isEap: Boolean): Path? {
  if (properties.productMode == ProductMode.FRONTEND) {
    val frontendIconPath = locateFrontendImageFile(LINUX_PRODUCT_FRONTEND_PNG_PATH, LINUX_PRODUCT_FRONTEND_EAP_PNG_PATH, properties.imagesDirectoryPath, isEap)
    if (frontendIconPath != null) {
      return frontendIconPath
    }
  }
  if (isEap) {
    val eapIconPath = customizer.iconPngPathForEAP ?: properties.imagesDirectoryPath?.resolve(LINUX_PRODUCT_EAP_PNG_PATH)?.takeIf { it.exists() }
    if (eapIconPath != null) {
      return eapIconPath
    }
  }
  return customizer.iconPngPath ?: properties.imagesDirectoryPath?.resolve(LINUX_PRODUCT_PNG_PATH)
}

@ApiStatus.Internal
fun locateProductFrontendSvgFile(context: BuildContext, forEap: Boolean): Path {
  return locateProductFrontendImageFile(filePath = PRODUCT_FRONTEND_SVG_PATH, eapFilePath = PRODUCT_FRONTEND_EAP_SVG_PATH, forEap = forEap, context = context)
}

@ApiStatus.Internal
fun locateProduct16FrontendSvgFile(context: BuildContext, forEap: Boolean): Path {
  return locateProductFrontendImageFile(filePath = PRODUCT_16_FRONTEND_SVG_PATH, eapFilePath = PRODUCT_16_FRONTEND_EAP_SVG_PATH, forEap = forEap, context = context)
}

private fun locateProductFrontendImageFile(filePath: String, eapFilePath: String, forEap: Boolean, context: BuildContext): Path {
  val imagesDirectoryPath = context.productProperties.imagesDirectoryPath ?: error("ProductProperties.imagesDirectoryPath is not specified")
  if (forEap) {
    val eapImagePath = imagesDirectoryPath.resolve(eapFilePath)
    if (eapImagePath.exists()) {
      return eapImagePath
    }
  }
  val imageFile = imagesDirectoryPath.resolve(filePath)
  require(imageFile.exists()) { "File '$filePath' doesn't exist in '$imagesDirectoryPath'" }
  return imageFile
}

/** Whether [imagesDirectoryPath] has the icon the macOS app of the embedded frontend shows, see [locateIcnsForFrontendMacApp]. */
internal fun hasIcnsForFrontendMacApp(imagesDirectoryPath: Path?, isEap: Boolean): Boolean {
  return locateIcnsForFrontendMacApp(imagesDirectoryPath, isEap) != null
}

private fun locateFrontendImageFile(filePath: String, eapFilePath: String, imagesDirectoryPath: Path?, isEap: Boolean): Path? {
  imagesDirectoryPath ?: return null
  if (isEap) {
    val eapImagePath = imagesDirectoryPath.resolve(eapFilePath)
    if (eapImagePath.exists()) {
      return eapImagePath
    }
  }
  return imagesDirectoryPath.resolve(filePath).takeIf { it.exists() }
}

private const val PRODUCT_FRONTEND_SVG_PATH = "product_frontend.svg"
private const val PRODUCT_16_FRONTEND_SVG_PATH = "product_16_frontend.svg"
private const val PRODUCT_FRONTEND_EAP_SVG_PATH = "product_frontend_EAP.svg"
private const val PRODUCT_16_FRONTEND_EAP_SVG_PATH = "product_16_frontend_EAP.svg"
private const val WINDOWS_ICO_EAP_PATH = "win/product_EAP.ico"
private const val WINDOWS_ICO_PATH = "win/product.ico"
private const val WINDOWS_ICO_FRONTEND_EAP_PATH = "win/product_frontend_EAP.ico"
private const val WINDOWS_ICO_FRONTEND_PATH = "win/product_frontend.ico"
private const val MAC_ICNS_EAP_PATH = "mac/product_EAP.icns"
private const val MAC_ICNS_PATH = "mac/product.icns"
private const val MAC_ICNS_FRONTEND_EAP_PATH = "mac/product_frontend_EAP.icns"
private const val MAC_ICNS_FRONTEND_PATH = "mac/product_frontend.icns"
private const val MAC_DMG_BACKGROUND_EAP_PATH = "mac/dmg_background_EAP.tiff"
private const val MAC_DMG_BACKGROUND_PATH = "mac/dmg_background.tiff"
private const val LINUX_PRODUCT_EAP_PNG_PATH = "linux/product_128_EAP.png"
private const val LINUX_PRODUCT_PNG_PATH = "linux/product_128.png"
private const val LINUX_PRODUCT_FRONTEND_EAP_PNG_PATH = "linux/product_128_frontend_EAP.png"
private const val LINUX_PRODUCT_FRONTEND_PNG_PATH = "linux/product_128_frontend.png"

internal fun verifyThatProductImageFilesExist(imagesDirectoryPath: Path, context: BuildContext) {
  if (context.windowsDistributionCustomizer != null) {
    checkFileExists(imagesDirectoryPath, WINDOWS_ICO_PATH, context)
  }
  if (context.macDistributionCustomizer != null) {
    checkFileExists(imagesDirectoryPath, MAC_ICNS_PATH, context)
    checkFileExists(imagesDirectoryPath, MAC_DMG_BACKGROUND_PATH, context)
  }
  if (context.linuxDistributionCustomizer != null) {
    checkFileExists(imagesDirectoryPath, LINUX_PRODUCT_PNG_PATH, context)
  }
  if (context.productProperties.productMode == ProductMode.FRONTEND) {
    checkFileExists(imagesDirectoryPath, PRODUCT_FRONTEND_SVG_PATH, context)
    checkFileExists(imagesDirectoryPath, PRODUCT_16_FRONTEND_SVG_PATH, context)
  }
}

private fun checkFileExists(imagesDirectoryPath: Path, relativePath: String, context: BuildContext) {
  if (!imagesDirectoryPath.resolve(relativePath).exists()) {
    context.messages.logErrorAndThrow("Required file '$relativePath' doesn't exist in '$imagesDirectoryPath' specified in ProductProperties.imagesDirectoryPath")
  }
}
