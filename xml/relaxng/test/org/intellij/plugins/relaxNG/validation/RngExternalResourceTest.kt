// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.relaxNG.validation

import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.kohsuke.rngom.digested.DPattern
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections

/**
 * Checks that the validation of a RELAX NG schema does not load a resource that is not a local file.
 */
@TestApplication
class RngExternalResourceTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  private lateinit var server: HttpServer
  private val requests: MutableList<String> = Collections.synchronizedList(ArrayList())

  @BeforeEach
  fun setUp() {
    server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/") { exchange ->
      requests.add(exchange.requestURI.toString())
      val body = """<grammar xmlns="http://relaxng.org/ns/structure/1.0"><start><element name="remote"><empty/></element></start></grammar>"""
        .toByteArray()
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
  }

  @AfterEach
  fun tearDown() {
    if (::server.isInitialized) {
      server.stop(0)
    }
  }

  private val baseUrl: String
    get() = "http://${server.address.hostString}:${server.address.port}"

  @Test
  fun testRngInclude() {
    doTestNoRequest("schema.rng", """
      <grammar xmlns="http://relaxng.org/ns/structure/1.0">
        <include href="$baseUrl/include.rng"/>
      </grammar>
    """.trimIndent())
  }

  @Test
  fun testRngExternalRef() {
    doTestNoRequest("schema.rng", """
      <grammar xmlns="http://relaxng.org/ns/structure/1.0">
        <start><externalRef href="$baseUrl/external.rng"/></start>
      </grammar>
    """.trimIndent())
  }

  @Test
  fun testRngExternalDtd() {
    doTestNoRequest("schema.rng", """
      <!DOCTYPE grammar SYSTEM "$baseUrl/external.dtd">
      <grammar xmlns="http://relaxng.org/ns/structure/1.0">
        <start><element name="a"><empty/></element></start>
      </grammar>
    """.trimIndent())
  }

  @Test
  fun testRngExternalEntities() {
    val secret = myFixture.tempDirFixture.createFile("secret.txt", "secret").url
    doTestNoRequest("schema.rng", """
      <!DOCTYPE grammar [
        <!ENTITY % secret SYSTEM "$secret">
        <!ENTITY % remote SYSTEM "$baseUrl/remote.dtd">
        %remote;
      ]>
      <grammar xmlns="http://relaxng.org/ns/structure/1.0">
        <start><element name="a"><empty/></element></start>
      </grammar>
    """.trimIndent())
  }

  @Test
  fun testRncInclude() {
    doTestNoRequest("schema.rnc", """include "$baseUrl/include.rnc"""")
  }

  @Test
  fun testRncExternal() {
    doTestNoRequest("schema.rnc", """start = external "$baseUrl/external.rnc"""")
  }

  @Test
  fun testLocalRngIncludeIsLoaded() {
    myFixture.addFileToProject("include.rng", """
      <grammar xmlns="http://relaxng.org/ns/structure/1.0">
        <start><element name="local"><empty/></element></start>
      </grammar>
    """.trimIndent())
    val file = myFixture.configureByText("schema.rng", """
      <grammar xmlns="http://relaxng.org/ns/structure/1.0">
        <include href="include.rng"/>
      </grammar>
    """.trimIndent())

    assertSchemaLoaded(file)
  }

  @Test
  fun testLocalRncIncludeIsLoaded() {
    myFixture.addFileToProject("include.rnc", """start = element local { empty }""")
    val file = myFixture.configureByText("schema.rnc", """include "include.rnc"""")

    assertSchemaLoaded(file)
  }

  private fun assertSchemaLoaded(file: PsiFile): Unit = timeoutRunBlocking {
    readAction {
      val pattern: DPattern? = RngParser.parsePattern(file, RngParser.DEFAULT_HANDLER, false)
      assertNotNull(pattern)
      assertNotNull(RngParser.getCachedSchema(file as XmlFile))
    }
  }

  @Test
  fun testIsLocalUri() {
    assertTrue(LocalOnlyXmlReaderCreator.isLocalUri("file:/home/user/schema.rng"))
    assertTrue(LocalOnlyXmlReaderCreator.isLocalUri("file:///home/user/schema.rng"))
    assertTrue(LocalOnlyXmlReaderCreator.isLocalUri("file://localhost/home/user/schema.rng"))
    assertTrue(LocalOnlyXmlReaderCreator.isLocalUri("file:/C:/Users/user/my%20schema.rng"))
    assertTrue(LocalOnlyXmlReaderCreator.isLocalUri("jar:file:/home/user/lib.jar!/schema.rng"))

    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("http://example.com/schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("https://example.com/schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("ftp://example.com/schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("jar:http://example.com/lib.jar!/schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("file://example.com/share/schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("file:////example.com/share/schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("file:/%2Fexample.com/share/schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("file:\\\\example.com\\share\\schema.rng"))
    assertFalse(LocalOnlyXmlReaderCreator.isLocalUri("schema.rng"))
  }

  private fun doTestNoRequest(fileName: String, text: String) {
    val file = myFixture.configureByText(fileName, text)

    timeoutRunBlocking {
      readAction {
        RngParser.parsePattern(file, RngParser.DEFAULT_HANDLER, true)
        RngParser.parsePattern(file, RngParser.DEFAULT_HANDLER, false)
        RngParser.getCachedSchema(file as XmlFile)
      }
    }
    myFixture.doHighlighting()

    assertEquals(emptyList<String>(), requests.toList())
  }
}
