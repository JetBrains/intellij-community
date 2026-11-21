@file:Suppress("TestFunctionName")

package com.intellij.mcpserver.toolsets

import com.intellij.mcpserver.GeneralMcpToolsetTestBase
import com.intellij.mcpserver.toolsets.general.FileToolset
import com.intellij.mcpserver.util.relativizeIfPossible
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.testFramework.LightVirtualFile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

class FileToolsetTest : GeneralMcpToolsetTestBase() {
  @Disabled("Output contains the project directory name that is not predictable because of generated")
  @Test
  fun list_directory_tree() = runBlocking(Dispatchers.Default) {
    testMcpTool(
      FileToolset::list_directory_tree.name,
      buildJsonObject {
        put("directoryPath", JsonPrimitive("/"))
        put("maxDepth", JsonPrimitive(2))
      },
      """{"name":"IJ4720168971772072169","type":"directory","path":"","children":[{"name":"Class.java","type":"file","path":"Class.java"},{"name":"Test.java","type":"file","path":"Test.java"},{"name":"Main.java","type":"file","path":"Main.java"}]}"""
    )
  }

  @Test
  fun open_file_in_editor() = runBlocking(Dispatchers.Default) {
    testMcpTool(
      FileToolset::open_file_in_editor.name,
      buildJsonObject {
        val projectPath = Path.of(project.basePath ?: error("Project base path is not available"))
        put("filePath", JsonPrimitive(projectPath.relativizeIfPossible(testJavaFile)))
      },
      "[success]"
    )
  }

  @Test
  fun get_all_open_file_paths() = runBlocking(Dispatchers.Default) {
    withContext(Dispatchers.EDT) {
      FileEditorManagerEx.getInstanceExAsync(project).openFile(mainJavaFile, true)
    }
    testMcpTool(
      FileToolset::get_all_open_file_paths.name,
      buildJsonObject {},
      """{"activeFilePath":"src/Main.java","openFiles":["src/Main.java"]}"""
    )
  }

  /**
   * The active editor shows a file whose path the project directory cannot relativize.
   * On Windows this is a file on another drive. Here it is a file of another file system.
   */
  @Test
  fun get_all_open_file_paths_when_active_file_is_outside_project_root(@TempDir tempDir: Path) = runBlocking(Dispatchers.Default) {
    FileSystems.newFileSystem(tempDir.resolve("outside.zip"), mapOf("create" to "true")).use { outsideFileSystem ->
      val outsidePath = Files.writeString(outsideFileSystem.getPath("/Outside.h"), "// outside")
      val outsideFile = object : LightVirtualFile("Outside.h", "// outside") {
        override fun toNioPath(): Path = outsidePath
      }
      withContext(Dispatchers.EDT) {
        val fileEditorManager = FileEditorManagerEx.getInstanceExAsync(project)
        fileEditorManager.openFile(mainJavaFile, false)
        fileEditorManager.openFile(outsideFile, true)
      }
      testMcpTool(FileToolset::get_all_open_file_paths.name, buildJsonObject {}) { result ->
        val text = result.textContent.text
        assertThat(result.isError).describedAs(text).isNotEqualTo(true)
        val openFilesInfo = Json.parseToJsonElement(text).jsonObject
        assertThat(openFilesInfo["activeFilePath"]?.jsonPrimitive?.content).isEqualTo(outsideFile.path)
        assertThat(openFilesInfo["openFiles"]!!.jsonArray.map { it.jsonPrimitive.content })
          .containsExactlyInAnyOrder("src/Main.java", outsideFile.path)
      }
    }
  }

  @Test
  fun create_new_file() = runBlocking(Dispatchers.Default) {
    testMcpTool(
      FileToolset::create_new_file.name,
      buildJsonObject {
        put("pathInProject", JsonPrimitive("src/NewFile.java"))
      },
      "[success]"
    )
  }

  @Test
  fun create_new_file_saves_text_to_disk() = runBlocking(Dispatchers.Default) {
    val pathInProject = "src/NewFileWithText.txt"
    testMcpTool(
      FileToolset::create_new_file.name,
      buildJsonObject {
        put("pathInProject", JsonPrimitive(pathInProject))
        put("text", JsonPrimitive("persisted\n"))
      },
      "[success]"
    )

    val filePath = Path.of(project.basePath ?: error("Project base path is not available")).resolve(pathInProject)
    assertThat(Files.readString(filePath)).isEqualTo("persisted\n")
    Unit
  }
}
