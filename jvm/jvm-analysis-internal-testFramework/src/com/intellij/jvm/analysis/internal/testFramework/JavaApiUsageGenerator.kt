package com.intellij.jvm.analysis.internal.testFramework

import com.intellij.java.codeserver.core.JavaPreviewFeatureUtil
import com.intellij.jvm.analysis.internal.testFramework.JavaApiUsageGenerator.Companion.JDK_HOME
import com.intellij.jvm.analysis.internal.testFramework.JavaApiUsageGenerator.Companion.LANGUAGE_LEVEL
import com.intellij.jvm.analysis.internal.testFramework.JavaApiUsageGenerator.Companion.SINCE_VERSION
import com.intellij.openapi.application.EDT
import com.intellij.openapi.module.JdkApiCompatibilityService
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ContentIterator
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.JavaRecursiveElementVisitor
import com.intellij.psi.PsiDocCommentOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.PsiTypeParameterListOwner
import com.intellij.psi.PsiTypes
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptor
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.lang.JavaVersion
import com.intellij.workspaceModel.ide.legacyBridge.sdk.SdkTableImplementationDelegate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.writeLines
import kotlin.time.Duration.Companion.hours

/**
 * Generator which is used to generate required api files for [com.intellij.codeInspection.JavaApiUsageInspection].
 * To generate new API lists for next release, you will need to set [JDK_HOME], [LANGUAGE_LEVEL], [SINCE_VERSION] and then run
 * [testCollectSinceApiUsages]. The API list will be printed on standard out.
 */
@Disabled("Run it by hand to generate the API lists")
@TestApplication
class JavaApiUsageGenerator {

  companion object {
    /**
     * Absolute path to the jdk where to find the Java source files to create an API list for. On MacOS include /Contents/Home at the end.
     */
    private const val JDK_HOME = "/Library/Java/JavaVirtualMachines/jdk-24.jdk/Contents/Home"

    /**
     * The language level used to parse the source files.
     */
    private val LANGUAGE_LEVEL = LanguageLevel.JDK_24

    /**
     * The @since tag value to find API's for. By default, matches [LANGUAGE_LEVEL].
     */
    private val SINCE_VERSION = LANGUAGE_LEVEL.feature().toString()

    /**
     * Used in [testGenerateRemovedEntries]
     */
    private const val TEMP_API_DIR = "REPLACE_ME"

    /**
     * Dir to API lists. Used in [testGenerateRemovedEntries] and [testRemoveNonPublicApi]
     */
    private const val API_DIR = "REPLACE_ME"

    private val projectFixture = lightJavaProjectFixture(object : JavaLightProjectDescriptor(LANGUAGE_LEVEL) {
      override fun getSdk(): Sdk {
        val sdk = SdkTableImplementationDelegate.getInstance().createSdk("java-gen", JavaSdk.getInstance(), JDK_HOME)
        JavaSdk.getInstance().setupSdkPaths(sdk)
        return sdk
      }
    })
  }

  private val myFixture by lightJavaCodeInsightFixture(projectFixture)

  private val project: Project
    get() = myFixture.project


  /**
   * Generates an API list for the specified [JDK_HOME], [LANGUAGE_LEVEL] and [SINCE_VERSION].
   */
  @Test
  fun testCollectSinceApiUsages(): Unit = timeoutRunBlocking(timeout = 1.hours) {
    withContext(Dispatchers.EDT) {
      IdeaTestUtil.withLevel(myFixture.module, LANGUAGE_LEVEL) {
        doCollectSinceApiUsages()
      }
    }
  }

  /**
   * Generates removed entries. This can be useful when re-generating API lists for whatever reason. When using a modern JDK to generate the
   * API lists, it will lose the tagged API that got removed. This script can be used to compare new and old API lists and find removed API.
   */
  @Test
  fun testGenerateRemovedEntries(): Unit = timeoutRunBlocking(timeout = 1.hours) {
    withContext(Dispatchers.EDT) {
      IdeaTestUtil.withLevel(myFixture.module, LANGUAGE_LEVEL) {
        removedEntries(Path.of(TEMP_API_DIR), Path.of(API_DIR))
      }
    }
  }

  @Test
  fun testRemoveNonPublicApi(): Unit = timeoutRunBlocking(timeout = 1.hours) {
    withContext(Dispatchers.EDT) {
      IdeaTestUtil.withLevel(myFixture.module, LANGUAGE_LEVEL) {
        filterSignatures(Path.of(API_DIR)) { isPublicApi() }
      }
    }
  }

