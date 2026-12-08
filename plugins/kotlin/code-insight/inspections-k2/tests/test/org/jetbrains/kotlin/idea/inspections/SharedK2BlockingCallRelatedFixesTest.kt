// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.fixtures.MavenDependencyUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.build.joinToReadableString
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private val ktProjectDescriptor = object : KotlinWithJdkAndRuntimeLightProjectDescriptor(
    listOf(TestKotlinArtifacts.kotlinStdlib), listOf(TestKotlinArtifacts.kotlinStdlibSources)
) {
    override fun configureModule(module: Module, model: ModifiableRootModel) {
        super.configureModule(module, model)
        MavenDependencyUtil.addFromMaven(model, "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.6.4")
    }
}

@TestApplication
internal class SharedK2BlockingCallRelatedFixesTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = ktProjectDescriptor)

    private lateinit var currentInspection: BlockingMethodInNonBlockingContextInspection

    @BeforeEach
    fun setUp() {
        fixture.addFileToProject(
            "org/jetbrains/annotations/Blocking.java",
            """
                package org.jetbrains.annotations; 

                public @interface Blocking {}
            """.trimIndent()
        )
        fixture.addFileToProject(
            "org/jetbrains/annotations/NonBlocking.java",
            """
                package org.jetbrains.annotations; 

                public @interface NonBlocking {}
            """.trimIndent()
        )
        fixture.addFileToProject(
            "blockingMethod.kt",
            """
                import org.jetbrains.annotations.Blocking

                @Blocking fun block(): Int { return 42 }
            """.trimIndent()
        )
        currentInspection = BlockingMethodInNonBlockingContextInspection()
        fixture.enableInspections(currentInspection)
    }

    @Test
    fun `test wrap in withContext`() {
        currentInspection.myConsiderUnknownContextBlocking = false

        fixture.configureByText(
            "wrapInWithContext.kt",
            """                            
                suspend fun wrapWithContextFix() {
                    val variable = <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">blo<caret>ck</warning>()
                    print(variable)
                }
            """.trimIndent()
        )
        fixture.checkHighlighting()

        val action = fixture.getAvailableIntention("Wrap call in 'withContext'")
        fixture.launchAction(action!!)

        fixture.checkResult(
            """
                import kotlinx.coroutines.Dispatchers
                import kotlinx.coroutines.withContext

                suspend fun wrapWithContextFix() {
                    val variable = withContext(Dispatchers.IO) {
                        block()
                    }
                    print(variable)
                }
            """.trimIndent()
        )
    }

    @Test
    fun `test add dispatcher in flow generator`() {
        fixture.configureByText(
            "ioDispatcherInFlow.kt",
            """
            import kotlinx.coroutines.flow.flow

            fun flowFix() {
                flow<Int> { <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">blo<caret>ck</warning>() }
            }
        """.trimIndent()
        )
        fixture.checkHighlighting()

        val action = fixture.getAvailableIntention("Flow on 'Dispatchers.IO'")
        fixture.launchAction(action!!)

        fixture.checkResult(
            """
                import kotlinx.coroutines.Dispatchers
                import kotlinx.coroutines.flow.flow
                import kotlinx.coroutines.flow.flowOn

                fun flowFix() {
                    flow<Int> { block() }
                        .flowOn(Dispatchers.IO)
                }
            """.trimIndent()
        )
    }

    @Test
    fun `test add dispatcher in flow`() {
        fixture.configureByText(
            "ioDispatcherInFlow.kt",
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.flow.flowOf
            import kotlinx.coroutines.flow.flowOn
            import kotlinx.coroutines.flow.map

            fun flowFix() {
                flowOf(1,2,4)
                    .map { 
                        <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">blo<caret>ck</warning>()
                    }
            }
        """.trimIndent()
        )
        fixture.checkHighlighting()

        val action = fixture.getAvailableIntention("Flow on 'Dispatchers.IO'")
        fixture.launchAction(action!!)

        fixture.checkResult(
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.flow.flowOf
            import kotlinx.coroutines.flow.flowOn
            import kotlinx.coroutines.flow.map

            fun flowFix() {
                flowOf(1, 2, 4)
                    .map {
                        block()
                    }
                    .flowOn(Dispatchers.IO)
            }
        """.trimIndent()
        )
    }

    @Test
    fun `test add flowOn to flow generator`() {
        fixture.configureByText(
            "ioDispatcherInFlow.kt",
            """
            import kotlinx.coroutines.flow.flow

            fun flowFix() {
                flow<Int> { <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">blo<caret>ck</warning>()}
            }
        """.trimIndent()
        )
        fixture.checkHighlighting()

        val action = fixture.getAvailableIntention("Flow on 'Dispatchers.IO'")
        fixture.launchAction(action!!)

        fixture.checkResult(
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.flow.flow
            import kotlinx.coroutines.flow.flowOn

            fun flowFix() {
                flow<Int> { block() }
                    .flowOn(Dispatchers.IO)
            }
        """.trimIndent()
        )
    }

    @Test
    fun `test replace unknown dispatcher in flow`() {
        fixture.configureByText(
            "ioDispatcherInFlow.kt",
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.flow.flowOf
            import kotlinx.coroutines.flow.flowOn
            import kotlinx.coroutines.flow.map

            fun flowFix() {
                flowOf(1,2,4)
                    .map { 
                        <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">blo<caret>ck</warning>()
                    }
                    .flowOn(Dispatchers.Main)
            }
        """.trimIndent()
        )
        fixture.checkHighlighting()

        val action = fixture.getAvailableIntention("Flow on 'Dispatchers.IO'")
        fixture.launchAction(action!!)

        fixture.checkResult(
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.flow.flowOf
            import kotlinx.coroutines.flow.flowOn
            import kotlinx.coroutines.flow.map

            fun flowFix() {
                flowOf(1,2,4)
                    .map { 
                        block()
                    }
                    .flowOn(Dispatchers.IO)
            }
        """.trimIndent()
        )
    }

    @Test
    fun `test replace unknown dispatcher in withContext`() {
        fixture.configureByText(
            "ioDispatcherSwitch.kt",
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.withContext

            suspend fun switchContext() {
                withContext(Dispatchers.Main) {
                    <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">blo<caret>ck</warning>()
                }
            }
        """.trimIndent()
        )
        fixture.checkHighlighting()
        val action = fixture.getAvailableIntention("Switch to 'Dispatchers.IO' context")

        fixture.launchAction(action!!)
        fixture.checkResult(
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.withContext

            suspend fun switchContext() {
                withContext(Dispatchers.IO) {
                    block()
                }
            }
        """.trimIndent()
        )
    }

    @Test
    fun `test wrap dot qualified expression`() {
        currentInspection.myConsiderUnknownContextBlocking = false

        fixture.configureByText(
            "dotQualified.kt",
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.withContext
            import org.jetbrains.annotations.Blocking

            class Foo {
                @Blocking
                fun bar() {}
            }

            suspend fun wrapWithContextFix() {
                val variable = Foo().<warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">ba<caret>r</warning>()
                print(variable)
            }
        """.trimIndent()
        )
        fixture.checkHighlighting()
        val action = fixture.getAvailableIntention("Wrap call in 'withContext'")

        fixture.launchAction(action!!)
        fixture.checkResult(
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.withContext
            import org.jetbrains.annotations.Blocking

            class Foo {
                @Blocking
                fun bar() {}
            }

            suspend fun wrapWithContextFix() {
                val variable = withContext(Dispatchers.IO) {
                    Foo().bar()
                }
                print(variable)
            }
        """.trimIndent()
        )
    }

    @Test
    fun `test no significantly valuable fixes in non-suspendable context`() {
        fixture.configureByText(
            "noIntentions.kt",
            """
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.withContext
            import org.jetbrains.annotations.NonBlocking

            fun acceptSimpleBlock(block: () -> Unit) { block() }

            @NonBlocking
            fun differentContexts() {
                acceptSimpleBlock {
                    <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">block</warning>()  
                }
            }
        """.trimIndent()
        )
        fixture.checkHighlighting()
        val availableIntentions = fixture.availableIntentions.map { it.familyName }
        assertTrue(availableIntentions.contains("Create test"), availableIntentions.joinToReadableString())
    }

    @Test
    fun `test consider unknown contexts blocking intention`() {
        val old = InspectionProfileImpl.INIT_INSPECTIONS
        InspectionProfileImpl.INIT_INSPECTIONS = true
        Disposer.register(fixture.testRootDisposable) { InspectionProfileImpl.INIT_INSPECTIONS = old }
        fixture.allowTreeAccessForAllFiles()
        fixture.configureByText(
            "UnknownContext.kt",
            """
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

class CustomContext: CoroutineContext {
    override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R): R = <info descr="TODO()" textAttributesKey="TODO_DEFAULT_ATTRIBUTES">TODO()</info>
    override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? = <info descr="TODO()" textAttributesKey="TODO_DEFAULT_ATTRIBUTES">TODO()</info>
    override fun minusKey(key: CoroutineContext.Key<*>): CoroutineContext = <info descr="TODO()" textAttributesKey="TODO_DEFAULT_ATTRIBUTES">TODO()</info>
}

suspend fun unknownContext() {
    withContext(CustomContext()) {
        <info descr="Consider unknown contexts non-blocking" textAttributesKey="INFORMATION_ATTRIBUTES">blo<caret>ck</info>()
    }
}        """.trimIndent()
        )
        fixture.checkHighlighting(false, true, false)
        val action = fixture.getAvailableIntention("Consider unknown contexts non-blocking")

        fixture.launchAction(action!!)
        val warning = fixture.doHighlighting(HighlightSeverity.WARNING)
            .firstOrNull { info ->
                info.description == "Possibly blocking call in non-blocking context could lead to thread starvation" && TextRange.create(info) == TextRange(511, 516)
            }

        assertNotNull(warning, "Inspection should report blocking call with unknown contexts considered non-blocking")
        val reverseAction = fixture.getAvailableIntention("Consider unknown contexts blocking")
        fixture.launchAction(reverseAction!!)
        val info = fixture.doHighlighting(HighlightSeverity.INFORMATION)
            .firstOrNull {
                it.description == "Consider unknown contexts non-blocking" && TextRange.create(it) == TextRange(511, 516)
            }
        assertNotNull(info, "Inspection should NOT report blocking call with unknown contexts considered blocking," +
                                     " but should have intention to change behaviour instead")
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ktProjectDescriptor)
    }
}
