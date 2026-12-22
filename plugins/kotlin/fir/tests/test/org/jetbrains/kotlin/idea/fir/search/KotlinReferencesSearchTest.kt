// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.search

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.QueryExecutor
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.references.KtDestructuringDeclarationReference
import org.jetbrains.kotlin.idea.references.KtInvokeFunctionReference
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinReferencesSearchOptions
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinReferencesSearchParameters
import org.jetbrains.kotlin.idea.search.usagesSearch.ExpressionsOfTypeProcessor
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.util.concurrent.ConcurrentLinkedQueue

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/search/references")
class KotlinReferencesSearchTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private lateinit var fileName: String

    @BeforeEach
    fun setUpFileName(testInfo: TestInfo) {
        fileName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false) + ".kt"
    }

    @Test
    fun testPlus() {
        val refs = doTest<KtFunction>()
        assertEquals(3, refs.size)
        assertEquals("+", refs[0].canonicalText)
        assertEquals("plus", refs[1].canonicalText)
        assertEquals("plus", refs[2].canonicalText)
    }

    @Test
    fun testParam() {
        val refs = doTest<KtParameter>()
        assertEquals(3, refs.size)
        assertEquals("n", refs[0].canonicalText)
        assertEquals("component1", refs[1].canonicalText)
        assertTrue(refs[2] is KtDestructuringDeclarationReference)
    }

    @Test
    fun testComponentFun() {
        val refs = doTest<KtFunction>()
        assertEquals(2, refs.size)
        assertEquals("component1", refs[0].canonicalText)
        assertTrue(refs[1] is KtDestructuringDeclarationReference)
    }

    @Test
    fun testInvokeFun() {
        val refs = doTest<KtFunction>()
        assertEquals(2, refs.size)
        assertEquals("invoke", refs[0].canonicalText)
        assertTrue(refs[1] is KtInvokeFunctionReference)
    }

    @Test
    fun testImportAliasSearchInFileWithInvalidDirectory() {
        myFixture.configureByText("Target.kt", "package a\n\nclass Tar<caret>get\n")
        val references = runReadAction {
            val target = myFixture.elementAtCaret.getParentOfType<KtClass>(false)!!
            val invalidDirectory = LightVirtualFile("dir").also { it.isValid = false }
            val usage = object : LightVirtualFile("Usage.kt", KotlinFileType.INSTANCE, "import a.Target as Alias\n\nval x: Alias? = null\n") {
                override fun getParent(): VirtualFile = invalidDirectory
            }
            val usageFile = PsiManager.getInstance(myFixture.project).findFile(usage)!!

            ReferencesSearch.search(target, LocalSearchScope(usageFile)).findAll()
        }
        assertEquals(0, references.size)
    }

    @Test
    fun testLightMethodSearchPreservesScopeForOtherExecutors() {
        val kotlinFile = myFixture.addFileToProject(
            "Sample.kt",
            """
                data class Sample(var value: Int)

                fun use(sample: Sample) {
                    sample.value
                    sample.component1()
                    val (value) = sample
                }
            """.trimIndent()
        )
        val javaFile = myFixture.addFileToProject(
            "Usage.java",
            """
                class Usage {
                    void use(Sample sample) {
                        sample.getValue();
                        sample.setValue(1);
                        sample.component1();
                    }
                }
            """.trimIndent()
        )
        val parameter = runReadAction {
            (kotlinFile as KtFile).declarations.filterIsInstance<KtClass>().single().primaryConstructorParameters.single()
        }
        val methodSearches = ConcurrentLinkedQueue<Pair<String, SearchScope>>()
        MethodReferencesSearch.EP_NAME.point.registerExtension(
            QueryExecutor { parameters, _ ->
                runReadAction {
                    if (parameters.method.containingClass?.qualifiedName == "Sample") {
                        methodSearches.add(parameters.method.name to parameters.effectiveSearchScope)
                    }
                }
                true
            },
            myFixture.testRootDisposable
        )

        val references = runReadActionBlocking { ReferencesSearch.search(parameter).findAll() }

        assertEquals(setOf("getValue", "setValue", "component1"), methodSearches.map { it.first }.toSet())
        for ((methodName, scope) in methodSearches) {
            assertTrue(scope.contains(kotlinFile.virtualFile), methodName)
            assertTrue(scope.contains(javaFile.virtualFile), methodName)
        }
        assertEquals(mapOf("Sample.kt" to 3, "Usage.java" to 3), references.groupingBy { runReadActionBlocking {  it.element.containingFile.name } }.eachCount())
    }

    @Test
    fun testFunctionSearchKeepsKotlinUsagesFromOtherExecutors() {
        checkLightMethodSearchKeepsKotlinUsagesFromOtherExecutors("function")
    }

    @Test
    fun testPropertySearchKeepsKotlinUsagesFromOtherExecutors() {
        checkLightMethodSearchKeepsKotlinUsagesFromOtherExecutors("property")
    }

    @Test
    fun testConstructorParameterSearchKeepsKotlinUsagesFromOtherExecutors() {
        checkLightMethodSearchKeepsKotlinUsagesFromOtherExecutors("parameter")
    }

    private fun checkLightMethodSearchKeepsKotlinUsagesFromOtherExecutors(memberName: String) {
        val kotlinFile = myFixture.addFileToProject(
            "Sample.kt",
            """
                class Sample(val parameter: Int) {
                    val property: Int get() = parameter
                    fun function() = parameter
                }
            """.trimIndent()
        ) as KtFile
        val stubFile = myFixture.addFileToProject(
            "SampleStub.kt",
            """
                interface SampleStub {
                    fun getParameter(): Int
                    fun getProperty(): Int
                    fun function(): Int
                }
            """.trimIndent()
        ) as KtFile
        val target = runReadAction {
            val klass = kotlinFile.declarations.single() as KtClass
            (klass.declarations + klass.primaryConstructorParameters).single { it.name == memberName }
        }
        MethodReferencesSearch.EP_NAME.point.registerExtension(
            QueryExecutor { parameters, consumer ->
                runReadAction {
                    if (parameters.method.containingClass?.qualifiedName != "Sample" ||
                        !parameters.scopeDeterminedByUser.contains(stubFile.virtualFile)
                    ) return@runReadAction true
                    val stubClass = stubFile.declarations.single() as KtClass
                    stubClass.declarations.filterIsInstance<KtNamedFunction>()
                        .filter { it.name == parameters.method.name }
                        .all { stub ->
                            val nameIdentifier = stub.nameIdentifier!!
                            consumer.process(
                                PsiReferenceBase.createSelfReference(
                                    stub,
                                    TextRange.from(nameIdentifier.startOffsetInParent, nameIdentifier.textLength),
                                    parameters.method
                                )
                            )
                        }
                }
            },
            myFixture.testRootDisposable
        )

        val references = runReadActionBlocking {
            ReferencesSearch.search(
                KotlinReferencesSearchParameters(target, kotlinOptions = KotlinReferencesSearchOptions(acceptCallableOverrides = true))
            ).findAll()
        }

        assertEquals(1, references.count { runReadAction { it.element.containingFile == stubFile } })
    }

    @Test
    fun testSyntheticAccessorSearchDoesNotAcceptOverloads() {
        checkSyntheticAccessorSearch(
            KotlinReferencesSearchOptions(acceptCallableOverrides = true, acceptOverloads = true),
            expectedCount = 4
        )
    }

    @Test
    fun testSyntheticAccessorSearchDoesNotAcceptExtensions() {
        checkSyntheticAccessorSearch(
            KotlinReferencesSearchOptions(acceptCallableOverrides = true, acceptExtensionsOfDeclarationClass = true),
            expectedCount = 3
        )
    }

    private fun checkSyntheticAccessorSearch(options: KotlinReferencesSearchOptions, expectedCount: Int) {
        myFixture.configureByText(
            "Sample.kt",
            """
                class C {
                    fun get<caret>Foo() = 1
                    fun getFoo(value: Int) = value
                    fun foo() = 2
                    fun use() {
                        getFoo()
                        getFoo(1)
                        foo()
                    }
                }

                fun C.getFoo(value: String) = value
                fun C.foo(value: Int) = value
                val C.foo: Int get() = 3

                fun use(c: C) {
                    c.getFoo()
                    c.getFoo(1)
                    c.getFoo("")
                    c.foo()
                    c.foo(1)
                    c.foo
                }
            """.trimIndent()
        )
        val target = runReadAction { myFixture.elementAtCaret.getParentOfType<KtNamedFunction>(false)!! }
        val names = runReadActionBlocking {
            ReferencesSearch.search(KotlinReferencesSearchParameters(target, kotlinOptions = options)).findAll().map { it.element.text }
        }

        assertEquals(List(expectedCount) { "getFoo" }, names)
    }

    @Test
    fun testDataClassConstructorSearchDoesNotAcceptCopyExtensions() {
        val file = myFixture.configureByText(
            "Sample.kt",
            """
                data class A(val n: Int)

                fun A.copy(text: String) = this

                fun use(a: A) {
                    A(1)
                    a.copy()
                    a.copy(text = "")
                }
            """.trimIndent()
        ) as KtFile
        val target = runReadAction { file.declarations.filterIsInstance<KtClass>().single().primaryConstructor!! }
        val names = runReadActionBlocking {
            ReferencesSearch.search(
                KotlinReferencesSearchParameters(
                    target,
                    kotlinOptions = KotlinReferencesSearchOptions(
                        acceptCallableOverrides = true,
                        acceptOverloads = true,
                        acceptExtensionsOfDeclarationClass = true
                    )
                )
            ).findAll().map { it.element.text }.sorted()
        }

        assertEquals(listOf("A", "copy"), names)
    }

    private inline fun <reified T : PsiElement> doTest(): List<PsiReference> {
        val psiFile = myFixture.configureByFile(fileName)
        val func = runReadAction { myFixture.elementAtCaret.getParentOfType<T>(false)!! }
        val refs = runReadActionBlocking { ReferencesSearch.search(func).findAll().sortedBy { it.element.textRange.startOffset } }

        // check that local reference search gives the same result
        try {
            ExpressionsOfTypeProcessor.prodMode()
            val localRefs = runReadActionBlocking { ReferencesSearch.search(func, LocalSearchScope(psiFile)).findAll() }
            assertEquals(refs.size, localRefs.size)
        } finally {
            ExpressionsOfTypeProcessor.resetMode()
        }

        return refs
    }

    companion object {
        private val DESCRIPTOR = KotlinLightProjectDescriptor.INSTANCE
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
