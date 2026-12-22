package com.intellij.ide.starter.testContextCache

import com.intellij.tools.ide.performanceTesting.commands.SdkObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.w3c.dom.Element
import java.io.FileOutputStream
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CachedTestContextTest {
  @Test
  fun `current test contexts reused from the same cached context share one system directory`() {
    withTestHomes("shared") { cachedTestHome, currentTestHomeA, currentTestHomeB ->
      val cachedContext = createDummyTestContext("CachedTestContextTest-cached-shared", cachedTestHome)
      val cachedTestContext = CachedTestContext(cachedContext)

      val currentA = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())
      val currentB = cachedTestContext.createCurrentTestContext(currentTestHomeB.fileName.toString())

      assertNotEquals(currentA.paths.configDir, currentB.paths.configDir)

      val markerFile = currentA.paths.systemDir.resolve("caches/marker.txt")
      markerFile.parent.createDirectories()
      markerFile.writeText("shared")

      assertEquals("shared", currentB.paths.systemDir.resolve("caches/marker.txt").readText())
      assertEquals(cachedContext.paths.systemDir, currentA.paths.systemDir)
      assertEquals(cachedContext.paths.systemDir, currentB.paths.systemDir)
      assertEquals(cachedContext.paths.systemDir, currentA.paths.sharedSystemDir)
    }
  }

  @Test
  fun `index directory built for the cached context is reused by every current test context`() {
    withTestHomes("index") { cachedTestHome, currentTestHomeA, currentTestHomeB ->
      val cachedContext = createDummyTestContext("CachedTestContextTest-cached-index", cachedTestHome)
      val cachedTestContext = CachedTestContext(cachedContext)

      // Simulates a stub/file-based index already built by a prior reusable IDE run against this cached project.
      val indexFile = cachedContext.paths.systemDir.resolve("index/stubs.dat")
      indexFile.parent.createDirectories()
      indexFile.writeText("built index")

      val currentA = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())
      val currentB = cachedTestContext.createCurrentTestContext(currentTestHomeB.fileName.toString())

      // No copy step is involved: both current test contexts see the index through the shared system directory.
      assertEquals("built index", currentA.paths.systemDir.resolve("index/stubs.dat").readText())
      assertEquals("built index", currentB.paths.systemDir.resolve("index/stubs.dat").readText())

      // Index files written later through one context are immediately visible through the other too.
      val laterIndexFile = currentA.paths.systemDir.resolve("index/names.dat")
      laterIndexFile.writeText("more index data")
      assertEquals("more index data", currentB.paths.systemDir.resolve("index/names.dat").readText())
    }
  }

  @Test
  fun `a system directory left in the current test home is not used`() {
    withTestHomes("leftover") { cachedTestHome, currentTestHomeA, _ ->
      // Simulates a current test context directory left over from a run that gave it a system directory of its own.
      val leftoverFile = (currentTestHomeA / "system" / "caches" / "stale.dat").apply {
        parent.createDirectories()
        writeText("stale")
      }

      val cachedContext = createDummyTestContext("CachedTestContextTest-cached-leftover", cachedTestHome)
      val cachedTestContext = CachedTestContext(cachedContext)

      val currentA = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())

      assertEquals(cachedContext.paths.systemDir, currentA.paths.systemDir)
      assertFalse(currentA.paths.systemDir.resolve("caches/stale.dat").exists(), "Found the leftover $leftoverFile")
    }
  }

  @Test
  fun `the next current test context gets the SDK of the test case from the context before`() {
    withTestHomes("sdk") { cachedTestHome, currentTestHomeA, currentTestHomeB ->
      val sdk = SdkObject(sdkName = "17", sdkType = "JavaSDK", sdkPath = cachedTestHome.resolve("jdk-17"))
      val cachedContext = createDummyTestContext("CachedTestContextTest-cached-sdk", cachedTestHome, sdk = sdk)
      val cachedTestContext = CachedTestContext(cachedContext)
      val currentA = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())
      (currentA.paths.configDir / "options").createDirectories().resolve("jdk.table.xml").writeText(JDK_TABLE_OF_A)

      val currentB = cachedTestContext.createCurrentTestContext(currentTestHomeB.fileName.toString())

      val table = (currentB.paths.configDir / "options" / "jdk.table.xml").inputStream().use(DocumentBuilderFactory.newInstance().newDocumentBuilder()::parse)
      val names = table.getElementsByTagName("name")
      assertEquals(listOf("17"), (0 until names.length).map { (names.item(it) as Element).getAttribute("value") })
      assertEquals("jrt:///jdk-17!/java.base", (table.getElementsByTagName("root").item(0) as Element).getAttribute("url"))
    }
  }

  @Test
  fun `the SDK of the test case joins a table that the cached context already has`() {
    withTestHomes("sdk-merge") { cachedTestHome, currentTestHomeA, currentTestHomeB ->
      val sdk = SdkObject(sdkName = "17", sdkType = "JavaSDK", sdkPath = cachedTestHome.resolve("jdk-17"))
      val cachedContext = createDummyTestContext("CachedTestContextTest-cached-sdk-merge", cachedTestHome, sdk = sdk)
      (cachedContext.paths.configDir / "options").createDirectories().resolve("jdk.table.xml").writeText(JDK_TABLE_OF_CACHE)
      val cachedTestContext = CachedTestContext(cachedContext)
      val currentA = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())
      (currentA.paths.configDir / "options").createDirectories().resolve("jdk.table.xml").writeText(JDK_TABLE_OF_A)

      val currentB = cachedTestContext.createCurrentTestContext(currentTestHomeB.fileName.toString())

      val table = (currentB.paths.configDir / "options" / "jdk.table.xml").inputStream().use(DocumentBuilderFactory.newInstance().newDocumentBuilder()::parse)
      val names = table.getElementsByTagName("name")
      assertEquals(listOf("11", "17"), (0 until names.length).map { (names.item(it) as Element).getAttribute("value") })
    }
  }

  @Test
  fun `a test case without an SDK gets no SDK table from the context before`() {
    withTestHomes("no-sdk") { cachedTestHome, currentTestHomeA, currentTestHomeB ->
      val cachedTestContext = CachedTestContext(createDummyTestContext("CachedTestContextTest-cached-no-sdk", cachedTestHome))
      val currentA = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())
      (currentA.paths.configDir / "options").createDirectories().resolve("jdk.table.xml").writeText(JDK_TABLE_OF_A)

      val currentB = cachedTestContext.createCurrentTestContext(currentTestHomeB.fileName.toString())

      assertFalse((currentB.paths.configDir / "options" / "jdk.table.xml").exists())
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `the config of the current test home is replaced after a process releases a file in it`() {
    withTestHomes("released") { cachedTestHome, currentTestHomeA, _ ->
      val cachedTestContext = CachedTestContext(createDummyTestContext("CachedTestContextTest-cached-released", cachedTestHome))
      val current = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())
      val openFile = (current.paths.configDir / "resharper-host").createDirectories().resolve("LOCK")
      // A java.io stream opens the file without FILE_SHARE_DELETE, so Windows refuses to delete it while the stream is open.
      val stream = FileOutputStream(openFile.toFile())
      val release = thread { Thread.sleep(2000); stream.close() }
      try {
        cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())

        assertFalse(openFile.exists())
      }
      finally {
        release.join()
      }
    }
  }

  /** [com.intellij.ide.starter.ide.IDETestContext.wipeSystemDir] of a current context discards the shared state. */
  @Test
  fun `wipeSystemDir discards the shared contents`() {
    withTestHomes("wipe-system-dir") { cachedTestHome, currentTestHomeA, _ ->
      val cachedContext = createDummyTestContext("CachedTestContextTest-cached-wipe-system-dir", cachedTestHome)
      val cachedTestContext = CachedTestContext(cachedContext)
      val currentContext = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())
      val sharedIndexFile = cachedContext.paths.systemDir.resolve("index/stubs.dat")
      currentContext.paths.systemDir.resolve("index").createDirectories().resolve("stubs.dat").writeText("built index")

      currentContext.wipeSystemDir()

      assertFalse(sharedIndexFile.exists(), "wipeSystemDir must discard the shared state")
    }
  }

  @Test
  fun `createCurrentTestContext preserves cleanUpDescendantsOnExit`() {
    withTestHomes("descendant-cleanup") { cachedTestHome, currentTestHomeA, _ ->
      val cachedContext = createDummyTestContext("CachedTestContextTest-cached-descendant-cleanup", cachedTestHome).apply {
        cleanUpDescendantsOnExit = true
      }
      val cachedTestContext = CachedTestContext(cachedContext)

      val currentContext = cachedTestContext.createCurrentTestContext(currentTestHomeA.fileName.toString())

      assertTrue(currentContext.cleanUpDescendantsOnExit)
    }
  }
}

private val JDK_TABLE_OF_CACHE = """
  <application>
    <component name="ProjectJdkTable">
      <jdk version="2">
        <name value="11" />
        <type value="JavaSDK" />
        <homePath value="/jdk-11" />
      </jdk>
    </component>
  </application>
""".trimIndent()

private val JDK_TABLE_OF_A = """
  <application>
    <component name="ProjectJdkTable">
      <jdk version="2">
        <name value="21" />
        <type value="JavaSDK" />
        <homePath value="/jdk-21" />
      </jdk>
      <jdk version="2">
        <name value="17" />
        <type value="JavaSDK" />
        <homePath value="/jdk-17" />
        <roots>
          <classPath>
            <root url="jrt:///jdk-17!/java.base" type="simple" />
          </classPath>
        </roots>
      </jdk>
    </component>
  </application>
""".trimIndent()

private fun withTestHomes(testCaseId: String, block: (cachedTestHome: Path, currentTestHomeA: Path, currentTestHomeB: Path) -> Unit) {
  withTestHomes(ownerName = "CachedTestContextTest", testCaseId = testCaseId, block = block)
}
