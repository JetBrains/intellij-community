// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.jetbrains.python.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.module.Module
import com.intellij.util.xmlb.XmlSerializerUtil
import com.jetbrains.python.project.impl.PyProjectService
import org.jetbrains.annotations.ApiStatus
import java.util.function.Consumer

private val logger = fileLogger()

private val service get() = ApplicationManager.getApplication().service<PyProjectService>()

/**
 * The key of one kind of settings of a [PyProject], such as the test runner. The host of the project stores the state
 * of the key. A module keeps it in its `.iml` file, in the component with the name [id].
 *
 * @param stateClass the class of the state. The state is a bean that `XmlSerializer` writes.
 * @param newState gives a new state with the default values. A project with no stored state reads it.
 * @param template gives the state of the settings for new projects, which the application keeps. It is the state
 *   itself and not a copy.
 */
class PyProjectSettingsKey<S : Any>(
  val id: String,
  val stateClass: Class<S>,
  val newState: () -> S,
  private val template: () -> S,
) {
  /** The store of the state of [pyProject]. */
  fun storeOf(pyProject: PyProject): PyProjectSettingsStore<S> = ProjectStore(pyProject, this)

  /**
   * The store of the state of the Python project of [module], see [asPyProjectCandidate]. A missing module, or a module
   * that cannot store settings, gives [templateStore]. A module that no Python project holds gives a store with the
   * default state, and that store keeps no write.
   */
  fun storeOf(module: Module?): PyProjectSettingsStore<S> {
    if (module == null || !module.canStoreSettings()) return templateStore()
    return module.asPyProjectCandidate()?.let(::storeOf) ?: NoProjectStore(newState)
  }

  /** The store of the settings for new projects. */
  fun templateStore(): PyProjectSettingsStore<S> = TemplateStore(template)

  /** Whether [pyProject] stores a state of this key. */
  fun hasStoredState(pyProject: PyProject): Boolean = service.readSettings(pyProject, this) != null

  /**
   * Gives [pyProject] a copy of the settings for new projects as its first state. A project that stores a state keeps
   * it, because a directory can bring its own settings.
   */
  fun applyTemplate(pyProject: PyProject) {
    if (!hasStoredState(pyProject)) service.writeSettings(pyProject, this, XmlSerializerUtil.createCopy(template()))
  }
}

/**
 * The place of the state of one [PyProjectSettingsKey]: a Python project, the settings for new projects, or no place.
 * See [PyProjectSettingsKey.storeOf].
 */
sealed interface PyProjectSettingsStore<S : Any> {
  /**
   * The state. For a project it is a new copy, so a change of it has no effect until [write]. For the settings for new
   * projects it is the state itself, so a change of it takes effect at once.
   */
  fun read(): S

  /** Stores [state]. */
  fun write(state: S)

  /** Reads the state, applies [change] to it, and stores it. */
  fun update(change: Consumer<S>) {
    val state = read()
    change.accept(state)
    write(state)
  }
}

private class ProjectStore<S : Any>(private val pyProject: PyProject, private val key: PyProjectSettingsKey<S>) : PyProjectSettingsStore<S> {
  /** A project with no stored state reads the default state. */
  override fun read(): S = service.readSettings(pyProject, key) ?: key.newState()

  override fun write(state: S) {
    service.writeSettings(pyProject, key, state)
  }
}

/** The application keeps the state that [template] gives, and it saves that state. */
private class TemplateStore<S : Any>(private val template: () -> S) : PyProjectSettingsStore<S> {
  override fun read(): S = template()

  override fun write(state: S) {
    val kept = template()
    if (state !== kept) XmlSerializerUtil.copyBean(state, kept)
  }
}

/** The store of a module that no Python project holds. */
private class NoProjectStore<S : Any>(private val newState: () -> S) : PyProjectSettingsStore<S> {
  override fun read(): S = newState()

  override fun write(state: S) {
    logger.warn("No Python project holds the module, so the change of its settings is not stored")
  }
}
