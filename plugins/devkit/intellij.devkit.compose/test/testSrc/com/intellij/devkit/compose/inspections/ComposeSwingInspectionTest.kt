// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.compose.inspections

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.inspections.quickfix.lightDevKitInspectionFixture
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.ResourceBundle

@TestApplication
class ComposeSwingInspectionTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk())
  }

  private val devKit by lightDevKitInspectionFixture(projectFixture, "kt")
  private val fixture get() = devKit.fixture
  private lateinit var runtime: PsiFile
  private lateinit var swingModifier: PsiFile

  @BeforeEach
  fun setUp() {
    fixture.enableInspections(
      ComposeSwingLambdaParameterInRestartableEffectInspection(),
      ComposeSwingRememberMissingInspection(),
      ComposeSwingSwingModifierWithoutDefaultInspection(),
      ComposeSwingSwingStyleWithoutDefaultInspection(),
    )
    runtime = addRuntime()
    swingModifier = addSwingModifier()
    fixture.addFileToProject("org/jetbrains/compose/swing/style/SwingStyle.kt", """
      package org.jetbrains.compose.swing.style
      interface SwingStyle<T> { companion object }
    """.trimIndent())
    fixture.addFileToProject("androidx/compose/runtime/snapshots/StateFactoryMarker.kt", """
      package androidx.compose.runtime.snapshots
      @Target(AnnotationTarget.FUNCTION)
      annotation class StateFactoryMarker
    """.trimIndent())
  }

  @Test
  fun `reports and suppresses lambda rule`() {
    assertEquals(1, problems("""
      @Composable fun Bad(action: () -> Unit) { LaunchedEffect(Unit) { action() } }
    """).size)
    assertEquals(0, problems("""
      @Composable fun Good(action: () -> Unit) { LaunchedEffect(action) { action() } }
      @Suppress("LambdaParameterInRestartableEffect")
      @Composable fun Suppressed(action: () -> Unit) { LaunchedEffect(Unit) { action() } }
    """).size)
  }

  @Test
  fun `reports and suppresses state rule`() {
    assertEquals(1, problems("""
      @Composable fun Bad() { mutableStateOf(1) }
    """).size)
    assertEquals(0, problems("""
      @Composable fun Good() { remember { mutableStateOf(1) } }
      @Suppress("RememberMissing")
      @Composable fun Suppressed() { mutableStateOf(2) }
    """).size)
  }

  @Test
  fun `reports and suppresses swing modifier default rule`() {
    assertEquals(1, swingProblems("""
      @Composable fun Widget(modifier: SwingModifier) = Unit
    """).size)
    assertEquals(1, swingProblems("""
      @Composable fun Widget(modifier: SwingModifier = SwingModifier.padded()) = Unit
    """).size)
    assertEquals(0, swingProblems("""
      @Composable fun Good(modifier: SwingModifier = SwingModifier) = Unit
      @Suppress("SwingModifierWithoutDefault")
      @Composable fun Suppressed(modifier: SwingModifier) = Unit
      @Composable private fun WidgetNode(modifier: SwingModifier) = Unit
    """).size)
  }

  @Test
  fun `reports and suppresses swing style default rule`() {
    assertEquals(1, swingProblems("""
      @Composable fun Button(style: SwingStyle<Any>) = Unit
    """).size)
    assertEquals(1, swingProblems("""
      @Composable fun Button(style: SwingStyle<Any> = SwingStyle { }) = Unit
    """).size)
    assertEquals(0, swingProblems("""
      @Composable fun Good(style: SwingStyle<Any> = SwingStyle) = Unit
      @Suppress("SwingStyleWithoutDefault")
      @Composable fun Suppressed(style: SwingStyle<Any>) = Unit
      @Composable private fun ButtonNode(style: SwingStyle<Any>) = Unit
    """).size)
  }

  @Test
  fun `invalidates composable anchor availability after roots change`() {
    val source = "@Composable fun Bad(action: () -> Unit) { LaunchedEffect(Unit) { action() } }"
    WriteCommandAction.runWriteCommandAction(fixture.project) { runtime.delete() }
    assertEquals(0, problems(source).size)
    val directory = fixture.tempDirFixture.findOrCreateDir("extraRoot")
    ModuleRootModificationUtil.updateModel(fixture.module) { model -> model.addContentEntry(directory).addSourceFolder(directory, false) }
    runtime = addRuntime()
    assertEquals(1, problems(source).size)
  }

  @Test
  fun `does not require detekt api`() {
    assertThrows(ClassNotFoundException::class.java) {
      ComposeSwingInspection::class.java.classLoader.loadClass("dev.detekt.api.Rule")
    }
  }

  @Test
  fun `runtime rule is disabled without the composable anchor`() {
    WriteCommandAction.runWriteCommandAction(fixture.project) { runtime.delete() }
    fixture.configureByText("Test.kt", "fun test() {}")
    val holder = ProblemsHolder(InspectionManager.getInstance(fixture.project), fixture.file, true)
    val visitor = runReadActionBlocking { ComposeSwingRememberMissingInspection().buildVisitor(holder, true) }
    assertSame(PsiElementVisitor.EMPTY_VISITOR, visitor)
    runReadActionBlocking {
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingThrowawayComponentInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingValidateRootOverrideInspection().buildVisitor(holder, true))
      assertFalse(ComposeSwingSwingNodeUpdateIgnoresValueInspection().buildVisitor(holder, true) === PsiElementVisitor.EMPTY_VISITOR)
    }
  }

  @Test
  fun `analysis api rule runs through the inspection pass`() {
    fixture.enableInspections(ComposeSwingUnnecessaryLaunchedEffectInspection())
    assertEquals(0, problems("""
      @Composable fun Example() { LaunchedEffect(Unit) { println("done") } }
    """).size)
  }

  @Test
  fun `computed state rules report and suppress diagnostics`() {
    fixture.addFileToProject("androidx/compose/runtime/ComputedState.kt", """
      package androidx.compose.runtime
      interface MutableIntState { var intValue: Int }
      fun neverEqualPolicy(): Any = Any()
      fun <T> computedStateOf(policy: Any? = null, calculation: () -> T): T = calculation()
    """.trimIndent())
    fixture.enableInspections(ComposeSwingComputedStateNeverEqualPolicyInspection(), ComposeSwingComputedStateWriteInspection())
    fixture.configureByText("ComputedStateTest.kt", """
      import androidx.compose.runtime.*

      fun badPolicy() = computedStateOf(neverEqualPolicy()) { 1 }
      fun badWrite(state: MutableIntState) = computedStateOf { state.intValue = 1 }
    """.trimIndent())
    val messages = fixture.doHighlighting().mapNotNull { it.description }
    assertEquals(1, messages.count { it.startsWith("Using `neverEqualPolicy()` with `computedStateOf`") }, messages.toString())
    assertEquals(1, messages.count { it.startsWith("The calculation of computedStateOf runs in a read-only snapshot") }, messages.toString())

    fixture.configureByText("ComputedStateTest.kt", """
      import androidx.compose.runtime.*

      fun safe(state: MutableIntState) = computedStateOf { state.intValue }
      @Suppress("ComputedStateNeverEqualPolicy")
      fun suppressedPolicy() = computedStateOf(neverEqualPolicy()) { 1 }
      @Suppress("ComputedStateWrite")
      fun suppressedWrite(state: MutableIntState) = computedStateOf { state.intValue = 1 }
    """.trimIndent())
    val suppressedMessages = fixture.doHighlighting().mapNotNull { it.description }
    assertEquals(0, suppressedMessages.count { it.startsWith("Using `neverEqualPolicy()` with `computedStateOf`") }, suppressedMessages.toString())
    assertEquals(0, suppressedMessages.count { it.startsWith("The calculation of computedStateOf runs in a read-only snapshot") },
                 suppressedMessages.toString())
  }

  @Test
  fun `multiple modifier rule resolves a generic type alias`() {
    fixture.enableInspections(ComposeSwingMultipleSwingModifierParametersInspection())
    enableVisibleSeverity("MultipleSwingModifierParameters")
    fixture.configureByText("SwingTest.kt", """
      import androidx.compose.runtime.Composable
      import org.jetbrains.compose.swing.modifier.SwingModifier

      typealias Slot<T> = @Composable (SwingModifier, SwingModifier, T) -> Unit
      fun host(content: Slot<Int>) = Unit
    """.trimIndent())
    val messages = fixture.doHighlighting(HighlightSeverity.INFORMATION).mapNotNull { it.description }
    assertEquals(1, messages.count { it.startsWith("The function type's parameter is another `SwingModifier` parameter.") },
                 messages.toString())
  }

  @Test
  fun `reports IntelliJ scheduling during composition`() {
    fixture.addFileToProject("com/intellij/openapi/application/Application.kt", """
      package com.intellij.openapi.application
      interface Application { fun invokeLater(action: () -> Unit) }
    """.trimIndent())
    fixture.enableInspections(ComposeSwingWorkScheduledDuringCompositionInspection(), ComposeSwingBlockingCallInCompositionInspection())
    fixture.configureByText("SchedulingTest.kt", """
      import androidx.compose.runtime.Composable
      import com.intellij.openapi.application.Application

      @Composable fun Example(application: Application) { application.invokeLater {} }
      fun ordinary(application: Application) { application.invokeLater {} }
    """.trimIndent())
    val messages = fixture.doHighlighting(HighlightSeverity.INFORMATION).mapNotNull { it.description }
    assertEquals(1, messages.count { it.contains("is called while composing. Recomposition can enqueue work") }, messages.toString())
    assertFalse(messages.any { it.contains("can block the event dispatch thread") }, messages.toString())
  }

  @Test
  fun `reports IntelliJ blocking and recursive layout calls`() {
    fixture.addFileToProject("com/intellij/platform/ide/progress/Progress.kt", """
      package com.intellij.platform.ide.progress
      fun runWithModalProgressBlocking() {}
    """.trimIndent())
    fixture.addFileToProject("com/intellij/util/ui/UIUtil.kt", """
      package com.intellij.util.ui
      object UIUtil { fun layoutRecursively() {} }
    """.trimIndent())
    fixture.enableInspections(ComposeSwingBlockingCallInCompositionInspection(), ComposeSwingSynchronousRecursiveValidationInspection())
    fixture.configureByText("PlatformCallsTest.kt", """
      import androidx.compose.runtime.Composable
      import com.intellij.platform.ide.progress.runWithModalProgressBlocking
      import com.intellij.util.ui.UIUtil

      @Composable fun Example() { runWithModalProgressBlocking(); UIUtil.layoutRecursively() }
      fun ordinary() { runWithModalProgressBlocking() }
    """.trimIndent())
    val messages = fixture.doHighlighting(HighlightSeverity.INFORMATION).mapNotNull { it.description }
    assertEquals(1, messages.count { it.contains("can block the event dispatch thread") }, messages.toString())
    assertEquals(1, messages.count { it.contains("forces synchronous") }, messages.toString())
  }

  @Test
  fun `node rules resolve references through the inspection pass`() {
    fixture.addFileToProject("java/awt/Component.java", "package java.awt; public class Component {}")
    fixture.addFileToProject("javax/swing/JComponent.java", "package javax.swing; public class JComponent extends java.awt.Component {}")
    fixture.addFileToProject("javax/swing/JPanel.java", "package javax.swing; public class JPanel extends JComponent {}")
    fixture.addFileToProject("java/awt/event/ActionListener.java", """
      package java.awt.event;
      public interface ActionListener { void actionPerformed(Object event); }
    """.trimIndent())
    fixture.addFileToProject("javax/swing/AbstractButton.java", """
      package javax.swing;
      public class AbstractButton extends JComponent {
        public void addActionListener(java.awt.event.ActionListener listener) {}
      }
    """.trimIndent())
    fixture.addFileToProject("javax/swing/JButton.java", "package javax.swing; public class JButton extends AbstractButton {}")
    fixture.addFileToProject("org/jetbrains/compose/swing/node/SwingNode.kt", """
      package org.jetbrains.compose.swing.node
      import androidx.compose.runtime.Composable
      import java.awt.Component
      class SwingNodeUpdater<T : Component> {
        fun <V> set(value: V, block: T.(V) -> Unit) {}
      }
      @Composable fun <T : Component> SwingNode(factory: () -> T, update: SwingNodeUpdater<T>.() -> Unit = {}) {}
    """.trimIndent())
    fixture.enableInspections(
      ComposeSwingSwingNodeFactoryReadsDeclaredValueInspection(),
      ComposeSwingSwingNodeUpdateStoresCallbackInspection(),
      ComposeSwingSwingNodeUpdateIgnoresValueInspection(),
    )
    fixture.configureByText("NodeTest.kt", """
      import androidx.compose.runtime.Composable
      import javax.swing.JButton
      import javax.swing.JPanel
      import org.jetbrains.compose.swing.node.SwingNode

      class ActionButton : JButton() {
        var onClick: () -> Unit = {}
        init { addActionListener { onClick() } }
      }
      fun log(value: Any?) {}

      @Composable fun factory(panel: JPanel) { SwingNode(factory = { panel }) }
      @Composable fun callback(onClick: () -> Unit) {
        SwingNode(factory = { ActionButton() }, update = { set(onClick) { this.onClick = it } })
      }
      @Composable fun ignores(value: String) { SwingNode(factory = { JButton() }, update = { set(value) {} }) }
      @Composable fun reads(value: String) { SwingNode(factory = { JButton() }, update = { set(value) { log(it) } }) }
      @Suppress("SwingNodeUpdateIgnoresValue")
      @Composable fun suppressed(value: String) { SwingNode(factory = { JButton() }, update = { set(value) {} }) }
    """.trimIndent())
    val messages = fixture.doHighlighting().mapNotNull { it.description }
    assertEquals(1, messages.count { it.startsWith("Only the initial `panel` reaches the component.") }, messages.toString())
    assertEquals(1, messages.count { it.startsWith("`ActionButton` listens to its own events to call `onClick`.") }, messages.toString())
    assertEquals(1, messages.count { it.startsWith("This `set` block never reads its value") }, messages.toString())
  }

  @Test
  fun `swing rules do not run without the Compose Swing anchor`() {
    WriteCommandAction.runWriteCommandAction(fixture.project) { swingModifier.delete() }
    fixture.enableInspections(ComposeSwingThrowawayComponentInspection(), ComposeSwingValidateRootOverrideInspection())
    fixture.configureByText("Test.kt", """
      import javax.swing.JButton
      import javax.swing.JPanel

      fun background() = JButton().background
      @Suppress("ThrowawayComponent")
      fun suppressedBackground() = JButton().background
      class Host : JPanel() {
        override fun isValidateRoot() = true
      }
      class Model {
        fun isValidateRoot() = true
      }
    """.trimIndent())
    val messages = fixture.doHighlighting().mapNotNull { it.description }
    assertEquals(0, messages.count { it.startsWith("This component is built only to read something from it") }, messages.toString())
    assertEquals(0, messages.count { it.startsWith("This override changes where revalidation stops") }, messages.toString())
  }

  @Test
  fun `foundation rule reports layout managers in Compose Swing modules`() {
    fixture.addFileToProject("java/awt/LayoutManager.java", "package java.awt; public interface LayoutManager {}")
    fixture.enableInspections(ComposeSwingPreferFoundationLayoutInspection())
    enableVisibleSeverity("PreferFoundationLayout")
    fixture.configureByText("Test.kt", """
      import java.awt.LayoutManager
      abstract class Placer : LayoutManager
    """.trimIndent())
    val messages = fixture.doHighlighting(HighlightSeverity.INFORMATION).mapNotNull { it.description }
    assertEquals(1, messages.count { it.startsWith("This declaration defines a layout by hand.") }, messages.toString())
  }

  @Test
  fun `uses the required anchor for each rule set`() {
    WriteCommandAction.runWriteCommandAction(fixture.project) { swingModifier.delete() }
    fixture.configureByText("Test.kt", "fun test() {}")
    val holder = ProblemsHolder(InspectionManager.getInstance(fixture.project), fixture.file, true)
    runReadActionBlocking {
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingSwingModifierWithoutDefaultInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingSwingStyleWithoutDefaultInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingUnheldColumnComparatorInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingComposableParamOrderInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingComposableLambdaParameterNamingInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingComposableLambdaParameterPositionInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingComputedStateNeverEqualPolicyInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingComputedStateWriteInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingBlockingCallInCompositionInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingWorkScheduledDuringCompositionInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingComponentBoundCallInDrawScopeInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingPreferComposableCellsInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingDirectSchedulingInSwingNodeInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingPreferFoundationLayoutInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingPreferCanvasDrawingInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingUnusedTransitionTargetStateInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingUnusedAnimatedContentTargetStateInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingSwingNodeUpdateIgnoresValueInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingThrowawayComponentInspection().buildVisitor(holder, true))
      assertSame(PsiElementVisitor.EMPTY_VISITOR, ComposeSwingValidateRootOverrideInspection().buildVisitor(holder, true))
    }

    WriteCommandAction.runWriteCommandAction(fixture.project) { swingModifier = addSwingModifier() }
    runReadActionBlocking {
      assertFalse(ComposeSwingComposableParamOrderInspection().buildVisitor(holder, true) === PsiElementVisitor.EMPTY_VISITOR)
      assertFalse(ComposeSwingComputedStateNeverEqualPolicyInspection().buildVisitor(holder, true) === PsiElementVisitor.EMPTY_VISITOR)
      assertFalse(ComposeSwingComputedStateWriteInspection().buildVisitor(holder, true) === PsiElementVisitor.EMPTY_VISITOR)
      assertFalse(ComposeSwingUnusedAnimatedContentTargetStateInspection().buildVisitor(holder, true) === PsiElementVisitor.EMPTY_VISITOR)
    }
  }

  @Test
  fun `registers and constructs all supported library rules`() {
    val ruleSetType = Class.forName("org.jetbrains.compose.swing.rules.ComposeSwingRuleSets")
    val ruleSetInstance = ruleSetType.getField("INSTANCE").get(null)
    val ruleSets = ruleSetType.getMethod("getRuleSets").invoke(ruleSetInstance) as Map<*, *>
    val ruleType = Class.forName("org.jetbrains.compose.swing.rules.ComposeSwingRule")
    fun ruleProperty(rule: Any, name: String): Any = ruleType.getMethod("get$name").invoke(rule)
    val rules = ruleSets
      .filterKeys { it != "compose-swing-internal" && it != "androidx-annotations" }
      .values
      .filterIsInstance<List<*>>()
      .flatten()
      .filterNotNull()
      .associateBy { ruleProperty(it, "Id") as String }
    val inspections = LocalInspectionEP.LOCAL_INSPECTION.extensionList.mapNotNull { extension ->
      val inspectionClass = runCatching {
        Class.forName("com.intellij.devkit.compose.inspections.ComposeSwing${extension.shortName}Inspection")
      }.getOrNull()?.takeIf { ComposeSwingInspection::class.java.isAssignableFrom(it) } ?: return@mapNotNull null
      extension to inspectionClass
    }
    assertEquals(97, inspections.size)
    assertEquals(rules.keys - "PreviewNeedsComposableAnnotation", inspections.map { it.first.shortName }.toSet())
    val groupByRuleId = ruleSets
      .filterKeys { it != "compose-swing-internal" && it != "androidx-annotations" }
      .flatMap { (group, entries) ->
        (entries as List<*>).filterNotNull().map { ruleProperty(it, "Id") as String to group as String }
      }
      .toMap()
    val groupKeys = mapOf(
      "compose-runtime" to "inspection.group.compose.runtime",
      "compose-swing-core" to "inspection.group.compose.swing.core",
      "compose-swing-foundation" to "inspection.group.compose.swing.foundation",
      "compose-swing-components" to "inspection.group.compose.swing.components",
      "compose-swing-animation" to "inspection.group.compose.swing.animation",
    )
    val bundle = ResourceBundle.getBundle("messages.DevkitComposeBundle")
    for (shortName in listOf("ComputedStateNeverEqualPolicy", "ComputedStateWrite")) {
      val extension = inspections.single { it.first.shortName == shortName }.first
      assertNotNull(LocalInspectionToolWrapper(extension).loadDescription(), shortName)
    }
    for ((extension, _) in inspections) {
      val groupKey = groupKeys.getValue(groupByRuleId.getValue(extension.shortName))
      assertEquals(groupKey, extension.groupKey, extension.shortName)
      assertEquals(listOf(bundle.getString(groupKey)), extension.getGroupPath()?.toList(), extension.shortName)
    }

    fixture.configureByText("Test.kt", "fun test() {}")
    val holder = ProblemsHolder(InspectionManager.getInstance(fixture.project), fixture.file, true)
    for ((_, inspectionClass) in inspections) {
      val inspection = inspectionClass.getDeclaredConstructor().newInstance() as ComposeSwingInspection
      val visitor = runReadActionBlocking { inspection.buildVisitor(holder, true) }
      assertFalse(visitor === PsiElementVisitor.EMPTY_VISITOR, inspectionClass.simpleName)
    }
  }

  private fun enableVisibleSeverity(shortName: String) {
    val profile = ProjectInspectionProfileManager.getInstance(fixture.project).currentProfile
    profile.setErrorLevel(checkNotNull(HighlightDisplayKey.find(shortName)), HighlightDisplayLevel.WARNING, fixture.project)
  }

  private fun addSwingModifier(): PsiFile = fixture.addFileToProject("org/jetbrains/compose/swing/modifier/SwingModifier.kt", """
    package org.jetbrains.compose.swing.modifier
    interface SwingModifier { companion object }
  """.trimIndent())

  private fun addRuntime(): PsiFile = fixture.addFileToProject("androidx/compose/runtime/Runtime.kt", """
    package androidx.compose.runtime
    @Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE)
    annotation class Composable
    fun LaunchedEffect(key: Any?, block: () -> Unit) {}
    @androidx.compose.runtime.snapshots.StateFactoryMarker
    fun mutableStateOf(value: Int): MutableState = MutableState()
    class MutableState
    @Composable fun <T> remember(block: () -> T): T = block()
  """.trimIndent())

  private fun problems(body: String): List<String> {
    fixture.configureByText("Test.kt", """
      import androidx.compose.runtime.*
      $body
    """.trimIndent())
    val messages = fixture.doHighlighting().mapNotNull { it.description }
    assertFalse(messages.any { it.contains("Exception", ignoreCase = true) }, messages.toString())
    return messages.filter {
      it.startsWith("This effect captures a callback outside its keys") ||
        it.startsWith("This call to `mutableStateOf` creates state during composition")
    }
  }

  private fun swingProblems(body: String): List<String> {
    fixture.configureByText("SwingTest.kt", """
      import androidx.compose.runtime.*
      import org.jetbrains.compose.swing.modifier.SwingModifier
      import org.jetbrains.compose.swing.style.SwingStyle
      $body
    """.trimIndent())
    val messages = fixture.doHighlighting().mapNotNull { it.description }
    assertFalse(messages.any { it.contains("Exception", ignoreCase = true) }, messages.toString())
    return messages.filter {
      it.startsWith("The `modifier` parameter") || it.startsWith("The `style` parameter")
    }
  }
}