  private fun removedEntries(current: Path, previous: Path) {
    val result = Files.createDirectory(previous.resolve("result"))
    current.listDirectoryEntries().filter { it.name.startsWith("api") && it.extension == "txt" }.forEach { currentEntry ->
      val previousEntry = previous.resolve(currentEntry.name)
      val resultEntry = Files.createFile(result.resolve(currentEntry.name))
      val currentLines = Files.readAllLines(currentEntry)
      val previousLines = Files.readAllLines(previousEntry)
      val missingLines = previousLines.mapNotNull {  previousLine ->
        val matches = currentLines.firstOrNull { isSameSignature(it, previousLine) } != null
        if (!matches) previousLine else null
      }
      resultEntry.writeLines(missingLines)
    }
  }

  private fun isSameSignature(first: String, second: String): Boolean {
    val classFirst = first.substringBefore('#')
    val classSecond = second.substringBefore('#')
    if (classFirst != classSecond) return false
    val methodFirst = first.substringAfter('#')
    val methodSecond = first.substringAfter('#')
    val methodNameFirst = methodFirst.substringBefore('(')
    val methodNameSecond = methodSecond.substringBefore('(')
    if (methodNameFirst != methodNameSecond) return false
    val argListFirst = methodFirst.substringAfter('(').removeSuffix(")").split(',')
    val argListSecond = methodFirst.substringAfter('(').removeSuffix(")").split(',')
    if (argListFirst.size != argListSecond.size) return false
    argListFirst.forEachIndexed { i, firstArg ->
      val secondArg = argListSecond[i]
      if (firstArg != secondArg) { // check simple name if both don't match, one could be qualified, and the other could be simple
        val simpleNameFirst = firstArg.substringAfterLast(".")
        val simpleNameSecond = secondArg.substringAfterLast(".")
        if (simpleNameFirst != simpleNameSecond) return false
      }
    }
    return true
  }

  private fun PsiMember.isPublicApi(): Boolean {
    if (modifierList?.hasModifierProperty(PsiModifier.PRIVATE) == true) return false
    val parentMember = parentOfType<PsiMember>() ?: return true
    return parentMember.isPublicApi()
  }

  /**
   * Can be used to filter out API lists from the [path] according to the provided [filter].
   */
  private fun filterSignatures(path: Path, filter: PsiMember.() -> Boolean) {
    path.listDirectoryEntries().filter { it.name.startsWith("api") && it.extension == "txt" }.forEach { currentEntry ->
      val apiFile = path.resolve(currentEntry.name)
      val validSignatures = mutableListOf<String>()
      apiFile.readLines().forEach { signature ->
        val member = findMember(signature)
        if (member == null) {
          validSignatures.add(signature) // we still add it to signatures because it might just not be present in the current working JDK
          println("Could not find member for $signature")
          return@forEach
        }
        if (member.filter()) {
          validSignatures.add(signature)
        }
      }
      apiFile.writeLines(validSignatures)
    }
  }

  private fun findMember(signature: String): PsiMember? {
    val clazz = JavaPsiFacade.getInstance(project).findClass(signature.substringBefore("#"), GlobalSearchScope.allScope(project))
    if (clazz == null) return null
    return if (signature.contains("#")) {
      if (signature.contains("(")) {
        val methods = clazz.findMethodsByName(signature.substringAfter("#").substringBefore("("), true)
        if (methods.isEmpty()) return null
        val paramFqns = getParamFqns(signature)
        val method = methods.firstOrNull { method ->
          if (method.parameterList.parametersCount != paramFqns.size) return@firstOrNull false
          method.getSignature(PsiSubstitutor.EMPTY).getParameterTypes().zip(paramFqns).all { (paramType, sigTypeCanonicalText) ->
            paramType.canonicalText == sigTypeCanonicalText
          }
        }
        method
      } else {
        val field = clazz.findFieldByName(signature.substringAfter("#"), true)
        field
      }
    } else clazz
  }

  fun getParamFqns(signature: String): List<String> {
    return signature.substringAfter("(").substringBefore(")").split(";").dropLast(1)
  }

