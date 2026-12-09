// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.externalAnnotations

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.JavaModuleExternalPaths
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.codeStyle.JavaCodeStyleSettings
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import java.io.File

private const val externalAnnotationsPath = "annotations/"
private const val classWithExternalAnnotatedMembers = "ClassWithExternalAnnotatedMembers.java"
private const val externalAnnotationsFile = "$externalAnnotationsPath/annotations.xml"

/**
 * Returns a descriptor with the JDK, the Kotlin standard library and the external annotations in `annotations/` of [testDataDirectory].
 */
@TestOnly
fun externalAnnotationsProjectDescriptor(testDataDirectory: File): LightProjectDescriptor =
    object : KotlinWithJdkAndRuntimeLightProjectDescriptor() {
        override fun configureModule(module: Module, model: ModifiableRootModel) {
            super.configureModule(module, model)
            model.getModuleExtension(JavaModuleExternalPaths::class.java)
                .setExternalAnnotationUrls(arrayOf(VfsUtilCore.pathToUrl(File(testDataDirectory, externalAnnotationsPath).toString())))
        }
    }

/**
 * Runs the external annotation test of the Kotlin file [kotlinFilePath] on [fixture], with the module of [externalAnnotationsProjectDescriptor].
 * The test turns on the external annotations, and adds `ClassWithExternalAnnotatedMembers.java` of the test data directory to the source root.
 * Then it configures the Kotlin file with the annotations and the Java class, and checks the highlighting.
 */
@TestOnly
fun doExternalAnnotationTest(fixture: CodeInsightTestFixture, kotlinFilePath: String) {
    val testDataDirectory = File(fixture.testDataPath)
    val project = fixture.project
    JavaCodeStyleSettings.getInstance(project).USE_EXTERNAL_ANNOTATIONS = true
    try {
        val javaFile = File(testDataDirectory, classWithExternalAnnotatedMembers)
        fixture.tempDirFixture.createFile(javaFile.name, FileUtil.loadFile(javaFile))

        fixture.configureByFiles(
            kotlinFilePath,
            File(testDataDirectory, externalAnnotationsFile).toString(),
            File(testDataDirectory, classWithExternalAnnotatedMembers).toString(),
        )
        fixture.checkHighlighting()
    } finally {
        JavaCodeStyleSettings.getInstance(project).USE_EXTERNAL_ANNOTATIONS = false
    }
}
