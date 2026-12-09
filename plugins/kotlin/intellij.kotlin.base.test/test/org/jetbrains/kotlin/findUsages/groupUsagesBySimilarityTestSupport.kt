// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GroupUsagesBySimilarityTestSupport")

package org.jetbrains.kotlin.findUsages

import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.testFramework.assertEqualsToFile
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.UsageInfoToUsageConverter
import com.intellij.usages.similarity.clustering.ClusteringSearchSession
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.findUsages.similarity.KotlinUsageSimilarityFeaturesProvider
import java.io.File

/**
 * Configures the test file [testFile] in the test data directory of [fixture], and finds the usages of the declaration at the caret.
 * Then it groups the usages by similarity, and compares the clusters with the `<name>.results.txt` file.
 */
@TestOnly
suspend fun doGroupUsagesBySimilarityTest(fixture: CodeInsightTestFixture, testFile: File) {
    fixture.configureByFile(testFile.name)
    val usages = findUsages(readAction { fixture.elementAtCaret }, null, false, fixture.project)
    val session = ClusteringSearchSession()
    readActionBlocking {
        usages.forEach { usage ->
            val u = UsageInfoToUsageConverter.convertToSimilarUsage(arrayOf(fixture.elementAtCaret), usage, session)
            (u as UsageInfo2UsageAdapter).updateCachedPresentation()
        }
    }

    val file = File(fixture.testDataPath, testFile.nameWithoutExtension + ".results.txt")
    assertEqualsToFile("", file, session.clusters.toString())
}

/**
 * Configures the test file [testFile] in the test data directory of [fixture], and computes the similarity features of the reference at the caret.
 * Then it compares the features with the `<name>.features.txt` file.
 */
@TestOnly
suspend fun doUsageSimilarityFeaturesTest(fixture: CodeInsightTestFixture, testFile: File) {
    fixture.configureByFile(testFile.name)
    val features = readAction {
        val elementAtCaret = fixture.getReferenceAtCaretPosition()!!.element
        KotlinUsageSimilarityFeaturesProvider().getFeatures(elementAtCaret)
    }
    val file = File(fixture.testDataPath, testFile.nameWithoutExtension + ".features.txt")
    assertEqualsToFile("", file, features.bag.map { """${it.key} => ${it.value}""" }.joinToString(separator = ",\n"))
}
