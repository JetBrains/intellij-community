// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.kotlin.KotlinTester
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.PathUtil
import org.jetbrains.uast.UElement

/**
 * Creates a [JavaCodeInsightTestFixture] for the [UastHintedVisitorAdapterHintsInspection] tests, with a new heavy project
 * for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path. The module has the real UAST library, the Kotlin standard library and the stubs of
 * `Language`, `PsiElementVisitor`, `ProblemsHolder`, `LocalInspectionTool`, `HintedPsiElementVisitor` and `UastHintedVisitorAdapter`.
 * The fixture enables the inspection.
 */
fun uastHintedVisitorAdapterHintsInspectionFixture(testDataPath: String): TestFixture<JavaCodeInsightTestFixture> =
  testFixture("uastHintedVisitorAdapterHintsInspectionFixture") {
    val fixture = javaModuleCodeInsightFixture(testDataPath, true) { moduleBuilder ->
      moduleBuilder.addLibrary("platform.uast", PathUtil.getJarPathForClass(UElement::class.java))
    }.init()
    fixture.addClass("""
        package com.intellij.lang;
        public abstract class Language {
          public static final Language ANY = null;
        }
      """.trimIndent())
    fixture.addClass("""
        package com.intellij.psi;
        public abstract class PsiElementVisitor {}
      """.trimIndent())
    fixture.addClass("""
        package com.intellij.codeInspection;
        public class ProblemsHolder {}
      """.trimIndent())
    fixture.addClass("""
        package com.intellij.codeInspection;
        import com.intellij.psi.PsiElementVisitor;
        public abstract class LocalInspectionTool {
          public PsiElementVisitor buildVisitor(ProblemsHolder holder, boolean isOnTheFly) { return null; }
        }
      """.trimIndent())
    fixture.addClass("""
        package com.intellij.psi;
        import java.util.List;
        public interface HintedPsiElementVisitor {
          List<Class<?>> getHintPsiElements();
        }
      """.trimIndent()
    )
    fixture.addClass("""
        package com.intellij.uast;
        import com.intellij.lang.Language;
        import com.intellij.psi.HintedPsiElementVisitor;
        import com.intellij.psi.PsiElementVisitor;
        import org.jetbrains.uast.UElement;
        import org.jetbrains.uast.visitor.AbstractUastNonRecursiveVisitor;
        
        public class UastHintedVisitorAdapter extends PsiElementVisitor implements HintedPsiElementVisitor {
            public static PsiElementVisitor create(Language language, AbstractUastNonRecursiveVisitor visitor, Class<? extends UElement>[] uElementTypesHint, Boolean directOnly) { return null; }
            public static PsiElementVisitor create(Language language, AbstractUastNonRecursiveVisitor visitor, Class<? extends UElement>[] uElementTypesHint) { return null; }
        }
      """.trimIndent())
    ModuleRootModificationUtil.updateModel(fixture.module) {
      KotlinTester.configureKotlinStdLib(it)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(fixture.project)
    fixture.enableInspections(UastHintedVisitorAdapterHintsInspection())
    initialized(fixture) {}
  }
