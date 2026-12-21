// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.ide.TrustedFiles
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.injected.editor.DocumentWindow
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.jsonSchema.extension.JsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.extension.SchemaType
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.light.nodes.JsonSchemaObjectStorage
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files

@TestApplication
class JsonSchemaDocumentationTrustTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val siblingProjectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()
  private val siblingProject get() = siblingProjectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
  }

  @AfterEach
  fun tearDown() {
    TrustedProjects.setProjectTrusted(project, true)
    TrustedProjects.setProjectTrusted(siblingProject, true)
  }

  @Test
  fun `html description is kept for a trusted project`() {
    TrustedProjects.setProjectTrusted(project, true)

    assertEquals(HTML, documentation(project))
  }

  @Test
  fun `html description is escaped for an untrusted project`() {
    TrustedProjects.setProjectTrusted(project, false)

    assertEquals(ESCAPED_HTML, documentation(project))
  }

  @Test
  fun `untrusted sibling project does not escape html of a trusted project`() {
    TrustedProjects.setProjectTrusted(project, true)
    TrustedProjects.setProjectTrusted(siblingProject, false)

    assertEquals(HTML, documentation(project))
  }

  @Test
  fun `html description is escaped when any open project is untrusted and no project is given`() {
    TrustedProjects.setProjectTrusted(project, true)
    TrustedProjects.setProjectTrusted(siblingProject, false)

    assertEquals(ESCAPED_HTML, documentation(null))
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `html description is escaped for a safe-mode schema file in a trusted project`() {
    TrustedProjects.setProjectTrusted(project, true)
    val outsideDir = Files.createTempDirectory("json-schema-doc-safe-mode")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val schemaPath = Files.writeString(outsideDir.resolve("external-schema.json"), SELF_REFERENCING_SCHEMA)
      val schemaFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(schemaPath)!!
      TrustedFiles.markExternallyOpened(schemaFile)
      assertTrue(TrustedProjects.isProjectTrusted(project))
      assertFalse(TrustedFiles.isTrusted(schemaFile, project))

      val doc = runReadActionBlocking {
        val psiFile = PsiManager.getInstance(project).findFile(schemaFile)!!
        val element = psiFile.findElementAt(SELF_REFERENCING_SCHEMA.lastIndexOf("\"prop\"") + 1)!!
        JsonSchemaDocumentationProvider.findSchemaAndGenerateDoc(element, element, false, null)
      }
      assertNotNull(doc)
      assertTrue(doc!!.contains(ESCAPED_HTML), "Expected escaped HTML in QuickDoc, got: $doc")
      assertFalse(doc.contains(HTML), "Expected raw HTML to be escaped in QuickDoc, got: $doc")
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `html description is escaped for an injected schema inside a safe-mode host file`() {
    TrustedProjects.setProjectTrusted(project, true)
    val outsideDir = Files.createTempDirectory("json-schema-doc-safe-mode-injected")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val hostPath = Files.writeString(outsideDir.resolve("README.md"), "```json\n$SCHEMA\n```")
      val hostFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(hostPath)!!
      TrustedFiles.markExternallyOpened(hostFile)
      assertFalse(TrustedFiles.isTrusted(hostFile, project))

      val injectedSchemaFile = object : LightVirtualFile("injected.json", SCHEMA), VirtualFileWindow {
        override fun getDelegate(): VirtualFile = hostFile
        override fun getDocumentWindow(): DocumentWindow = throw UnsupportedOperationException()
      }
      val doc = runReadActionBlocking {
        val schema = JsonSchemaObjectStorage.getInstance(project).getOrComputeSchemaRootObject(injectedSchemaFile)!!
        JsonSchemaDocumentationProvider.getBestDocumentation(false, schema, project)
      }
      assertEquals(ESCAPED_HTML, doc)
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `markdownDescription, deprecationMessage, and property name are escaped in safe mode`() {
    TrustedProjects.setProjectTrusted(project, true)
    val outsideDir = Files.createTempDirectory("json-schema-doc-safe-mode-html-vectors")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val schemaPath = Files.writeString(outsideDir.resolve("external-vectors.json"), SELF_REFERENCING_HTML_VECTORS_SCHEMA)
      val schemaFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(schemaPath)!!
      TrustedFiles.markExternallyOpened(schemaFile)
      assertFalse(TrustedFiles.isTrusted(schemaFile, project))

      val doc = runReadActionBlocking {
        val psiFile = PsiManager.getInstance(project).findFile(schemaFile)!!
        val element = psiFile.findElementAt(SELF_REFERENCING_HTML_VECTORS_SCHEMA.lastIndexOf("\"$RAW_IMG_PROP\"") + 1)!!
        JsonSchemaDocumentationProvider.findSchemaAndGenerateDoc(element, element, false, null)
      }
      assertNotNull(doc)
      assertFalse(doc!!.contains("<img"), "Expected all <img> tags to be escaped in safe-mode QuickDoc, got: $doc")
      assertTrue(doc.contains("&lt;img src=x&gt;"), "Expected escaped property name in QuickDoc, got: $doc")
      assertTrue(doc.contains("&lt;img src=https://example.test/dep&gt;"), "Expected escaped deprecationMessage in QuickDoc, got: $doc")
      assertTrue(doc.contains("![alt](https://example.test/md) &lt;img src=https://example.test/raw&gt;"),
                 "Expected escaped markdownDescription in QuickDoc, got: $doc")
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  fun `markdownDescription is rendered as html in a trusted project`() {
    TrustedProjects.setProjectTrusted(project, true)
    val schemaFile = myFixture.configureByText("md-schema.json", """{"markdownDescription": "Use `code`"}""").virtualFile
    val doc = runReadActionBlocking {
      val schema = JsonSchemaReader.readFromFile(project, schemaFile)
      JsonSchemaDocumentationProvider.getBestDocumentation(false, schema, project)
    }
    assertNotNull(doc)
    assertTrue(doc!!.contains("<code>code</code>"), "Expected rendered markdown HTML for trusted schema, got: $doc")
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `html description is escaped when trusted root schema references a safe-mode target schema`() {
    TrustedProjects.setProjectTrusted(project, true)
    val outsideDir = Files.createTempDirectory("json-schema-doc-safe-mode-ref-target")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val targetPath = Files.writeString(
        outsideDir.resolve("target.schema.json"),
        """{"properties": {"prop": {"x-intellij-html-description": "$HTML"}}}""",
      )
      val targetFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)!!
      TrustedFiles.markExternallyOpened(targetFile)
      assertFalse(TrustedFiles.isTrusted(targetFile, project))

      val rootSchemaPsi = myFixture.addFileToProject(
        "trusted-root-ref-target.schema.json",
        """{"properties": {"prop": {"${'$'}ref": "${targetPath.toUri()}#/properties/prop"}}}""",
      )
      assertTrue(TrustedFiles.isTrusted(rootSchemaPsi.virtualFile, project))

      val dataText = """{"${'$'}schema": "./trusted-root-ref-target.schema.json", "prop": "value"}"""
      val dataPsi = myFixture.addFileToProject("trusted-data-ref-target.json", dataText)

      val doc = runReadActionBlocking {
        val element = dataPsi.findElementAt(dataText.lastIndexOf("\"prop\"") + 1)!!
        JsonSchemaDocumentationProvider.findSchemaAndGenerateDoc(element, element, false, null)
      }
      assertNotNull(doc)
      assertTrue(doc!!.contains(ESCAPED_HTML), "Expected escaped HTML from untrusted ref target, got: $doc")
      assertFalse(doc.contains(HTML), "Expected raw HTML from untrusted ref target to be escaped, got: $doc")
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `html description is escaped when safe-mode root schema references a trusted registered schema`() {
    TrustedProjects.setProjectTrusted(project, true)
    val targetId = "https://example.test/trusted-doc-ref-target.schema.json"
    val trustedTargetPsi = myFixture.addFileToProject(
      "trusted-doc-ref-target.schema.json",
      """{"${'$'}schema": "http://json-schema.org/draft-07/schema#", "${'$'}id": "$targetId", "properties": {"prop": {"x-intellij-html-description": "$HTML"}}}""",
    )
    val trustedTargetFile = trustedTargetPsi.virtualFile
    assertTrue(TrustedFiles.isTrusted(trustedTargetFile, project))

    val factory = object : JsonSchemaProviderFactory, DumbAware {
      override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(object : JsonSchemaFileProvider {
        override fun isAvailable(file: VirtualFile): Boolean = false
        override fun getName(): String = "Trusted Target"
        override fun getSchemaFile(): VirtualFile = trustedTargetFile
        override fun getSchemaType(): SchemaType = SchemaType.embeddedSchema
      })
    }
    JsonSchemaProviderFactory.EP_NAME.point.registerExtension(factory, disposable)
    val service = JsonSchemaService.Impl.get(project)
    service.reset()

    val outsideDir = Files.createTempDirectory("json-schema-doc-safe-mode-ref-root")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val rootText = """{
        "${'$'}schema": "#",
        "properties": {
          "prop": {"${'$'}ref": "$targetId#/properties/prop"}
        },
        "prop": "value"
      }"""
      val rootPath = Files.writeString(outsideDir.resolve("untrusted-root.json"), rootText)
      val rootFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(rootPath)!!
      TrustedFiles.markExternallyOpened(rootFile)
      assertFalse(TrustedFiles.isTrusted(rootFile, project))

      val doc = runReadActionBlocking {
        val psiFile = PsiManager.getInstance(project).findFile(rootFile)!!
        val element = psiFile.findElementAt(rootText.lastIndexOf("\"prop\"") + 1)!!
        JsonSchemaDocumentationProvider.findSchemaAndGenerateDoc(element, element, false, null)
      }
      assertNotNull(doc)
      assertTrue(doc!!.contains(ESCAPED_HTML), "Expected escaped HTML when root schema is in safe mode, got: $doc")
      assertFalse(doc.contains(HTML), "Expected raw HTML to be escaped when root schema is in safe mode, got: $doc")
    }
    finally {
      service.reset()
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `html description is escaped for a safe-mode schema file when no project is given`() {
    TrustedProjects.setProjectTrusted(project, true)
    TrustedProjects.setProjectTrusted(siblingProject, true)
    val outsideDir = Files.createTempDirectory("json-schema-doc-safe-mode-no-project")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val schemaPath = Files.writeString(outsideDir.resolve("external-no-project.json"), SCHEMA)
      val schemaFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(schemaPath)!!
      TrustedFiles.markExternallyOpened(schemaFile)
      assertFalse(TrustedFiles.isTrusted(schemaFile, project))

      val doc = runReadActionBlocking {
        val schema = JsonSchemaReader.readFromFile(project, schemaFile)
        JsonSchemaDocumentationProvider.getBestDocumentation(false, schema, null)
      }
      assertEquals(ESCAPED_HTML, doc)
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  private fun documentation(documentationProject: Project?): String? {
    val schemaFile = myFixture.configureByText("schema.json", SCHEMA).virtualFile
    return runReadActionBlocking {
      val schema = JsonSchemaReader.readFromFile(project, schemaFile)
      JsonSchemaDocumentationProvider.getBestDocumentation(false, schema, documentationProject)
    }
  }
}

private const val HTML = "<b>bold</b>"
private const val ESCAPED_HTML = "&lt;b&gt;bold&lt;/b&gt;"
private const val SCHEMA = """{"x-intellij-html-description": "$HTML"}"""
private const val SELF_REFERENCING_SCHEMA = """{
  "${'$'}schema": "#",
  "properties": {
    "prop": {
      "x-intellij-html-description": "$HTML"
    }
  },
  "prop": "value"
}"""
private const val RAW_IMG_PROP = "<img src=x>"
private const val SELF_REFERENCING_HTML_VECTORS_SCHEMA = """{
  "${'$'}schema": "#",
  "properties": {
    "$RAW_IMG_PROP": {
      "deprecationMessage": "<img src=https://example.test/dep>",
      "markdownDescription": "![alt](https://example.test/md) <img src=https://example.test/raw>"
    }
  },
  "$RAW_IMG_PROP": "value"
}"""
