package com.intellij.completion.ml.ranker.local

import com.intellij.completion.ml.ranker.local.catboost.LocalCatBoostModelProvider
import com.intellij.completion.ml.ranker.local.randomforest.LocalRandomForestProvider
import com.intellij.openapi.application.PluginPathManager
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.util.zip.ZipFile

class ModelMetadataReaderFromZipTest {
  companion object {

    @JvmStatic
    fun getTestParameters(): List<Arguments> {
      return listOf(
        Arguments.of(LocalRandomForestProvider(), "model.zip", "python", doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0)),
        Arguments.of(LocalCatBoostModelProvider(), "catboost_model.zip", "java", doubleArrayOf(1.0, .0, .0, 1.0, .0, .0, .0))
      )
    }
  }

  @ParameterizedTest(name = "{index}: provider:{0}, fileName:{1}, language:{2}, x:{3}")
  @MethodSource("getTestParameters")
  fun testReadRandomForestZipModel(provider: LocalZipModelProvider, fileName: String, language: String, features: DoubleArray) {
    val pathToZip = getTestDataPath(fileName)
    ZipFile(pathToZip).use { file ->
      assert(provider.isSupportedFormat(file))
      val (model, languages) = provider.loadModel(file)
      assert(languages.contains(language))
      model.predict(features)
    }
  }

  private fun getTestDataPath(fileName: String): String {
    return File(PluginPathManager.getPluginHomePath("completion-ml-ranking") + "/testData/" + fileName).absolutePath
  }
}