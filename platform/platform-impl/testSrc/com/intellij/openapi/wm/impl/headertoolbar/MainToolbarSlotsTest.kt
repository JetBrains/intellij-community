// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.headertoolbar

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.impl.stubFrameHelper
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.util.ui.EDT
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

@TestApplication
internal class MainToolbarSlotsTest {
  private val project by projectFixture(openAfterCreation = true)

  @Test
  fun `slots mount in LEFT, CENTER, and RIGHT relative to built-in toolbars, keep unchanged instances on reorder, and cancel on UI`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val slotsFlow = MutableStateFlow<List<MainToolbarSlot>>(emptyList())
      val toolbarScope = childScope("MainToolbarTest")
      val createdKeys = CopyOnWriteArrayList<String>()
      val cancelledOnPureUi = CopyOnWriteArrayList<String>()
      val disposedOnPureUi = CopyOnWriteArrayList<String>()
      val backgroundStarted = CopyOnWriteArrayList<String>()
      val scopesByKey = LinkedHashMap<String, CoroutineScope>()
      val componentsByKey = LinkedHashMap<String, TrackingSlotButton>()

      fun slot(key: String, group: HorizontalLayout.Group, width: Int = 50): MainToolbarSlot {
        return MainToolbarSlot(key = key, group = group) { slotScope, slotDisposable ->
          assertThat(EDT.isCurrentThreadEdt()).isTrue()
          assertThat(ApplicationManager.getApplication().isWriteIntentLockAcquired).isFalse()
          createdKeys.add(key)
          scopesByKey[key] = slotScope
          Disposer.register(slotDisposable, Disposable {
            if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
              disposedOnPureUi.add(key)
            }
          })
          slotScope.launch(Dispatchers.Default) {
            backgroundStarted.add(key)
            awaitCancellation()
          }
          slotScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
              awaitCancellation()
            }
            finally {
              if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
                cancelledOnPureUi.add(key)
              }
            }
          }
          TrackingSlotButton(key, Dimension(width, 24)).also { componentsByKey[key] = it }
        }
      }

      try {
        val toolbar = withContext(uiContext) {
          MainToolbar(
            coroutineScope = toolbarScope,
            frame = null,
            isFullScreen = { false },
            slots = slotsFlow,
          )
        }
        toolbar.init()

        val builtInToolbars = withContext(uiContext) {
          toolbar.components.filterIsInstance<ActionToolbarImpl>()
        }
        assertThat(builtInToolbars).hasSize(3)
        val (leftBuiltIn, centerBuiltIn, rightBuiltIn) = builtInToolbars

        slotsFlow.value = listOf(
          slot("L1", HorizontalLayout.Group.LEFT),
          slot("L2", HorizontalLayout.Group.LEFT),
          slot("C1", HorizontalLayout.Group.CENTER),
          slot("R1", HorizontalLayout.Group.RIGHT),
          slot("R2", HorizontalLayout.Group.RIGHT),
        )

        awaitCondition {
          withContext(uiContext) { createdKeys.size == 5 && toolbar.componentCount == 8 } && backgroundStarted.size == 5
        }

        withContext(uiContext) {
          val expectedOrder = listOf<JComponent>(
            leftBuiltIn,
            componentsByKey.getValue("L1"),
            componentsByKey.getValue("L2"),
            centerBuiltIn,
            componentsByKey.getValue("C1"),
            componentsByKey.getValue("R1"),
            componentsByKey.getValue("R2"),
            rightBuiltIn,
          )
          assertThat(toolbar.components.toList()).containsExactlyElementsOf(expectedOrder)
          assertThat((toolbar.layout as HorizontalLayout).components().toList()).containsExactlyElementsOf(expectedOrder)

          toolbar.setBounds(0, 0, 1200, 40)
          toolbar.doLayout()
          assertThat(componentsByKey.getValue("L1").x).isGreaterThanOrEqualTo(leftBuiltIn.x + leftBuiltIn.width)
          assertThat(componentsByKey.getValue("L2").x).isGreaterThan(componentsByKey.getValue("L1").x)
          assertThat(componentsByKey.getValue("C1").x).isGreaterThanOrEqualTo(centerBuiltIn.x + centerBuiltIn.width)
          assertThat(componentsByKey.getValue("R2").x).isGreaterThan(componentsByKey.getValue("R1").x)
          assertThat(rightBuiltIn.x).isGreaterThan(componentsByKey.getValue("R2").x)
        }

        // Reorder L2/L1, move C1 to RIGHT, remove R1, and add R3; unchanged keys keep their component & scope without removeNotify.
        val l1Before = componentsByKey.getValue("L1")
        val l2Before = componentsByKey.getValue("L2")
        val c1Before = componentsByKey.getValue("C1")
        val r2Before = componentsByKey.getValue("R2")
        l1Before.removedCount.set(0)
        l2Before.removedCount.set(0)
        c1Before.removedCount.set(0)
        r2Before.removedCount.set(0)

        slotsFlow.value = listOf(
          slot("L2", HorizontalLayout.Group.LEFT),
          slot("L1", HorizontalLayout.Group.LEFT),
          slot("C1", HorizontalLayout.Group.RIGHT),
          slot("R2", HorizontalLayout.Group.RIGHT),
          slot("R3", HorizontalLayout.Group.RIGHT),
        )

        awaitCondition {
          withContext(uiContext) { "R3" in createdKeys && "R1" in cancelledOnPureUi && "R1" in disposedOnPureUi } &&
          "R3" in backgroundStarted
        }

        withContext(uiContext) {
          assertThat(createdKeys).containsExactly("L1", "L2", "C1", "R1", "R2", "R3")
          assertThat(scopesByKey.getValue("R1").isActive).isFalse()
          assertThat(scopesByKey.getValue("L1").isActive).isTrue()
          assertThat(scopesByKey.getValue("L2").isActive).isTrue()
          assertThat(scopesByKey.getValue("C1").isActive).isTrue()
          assertThat(scopesByKey.getValue("R2").isActive).isTrue()

          assertThat(l1Before.removedCount.get()).isZero()
          assertThat(l2Before.removedCount.get()).isZero()
          assertThat(c1Before.removedCount.get()).isZero()
          assertThat(r2Before.removedCount.get()).isZero()

          val r3 = componentsByKey.getValue("R3")
          val expectedUpdatedOrder = listOf<JComponent>(
            leftBuiltIn,
            l2Before,
            l1Before,
            centerBuiltIn,
            c1Before,
            r2Before,
            r3,
            rightBuiltIn,
          )
          assertThat(toolbar.components.toList()).containsExactlyElementsOf(expectedUpdatedOrder)
          assertThat((toolbar.layout as HorizontalLayout).components().toList()).containsExactlyElementsOf(expectedUpdatedOrder)

          toolbar.setBounds(0, 0, 1200, 40)
          toolbar.doLayout()
          assertThat(l2Before.bounds.x).isGreaterThanOrEqualTo(leftBuiltIn.bounds.x + leftBuiltIn.bounds.width)
          assertThat(l1Before.bounds.x).isGreaterThan(l2Before.bounds.x)
          assertThat(c1Before.bounds.x).isGreaterThanOrEqualTo(centerBuiltIn.bounds.x + centerBuiltIn.bounds.width)
          assertThat(r2Before.bounds.x).isGreaterThan(c1Before.bounds.x)
          assertThat(r3.bounds.x).isGreaterThan(r2Before.bounds.x)
          assertThat(rightBuiltIn.bounds.x).isGreaterThan(r3.bounds.x)
        }
      }
      finally {
        toolbarScope.coroutineContext.job.cancelAndJoin()
      }

      assertThat(cancelledOnPureUi).containsExactlyInAnyOrder("L1", "L2", "C1", "R1", "R2", "R3")
      assertThat(disposedOnPureUi).containsExactlyInAnyOrder("L1", "L2", "C1", "R1", "R2", "R3")
    }

  @Test
  fun `visible dynamic slot widths are included in calculatePreferredWidth, subtracted from CompressingLayoutStrategy, and ignored when hidden`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val slotsFlow = MutableStateFlow<List<MainToolbarSlot>>(emptyList())
      val toolbarScope = childScope("MainToolbarWidthTest")
      val slotComponentRef = arrayOfNulls<JComponent>(2)
      val centerActionGroup = ActionManager.getInstance().getAction("MainToolbarCenter") as DefaultActionGroup
      val compressibleAction = CompressibleTestAction(preferredWidth = 400, minWidth = 40)
      centerActionGroup.add(compressibleAction)

      try {
        val toolbar = withContext(uiContext) {
          MainToolbar(
            coroutineScope = toolbarScope,
            frame = null,
            isFullScreen = { false },
            slots = slotsFlow,
          )
        }
        toolbar.init()

        val centerToolbar = withContext(uiContext) {
          toolbar.components.filterIsInstance<ActionToolbarImpl>()[1]
        }

        val gap = JBUI.scale(10)
        val expectedSlotsExtraWidth = 70 + 50 + 2 * gap
        val baselinePreferredWidth = withContext(uiContext) {
          toolbar.calculatePreferredWidth()
        }
        val constrainedWidth = baselinePreferredWidth - 100
        val baselineCompressedWidth = withContext(uiContext) {
          toolbar.setBounds(0, 0, constrainedWidth, 40)
          toolbar.doLayout()
          centerToolbar.component.width
        }

        slotsFlow.value = listOf(
          MainToolbarSlot("right-a", HorizontalLayout.Group.RIGHT) { _, _ ->
            JPanel().apply { preferredSize = Dimension(70, 24) }.also { slotComponentRef[0] = it }
          },
          MainToolbarSlot("right-b", HorizontalLayout.Group.RIGHT) { _, _ ->
            JPanel().apply { preferredSize = Dimension(50, 24) }.also { slotComponentRef[1] = it }
          },
        )

        awaitCondition {
          withContext(uiContext) { slotComponentRef[0] != null && slotComponentRef[1] != null }
        }

        withContext(uiContext) {
          assertThat(toolbar.calculatePreferredWidth()).isEqualTo(baselinePreferredWidth + expectedSlotsExtraWidth)

          toolbar.setBounds(0, 0, constrainedWidth, 40)
          toolbar.doLayout()
          assertThat(centerToolbar.component.width).isEqualTo(baselineCompressedWidth - expectedSlotsExtraWidth)

          // Hiding one slot excludes its width and gap; hiding both restores the exact baseline width.
          slotComponentRef[1]!!.isVisible = false
          toolbar.doLayout()
          assertThat(toolbar.calculatePreferredWidth()).isEqualTo(baselinePreferredWidth + 70 + gap)
          assertThat(centerToolbar.component.width).isEqualTo(baselineCompressedWidth - (70 + gap))

          slotComponentRef[0]!!.isVisible = false
          toolbar.doLayout()
          assertThat(toolbar.calculatePreferredWidth()).isEqualTo(baselinePreferredWidth)
          assertThat(centerToolbar.component.width).isEqualTo(baselineCompressedWidth)
        }
      }
      finally {
        centerActionGroup.remove(compressibleAction)
        toolbarScope.coroutineContext.job.cancelAndJoin()
      }
    }

  @Test
  fun `recreated MainToolbar mounts current ProjectFrameHelper slots and creates fresh components`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val frameHelper = stubFrameHelper(project)
      val createdCount = AtomicInteger()
      val disposedOnPureUiCount = AtomicInteger()
      val nullSlotDisposedOnPureUi = AtomicBoolean()
      val nullSlotScopeInactive = AtomicBoolean()
      val backgroundRunningCount = AtomicInteger()

      frameHelper.setMainToolbarSlots(
        listOf(
          MainToolbarSlot("app:clock", HorizontalLayout.Group.RIGHT) { slotScope, slotDisposable ->
            val index = createdCount.incrementAndGet()
            slotScope.launch(Dispatchers.Default) {
              backgroundRunningCount.incrementAndGet()
              awaitCancellation()
            }
            Disposer.register(slotDisposable, Disposable {
              if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
                disposedOnPureUiCount.incrementAndGet()
              }
            })
            JButton("Clock #$index")
          },
          MainToolbarSlot("app:empty", HorizontalLayout.Group.LEFT) { slotScope, slotDisposable ->
            Disposer.register(slotDisposable, Disposable {
              nullSlotDisposedOnPureUi.set(
                EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired
              )
              nullSlotScopeInactive.set(!slotScope.isActive)
            })
            null
          },
        )
      )

      val firstScope = childScope("FirstMainToolbar")
      val firstButton: JButton
      try {
        val firstToolbar = withContext(uiContext) {
          MainToolbar(
            coroutineScope = firstScope,
            frame = null,
            isFullScreen = { false },
            slots = frameHelper.mainToolbarSlots,
          )
        }
        firstToolbar.init()
        awaitCondition { backgroundRunningCount.get() == 1 }

        firstButton = withContext(uiContext) {
          firstToolbar.components.filterIsInstance<JButton>().single()
        }
        assertThat(firstButton.text).isEqualTo("Clock #1")
        assertThat(nullSlotDisposedOnPureUi.get()).isTrue()
        assertThat(nullSlotScopeInactive.get()).isTrue()
      }
      finally {
        firstScope.coroutineContext.job.cancelAndJoin()
      }

      assertThat(disposedOnPureUiCount.get()).isEqualTo(1)

      val secondScope = childScope("SecondMainToolbar")
      try {
        val secondToolbar = withContext(uiContext) {
          MainToolbar(
            coroutineScope = secondScope,
            frame = null,
            isFullScreen = { false },
            slots = frameHelper.mainToolbarSlots,
          )
        }
        secondToolbar.init()
        awaitCondition { backgroundRunningCount.get() == 2 }

        val secondButton = withContext(uiContext) {
          secondToolbar.components.filterIsInstance<JButton>().single()
        }
        assertThat(secondButton.text).isEqualTo("Clock #2")
        assertThat(secondButton).isNotSameAs(firstButton)

        // Calling init() again on the same MainToolbar awaits the previous slotsJob and mounts a fresh slot cleanly.
        secondToolbar.init()
        awaitCondition { backgroundRunningCount.get() == 3 }
        assertThat(disposedOnPureUiCount.get()).isEqualTo(2)

        val reinitializedButton = withContext(uiContext) {
          secondToolbar.components.filterIsInstance<JButton>().single()
        }
        assertThat(reinitializedButton.text).isEqualTo("Clock #3")
        assertThat(reinitializedButton).isNotSameAs(secondButton)
      }
      finally {
        secondScope.coroutineContext.job.cancelAndJoin()
      }
      assertThat(disposedOnPureUiCount.get()).isEqualTo(3)
    }

  @Test
  fun `slot excludedActionIds dynamically hides and restores built-in toolbar actions`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val slotsFlow = MutableStateFlow<List<MainToolbarSlot>>(emptyList())
      val toolbarScope = childScope("MainToolbarExcludedActionsTest")
      val actionManager = ActionManager.getInstance()
      val actionId = "MainToolbarSlotsTest.ReplaceableAction"
      val testAction = object : DumbAwareAction("Replaceable") {
        override fun actionPerformed(e: AnActionEvent) = Unit
      }
      val rightActionGroup = actionManager.getAction("MainToolbarRight") as DefaultActionGroup
      actionManager.registerAction(actionId, testAction)
      rightActionGroup.add(testAction)

      try {
        val toolbar = withContext(uiContext) {
          MainToolbar(
            coroutineScope = toolbarScope,
            frame = null,
            isFullScreen = { false },
            slots = slotsFlow,
          )
        }
        toolbar.init()

        val rightToolbar = withContext(uiContext) {
          toolbar.components.filterIsInstance<ActionToolbarImpl>()[2]
        }

        awaitCondition {
          withContext(uiContext) { testAction in rightToolbar.actions }
        }

        // Mounting a slot with excludedActionIds hides the built-in action.
        slotsFlow.value = listOf(
          MainToolbarSlot(
            key = "app:run-replacement",
            group = HorizontalLayout.Group.RIGHT,
            excludedActionIds = setOf(actionId),
          ) { _, _ -> JButton("Custom Run") },
        )
        awaitCondition {
          withContext(uiContext) { testAction !in rightToolbar.actions }
        }
        withContext(uiContext) {
          assertThat(toolbar.components.filterIsInstance<JButton>().map { it.text }).containsExactly("Custom Run")
        }

        // Clearing excludedActionIds on the same slot key restores the built-in action while keeping the slot mounted.
        slotsFlow.value = listOf(
          MainToolbarSlot(
            key = "app:run-replacement",
            group = HorizontalLayout.Group.RIGHT,
            excludedActionIds = emptySet(),
          ) { _, _ -> JButton("Should Not Recreate") },
        )
        awaitCondition {
          withContext(uiContext) { testAction in rightToolbar.actions }
        }
        withContext(uiContext) {
          assertThat(toolbar.components.filterIsInstance<JButton>().map { it.text }).containsExactly("Custom Run")
        }

        // Re-applying excludedActionIds hides the built-in action again, and unmounting the slot restores it.
        slotsFlow.value = listOf(
          MainToolbarSlot(
            key = "app:run-replacement",
            group = HorizontalLayout.Group.RIGHT,
            excludedActionIds = setOf(actionId),
          ) { _, _ -> JButton("Should Not Recreate") },
        )
        awaitCondition {
          withContext(uiContext) { testAction !in rightToolbar.actions }
        }

        slotsFlow.value = emptyList()
        awaitCondition {
          withContext(uiContext) { testAction in rightToolbar.actions }
        }

        // A slot whose content returns null does not hide the built-in action.
        val nullSlotInvoked = AtomicBoolean()
        slotsFlow.value = listOf(
          MainToolbarSlot(
            key = "app:null-replacement",
            group = HorizontalLayout.Group.RIGHT,
            excludedActionIds = setOf(actionId),
          ) { _, _ ->
            nullSlotInvoked.set(true)
            null
          },
        )
        awaitCondition { nullSlotInvoked.get() }
        withContext(uiContext) {
          assertThat(rightToolbar.actionGroup.getChildren(null)).contains(testAction)
          assertThat(rightToolbar.actions).contains(testAction)
        }
      }
      finally {
        rightActionGroup.remove(testAction)
        actionManager.unregisterAction(actionId)
        toolbarScope.coroutineContext.job.cancelAndJoin()
      }
    }
}

private class TrackingSlotButton(text: String, private val fixedPreferredSize: Dimension) : JButton(text) {
  val removedCount = AtomicInteger()

  override fun getPreferredSize(): Dimension = Dimension(fixedPreferredSize)

  override fun removeNotify() {
    removedCount.incrementAndGet()
    super.removeNotify()
  }
}

private class CompressibleTestAction(
  private val preferredWidth: Int,
  private val minWidth: Int,
) : DumbAwareAction("Compressible"), CustomComponentAction {
  override fun actionPerformed(e: AnActionEvent) = Unit

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
    return object : JPanel() {
      override fun getPreferredSize(): Dimension = Dimension(preferredWidth, 24)
      override fun getMinimumSize(): Dimension = Dimension(minWidth, 24)
    }
  }
}

private suspend fun awaitCondition(predicate: suspend () -> Boolean) {
  while (!predicate()) {
    kotlinx.coroutines.yield()
  }
}