  /**
   * Run to generate API lists.
   * Setting [LANGUAGE_LEVEL], [SINCE_VERSION] and [JDK_HOME] is required.
   */
  private fun doCollectSinceApiUsages() {
    println("Generating api${LANGUAGE_LEVEL.feature()}.txt:")
    println()
    val previews = mutableSetOf<String>()
    val previewContentIterator = object : ContentIterator {
      override fun processFile(fileOrDir: VirtualFile): Boolean {
        val file = PsiManager.getInstance(project).findFile(fileOrDir)
        previews.addAll(
          PsiTreeUtil.findChildrenOfAnyType(file, PsiMember::class.java)
            .filter { member ->
              member.hasAnnotation(JavaPreviewFeatureUtil.JDK_INTERNAL_PREVIEW_FEATURE) ||
              member.hasAnnotation(JavaPreviewFeatureUtil.JDK_INTERNAL_JAVAC_PREVIEW_FEATURE)
            }
            .filter { member -> getLanguageLevel(member) == LANGUAGE_LEVEL }
            .mapNotNull { JdkApiCompatibilityService.getInstance().getSignature(it) }
        )
        return true
      }

      private fun getLanguageLevel(e: PsiMember): LanguageLevel? {
        val annotation = JavaPreviewFeatureUtil.getPreviewFeatureAnnotation(e)
                         ?: return null
        val feature = JavaPreviewFeatureUtil.fromPreviewFeatureAnnotation(annotation)
        return feature?.minimumLevel
      }
    }
    val srcFile = JarFileSystem.getInstance().findFileByPath("$JDK_HOME/lib/src.zip!/")
                  ?: throw IllegalStateException("JDK source files not found in $JDK_HOME")
    if (LANGUAGE_LEVEL.isPreview) {
      VfsUtilCore.iterateChildrenRecursively(srcFile, VirtualFileFilter.ALL, previewContentIterator)
    }
    val signatures = HashSet<String>()
    val contentIterator = ContentIterator { fileOrDir ->
      val file = PsiManager.getInstance(project).findFile(fileOrDir) as? PsiJavaFile
      file?.accept(object : JavaRecursiveElementVisitor() {
        override fun visitElement(element: PsiElement) {
          super.visitElement(element)
          if (element is PsiMember && element.isPublicApi()) {
            val signature = JdkApiCompatibilityService.getInstance().getSignature(element) ?: return
            val className = signature.substringBefore("#")
            if (JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.allScope(project)) == null) {
              return // If the class is not in all scope, don't generate
            }
            if (isDocumentedSinceApi(element) && !previews.contains(signature)) {
              checkParametersAreFullyQualified(signature, element)
              signatures.add(signature)
            } else if (element is PsiMethod && element.docComment == null) { // find inherited doc
              val sinceSuperVersions = element.findDeepestSuperMethods().map { superMethod ->
                val text = (superMethod.navigationElement as PsiMethod).docComment
                  ?.tags?.find { tag -> tag.name == "since" }?.valueElement?.text
                if (text != null) try { JavaVersion.parse(text)} catch (_: IllegalArgumentException) { null } else null
              }
              val sinceVersion = sinceSuperVersions.filterNotNull().minOrNull()
              if (sinceVersion == LANGUAGE_LEVEL.toJavaVersion()) {
                checkParametersAreFullyQualified(signature, element)
                signatures.add(signature)
              }
            }
          }
        }

        private fun checkParametersAreFullyQualified(signature: String, element: PsiMember) {
          val paramFqns = getParamFqns(signature).map { name -> name.substringBefore("[").substringBefore("<") }
          if (paramFqns.any { name -> !isValidTypeName(element, name) }) {
            throw IllegalStateException("Generated parameters must be fully qualified or primitive: $signature")
          }
        }

        fun isDocumentedSinceApi(element: PsiElement): Boolean = (element as? PsiDocCommentOwner)?.docComment?.tags?.any { tag ->
          tag.name == "since" && tag.valueElement?.text == SINCE_VERSION
        } == true
      })
      true
    }
    VfsUtilCore.iterateChildrenRecursively(srcFile, VirtualFileFilter.ALL, contentIterator)
    val list = ArrayList(signatures)
    list.sort()
    for (signature in list) {
      println(signature)
    }
  }

  private fun isValidTypeName(element: PsiMember, name: String): Boolean {
    if (name in PsiTypes.primitiveTypes().map(PsiPrimitiveType::getName)) return true
    if (isValidTypeArgName(element, name)) return true
    return name.contains(".")
  }

  private fun isValidTypeArgName(element: PsiMember, name: String): Boolean {
    if (element is PsiTypeParameterListOwner && name in element.typeParameters.map { it.name }) return true
    val parent = element.parentOfType<PsiMember>() ?: return false
    return isValidTypeName(parent, name)
  }
}