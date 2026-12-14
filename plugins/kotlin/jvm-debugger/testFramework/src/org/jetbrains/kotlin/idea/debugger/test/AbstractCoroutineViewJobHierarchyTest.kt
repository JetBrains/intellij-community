// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import org.jetbrains.kotlin.idea.debugger.coroutine.data.CoroutineInfoData
import org.jetbrains.kotlin.idea.debugger.coroutine.proxy.CoroutineDebugProbesProxy
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences

/** The base of the generated tests that print the job hierarchy of the coroutines at the first stop. */
abstract class AbstractCoroutineViewJobHierarchyTest(options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions()) {
    protected val kotlinDebugger: KotlinDebuggerTestFixture by kotlinDebuggerTestFixture(options)

    /** Runs the test of [testDataFilePath]. The generated `@Test` methods call it. */
    protected fun runTest(testDataFilePath: String) {
        kotlinDebugger.runTest(javaClass, testDataFilePath, ::doMultiFileTest)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        kotlinDebugger.doOnBreakpoint {
            val suspendContext = this
            try {
                val coroutineDebugProxy = CoroutineDebugProbesProxy(suspendContext)
                val coroutineCache = coroutineDebugProxy.dumpCoroutines()
                if (coroutineCache.isOk()) {
                    val cache = coroutineCache.cache
                    val isHierarchyBuilt = coroutineDebugProxy.fetchAndSetJobNamesAndJobUniqueIds(cache)
                    if (isHierarchyBuilt) {
                        printCoroutinesJobHierarchy(cache)
                    } else {
                        printCoroutineInfos(cache)
                    }
                }
            } finally {
                kotlinDebugger.resume(suspendContext)
            }
        }
    }

    private fun printCoroutineInfos(infos: List<CoroutineInfoData>) {
        for (info in infos) {
            kotlinDebugger.out(0, info.name + " " + info.state)
        }
    }

    private fun printCoroutinesJobHierarchy(coroutines: List<CoroutineInfoData>) {
        val rootCoroutines = coroutines.filter { it.parentJobId == null }
        val parentIdToChildCoroutines = coroutines.filter { it.parentJobId != null }.groupBy { it.parentJobId!! }
        kotlinDebugger.out(0, "==== Hierarchy of coroutines =====")
        for (rootCoroutine in rootCoroutines) {
            printInfo(rootCoroutine, parentIdToChildCoroutines, 0)
        }
    }

    private fun printInfo(info: CoroutineInfoData, parentIdToChildCoroutines: Map<Long, List<CoroutineInfoData>>, indent: Int) {
        kotlinDebugger.out(indent, info.name)
        val children = parentIdToChildCoroutines[info.jobId] ?: emptyList()
        for (child in children) {
            printInfo(child, parentIdToChildCoroutines, indent + 1)
        }
    }
}
