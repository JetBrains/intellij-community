// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema

import com.intellij.json.JsonFileType
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.context.PolyContextPackage
import com.intellij.polySymbols.context.PolyContextPackageManagerId
import com.intellij.polySymbols.context.PolyContextPackageVersion
import com.intellij.polySymbols.context.PolyContextProvider
import com.intellij.polySymbols.context.PolyContextRules
import com.intellij.polySymbols.context.PolyContextRulesProvider
import com.intellij.polySymbols.context.contextRules
import com.intellij.polySymbols.context.impl.PolyContextProviderExtensionPoint
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.jsonSchema.impl.inspections.JsonSchemaComplianceInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Checks the completion and the validation of a `.jb-context` file and of the legacy `.ws-context` file.
 */
@TestApplication
class PolyContextJsonSchemaTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by codeInsightModuleFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun registerContexts() {
    val rules = contextRules {
      contextKind("test-dialect") {
        contextName("first") {
          enabledWhen { fileExtensions(listOf("first")) }
        }
      }
      contextKind("test-flag") {
        contextName("true") {}
      }
    }
    val innerRules = contextRules {
      contextKind("test-inner") {
        contextName("true") {}
      }
    }
    PolyContextRulesProvider.EP_NAME.point.registerExtension(object : PolyContextRulesProvider {
      override fun getContextRules(project: Project, directory: VirtualFile?): List<PolyContextRules> =
        if (directory?.name == "inner") listOf(rules, innerRules) else listOf(rules)
    }, disposable)
    PolyContext.POLY_SYMBOLS_CONTEXT_EP.point!!.registerExtension(PolyContextProviderExtensionPoint("test-dialect", object : PolyContextProvider {
      override fun getPossibleContextNames(): Set<PolyContextName> = setOf("second")
    }), disposable)
    PolyContextPackage.register(projectFixture.get(), TEST_PACKAGES.pkg("@test/core"), disposable)
  }

  @Test
  fun `a context file is a JSON file`(): Unit = onEdt {
    for (name in CONTEXT_FILE_NAMES) {
      assertEquals(JsonFileType.INSTANCE, configure(name, "{}").virtualFile.fileType, name)
    }
  }

  @Test
  fun `completion suggests the kinds and the packages`(): Unit = onEdt {
    for (name in CONTEXT_FILE_NAMES) {
      assertEquals(listOf("test-dialect", "test-flag", "test-packages:@test/core"), complete(name, """{ "<caret>" }"""), name)
    }
  }

  @Test
  fun `completion suggests the kinds in a path pattern`(): Unit = onEdt {
    assertEquals(listOf("test-dialect", "test-flag", "test-packages:@test/core"),
                 complete(".jb-context", """{ "src/**": { "app": { "<caret>" } } }"""))
  }

  @Test
  fun `completion suggests the names of a kind`(): Unit = onEdt {
    assertEquals(listOf("first", "none", "second"), complete(".jb-context", """{ "test-dialect": "<caret>" }"""))
    assertEquals(listOf("false", "none", "true"), complete(".jb-context", """{ "test-flag": "<caret>" }"""))
  }

  @Test
  fun `completion of a kind inserts the separator`(): Unit = onEdt {
    configure(".jb-context", """{ "test-dia<caret>" }""")
    myFixture.completeBasic()
    assertEquals("""{ "test-dialect": <caret>}""", StringBuilder(myFixture.editor.document.text).insert(myFixture.caretOffset, "<caret>").toString())
  }

  @Test
  fun `known keys and values have no warnings`(): Unit = highlight("""
    {
      "test-dialect": "first",
      "test-flag": "false",
      "test-packages:@test/core": "^1.2.0",
      "src/**": { "test-dialect": "none", "*.html": { "test-flag": null } },
      "test-dialect": { "test-dialect": "second" }
    }
  """)

  @Test
  fun `an unknown name has a warning`(): Unit = highlight("""
    { "test-dialect": <warning descr="Value should be one of: \"first\", \"second\", \"none\"">"third"</warning>, "src": { "test-dialect": <warning descr="Value should be one of: \"first\", \"second\", \"none\"">"third"</warning> } }
  """)

  @Test
  fun `a value that is not a string has a warning`(): Unit = highlight("""
    { "test-flag": <warning descr="Value should be one of: \"true\", \"false\", \"none\"">true</warning>, "test-packages:@test/core": <warning descr="Incompatible types.
 Required one of: null, string. Actual: integer.">19</warning> }
  """)

  @Test
  fun `an unknown kind has a warning`(): Unit = highlight("""
    { "test-dialekt": <warning descr="Property is not allowed">"first"</warning> }
  """)

  @Test
  fun `a new package registration updates the warnings of an open file`(): Unit = timeoutRunBlocking {
    // PolyContext restarts the analysis from a background thread, also while the test highlights the file.
    (myFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
    withContext(Dispatchers.EDT) {
      myFixture.enableInspections(JsonSchemaComplianceInspection::class.java)
      configure(".jb-context", """{ "test-packages:@test/late": "1.0.0" }""")
      assertEquals(listOf("Property is not allowed"), getWarnings())
    }
    PolyContextPackage.register(projectFixture.get(), TEST_PACKAGES.pkg("@test/late"), disposable)
    waitUntil { withContext(Dispatchers.EDT) { getWarnings().isEmpty() } }
  }

  @Test
  fun `a move of the file updates the warnings`(): Unit = onEdt {
    myFixture.enableInspections(JsonSchemaComplianceInspection::class.java)
    val file = configure("inner/.jb-context", """{ "test-inner": "true" }""").virtualFile
    assertEquals(emptyList<String>(), getWarnings())
    WriteAction.run<Throwable> { file.move(this, myFixture.tempDirFixture.findOrCreateDir("outer")) }
    assertEquals(listOf("Property is not allowed"), getWarnings())
  }

  @Test
  fun `another JSON file has no context schema`(): Unit = onEdt {
    myFixture.enableInspections(JsonSchemaComplianceInspection::class.java)
    myFixture.configureByText("other.json", """{ "test-dialect": "third" }""")
    myFixture.checkHighlighting()
  }

  /**
   * `configureByText` adds a prefix to a file name that starts with a dot.
   */
  private fun configure(fileName: String, text: String): PsiFile {
    val file = myFixture.tempDirFixture.createFile(fileName, text)
    myFixture.configureFromExistingVirtualFile(file)
    return myFixture.file
  }

  private fun highlight(text: String): Unit = onEdt {
    myFixture.enableInspections(JsonSchemaComplianceInspection::class.java)
    configure(".jb-context", text.trim())
    myFixture.checkHighlighting()
  }

  private fun getWarnings(): List<String> =
    myFixture.doHighlighting(HighlightSeverity.WARNING).map { it.description }

  private fun complete(fileName: String, text: String): List<String> {
    configure(fileName, text)
    myFixture.completeBasic()
    return myFixture.lookupElementStrings.orEmpty().filter { it.startsWith("test-") || !text.contains("{ \"<caret>") }.sorted()
  }

  private fun onEdt(action: () -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) { action() }
  }

  private class TestVersion(
    override val rawVersion: String,
    override val isInstalled: Boolean,
    override val isDirectDependency: Boolean,
  ) : PolyContextPackageVersion

  private companion object {
    val CONTEXT_FILE_NAMES = listOf(".jb-context", ".ws-context")
    val TEST_PACKAGES: PolyContextPackageManagerId<TestVersion> = PolyContextPackageManagerId.create("test-packages", ::TestVersion)
  }
}
