// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.framework

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.KeyedExtensionCollector
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.PolySymbolQualifiedName
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.framework.PolySymbolFramework.Companion.KIND_FRAMEWORK
import com.intellij.polySymbols.framework.impl.PolySymbolFrameworkRegistrationExtensionPoint
import com.intellij.polySymbols.query.PolySymbolNamesProvider
import com.intellij.psi.PsiElement
import org.jetbrains.annotations.Nls
import javax.swing.Icon

typealias FrameworkId = String

val PolyContext.framework: FrameworkId?
  get() = this[KIND_FRAMEWORK]

abstract class PolySymbolFramework {

  lateinit var id: String
    internal set

  // required to accommodate com.intellij.javascript.web.common.WebFramework.UnregisteredWebFramework
  protected fun setIdFromAnotherModule(id: String) {
    this.id = id
  }

  @get:Nls
  abstract val displayName: String

  open val icon: Icon?
    get() = null

  open fun getNames(qualifiedName: PolySymbolQualifiedName, target: PolySymbolNamesProvider.Target): List<String> = emptyList()

  fun isInContext(location: PsiElement): Boolean = PolyContext.get(KIND_FRAMEWORK, location) == id

  fun isInContext(location: VirtualFile, project: Project): Boolean = PolyContext.get(KIND_FRAMEWORK, location, project) == id

  companion object {

    internal val EP_NAME: ExtensionPointName<PolySymbolFrameworkRegistrationExtensionPoint<*>> =
      ExtensionPointName("com.intellij.polySymbols.framework")

    private val WEB_FRAMEWORK_EP = object : KeyedExtensionCollector<PolySymbolFramework, String>(EP_NAME.name) {
      val all get() = extensions.asSequence().map { it.instance }
    }

    const val KIND_FRAMEWORK: String = "framework"

    @JvmStatic
    fun get(id: String): PolySymbolFramework = WEB_FRAMEWORK_EP.findSingle(id) ?: UnregisteredWebFramework(id)

    @JvmStatic
    fun inLocation(location: VirtualFile, project: Project): PolySymbolFramework? =
      PolyContext.get(KIND_FRAMEWORK, location, project)?.let { get(it) }

    @JvmStatic
    fun inLocation(location: PsiElement): PolySymbolFramework? = PolyContext.get(KIND_FRAMEWORK, location)?.let { get(it) }

    @JvmStatic
    val all: List<PolySymbolFramework>
      get() = WEB_FRAMEWORK_EP.all.toList()

    @JvmStatic
    internal val allAsSequence: Sequence<PolySymbolFramework>
      get() = WEB_FRAMEWORK_EP.all

  }

  private class UnregisteredWebFramework(id: String) : PolySymbolFramework() {
    init {
      this.id = id
    }

    override val displayName: String
      get() = id

  }

}