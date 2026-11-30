// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInspection.i18n

import com.intellij.codeInsight.assertFolded
import com.intellij.testFramework.javaSourceRootCodeInsightFixture
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.PathUtil
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class PropertyKeyFoldingTest {
  companion object {
    private val projectFixture = javaSharedModuleProjectFixture(LanguageLevel.JDK_1_8) { module ->
      val utilRt = File(PathUtil.getJarPathForClass(com.intellij.BundleBase::class.java))
      PsiTestUtil.addLibrary(module, "util-rt", utilRt.parent, utilRt.name)
      ModuleRootModificationUtil.updateModel(module, DefaultLightProjectDescriptor::addJetBrainsAnnotations)
    }
  }

  private val myFixture by javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath())

  @Suppress("UnresolvedPropertyKey")
  @Test
  fun testSingleProperty() {
    myFixture.addFileToProject("i18n.properties", "com.example.localization.welcomeMessage=Welcome to our App!")
    myFixture.addClass("""
        import org.jetbrains.annotations.PropertyKey;
        import java.util.ResourceBundle;
        
        public class MyClass {
          private final static String BUNDLE_NAME = "i18n";
          private final static ResourceBundle BUNDLE = ResourceBundle.getBundle(BUNDLE_NAME);

          public static void main(String[] args) {
            System.out.print(getMessage("com.example.localization.welcomeMessage"));
            System.out.print(MyClass.getMessage("com.example.localization.welcomeMessage"));
          }


          public static String getMessage(@PropertyKey(resourceBundle = BUNDLE_NAME) String key) {
            return BUNDLE.getString(key);
          }
        }
    """.trimIndent())


    myFixture.testHighlighting("MyClass.java")

    runInEdtAndWait {
      with(myFixture.editor) {
        assertFolded("getMessage(\"com.example.localization.welcomeMessage\")", "\"Welcome to our App!\"")
        assertFolded("MyClass.getMessage(\"com.example.localization.welcomeMessage\")", "\"Welcome to our App!\"")
      }
    }

  }

  @Suppress("UnresolvedPropertyKey")
  @Test
  fun testPropertyWithParameters() {
    myFixture.addFileToProject("i18n.properties", "com.example.localization.welcomeMessage=Welcome {0} to our App!")
    myFixture.addClass("""
        import org.jetbrains.annotations.PropertyKey;
        import java.util.ResourceBundle;
        import com.intellij.BundleBase;

        public class MyClass {
          private final static String BUNDLE_NAME = "i18n";
          private final static ResourceBundle BUNDLE = ResourceBundle.getBundle(BUNDLE_NAME);

          public static void main(String[] args) {
            System.out.print(getMessage("com.example.localization.welcomeMessage", "My Friend"));
            String param = args[0];
            System.out.print(MyClass.getMessage("com.example.localization.welcomeMessage", param));
          }

          public static String getMessage(@PropertyKey(resourceBundle = BUNDLE_NAME) String key, Object... params) {
            return BundleBase.message(BUNDLE, key, params);
          }
        }
    """.trimIndent())

    myFixture.testHighlighting("MyClass.java")

    runInEdtAndWait {
      with(myFixture.editor) {
        assertFolded("getMessage(\"com.example.localization.welcomeMessage\", \"My Friend\")", "\"Welcome My Friend to our App!\"")
        assertFolded("MyClass.getMessage(\"com.example.localization.welcomeMessage\", param)", "\"Welcome {param} to our App!\"")
      }
    }

  }

}