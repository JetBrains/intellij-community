package com.intellij.driver.sdk

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.utility
import com.intellij.driver.model.RdTarget

@Remote("com.intellij.openapi.roots.ModuleRootManager")
interface ModuleRootManager {
  fun getInstance(module: Module): ModuleRootManager
  fun getContentEntries(): Array<ContentEntry>
  fun getOrderEntries(): Array<OrderEntry>
}

@Remote("com.intellij.openapi.roots.OrderEntry")
interface OrderEntry {
  fun getPresentableName(): String
}

@Remote("com.intellij.openapi.roots.ContentEntry")
interface ContentEntry {
  fun getFile(): VirtualFile
}

fun Driver.getContentEntries(module: Module): List<ContentEntry> {
  return utility<ModuleRootManager>().getInstance(module).getContentEntries().toList()
}
fun Driver.getOrderEntries(module: Module): List<OrderEntry> {
  return utility<ModuleRootManager>(rdTarget = RdTarget.BACKEND).getInstance(module).getOrderEntries().toList()
}

/** The presentable names of the order entries of every module of [project], for example the name of the module SDK. */
fun Driver.moduleOrderEntryNames(project: Project = singleProject()): List<String> = withReadAction {
  getModules(project).flatMap { module -> getOrderEntries(module).map { it.getPresentableName() } }
}
