// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.web.staticSymbols

import com.intellij.AbstractBundle
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.polySymbols.context.PolyContextPackage
import com.intellij.polySymbols.framework.FrameworkId
import com.intellij.polySymbols.utils.PolySymbolTypeSupport
import org.jetbrains.annotations.Nls
import java.util.MissingResourceException
import javax.swing.Icon

/**
 * The library of static web symbols. It has the role of the header of a web-types file.
 *
 * The documentation of a symbol shows the [name] of the library, and the version of the [versionPackage], if the package is installed.
 * A symbol keeps only the key of its description, and the [bundle] gives the text in the Markdown syntax.
 * The library is immutable, so declare each library once, as a constant.
 */
class StaticWebSymbolLibrary(
  /** The name of the library in the documentation, as the `name` of a web-types file. */
  val name: String,
  /** The bundle that holds the descriptions of the symbols, in the Markdown syntax. */
  val bundle: AbstractBundle,
  /** The framework of the symbols. A symbol with a framework matches only a context of the same framework or of no framework. */
  val framework: FrameworkId? = null,
  /** The icon of each symbol, as the `default-icon` of a web-types file. */
  val icon: Icon? = null,
  /** True if the documentation of a symbol shows no icon. */
  val docHideIcon: Boolean = false,
  /** The package that gives the version of the library in the documentation. */
  val versionPackage: PolyContextPackage<*>? = null,
  /**
   * Gives the type support that resolves the JS types of the symbols, or `null` if the JS types are not available.
   * The JS types are often available only on the backend, so the library asks for the type support at each use.
   */
  val typeSupport: () -> PolySymbolTypeSupport? = { null },
) {

  /**
   * Gives the text of the [key] from the [bundle] as it is.
   * The text skips the mnemonic processing of a bundle message, which removes a `&` character, also in a code sample.
   * A missing key logs an error and gives `!key!`, as a bundle message does.
   */
  internal fun text(key: String): @Nls String =
    try {
      bundle.getResourceBundle().getString(key)
    }
    catch (e: MissingResourceException) {
      thisLogger().error("The bundle of the static web symbol library $name has no key $key", e)
      "!$key!"
    }

  override fun toString(): String =
    name
}
