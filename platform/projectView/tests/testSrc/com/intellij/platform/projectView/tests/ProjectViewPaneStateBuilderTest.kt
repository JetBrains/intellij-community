// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(ExperimentalAtomicApi::class)

package com.intellij.platform.projectView.tests

import com.intellij.platform.projectView.pane.BackendProjectViewNodeModel
import com.intellij.platform.projectView.pane.ProjectViewActivateStateEvent
import com.intellij.platform.projectView.pane.ProjectViewChildrenLoaded
import com.intellij.platform.projectView.pane.ProjectViewClearStateEvent
import com.intellij.platform.projectView.pane.ProjectViewNodeAdded
import com.intellij.platform.projectView.pane.ProjectViewNodeUserObject
import com.intellij.platform.projectView.pane.ProjectViewPaneStateBuilderImpl
import com.intellij.platform.projectView.pane.ProjectViewPaneStateEvent
import com.intellij.platform.projectView.pane.SUPER_ROOT_ID
import com.intellij.platform.projectView.pane.buildProjectViewNodeModel
import com.intellij.platform.projectView.pane.projectViewPaneId
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

internal class ProjectViewPaneStateBuilderTest {
  @Test
  fun `nodes are removed recursively`() = runTest { fixture ->
    val rootId = fixture.loadChild(SUPER_ROOT_ID, "root")
    val childId = fixture.loadChild(rootId, "child1")
    val grandchildId = fixture.loadChild(childId, "grandchild1")
    fixture.sut.removeNodeChild(rootId, 0)
    assertThat(fixture.state.getNodeById(grandchildId)).isNull()
  }

  @Test
  fun `the children of an added node are not loaded`() = runTest { fixture ->
    val rootId = fixture.loadChild(SUPER_ROOT_ID, "root")
    fixture.loadChild(rootId, "child1")
    val addedId = fixture.addNode(rootId, "child2")
    val added = fixture.state.getNodeById(addedId)
    assertThat(added).isNotNull()
    assertThat(fixture.suspendingState.getChildren(added)).isNull()
  }

  @Test
  fun `the state flow sends the activation only when the state becomes active`() = runTest { fixture ->
    val rootId = fixture.loadChild(SUPER_ROOT_ID, "root") // an update before the subscription, so that the flow starts at once
    val events = Channel<ProjectViewPaneStateEvent>(Channel.UNLIMITED)
    coroutineScope {
      val collector = launch {
        fixture.sut.getStateFlow().collect { events.send(it) }
      }
      assertThat(events.receive()).isInstanceOf(ProjectViewChildrenLoaded::class.java) // the snapshot

      fixture.loadChild(rootId, "child1")
      fixture.addNode(rootId, "child2")
      fixture.sut.clear()
      fixture.loadChild(SUPER_ROOT_ID, "root again")

      val received: List<Class<out ProjectViewPaneStateEvent>> = List(5) { events.receive().javaClass }
      assertThat(received).containsExactly(
        ProjectViewChildrenLoaded::class.java,
        ProjectViewNodeAdded::class.java,
        ProjectViewClearStateEvent::class.java,
        ProjectViewActivateStateEvent::class.java,
        ProjectViewChildrenLoaded::class.java,
      )
      collector.cancel()
    }
  }

  private fun runTest(test: suspend (TestFixture) -> Unit) = timeoutRunBlocking {
    val fixture = TestFixture()
    test(fixture)
  }

  private class TestFixture {
    val sut = ProjectViewPaneStateBuilderImpl(projectViewPaneId("TestPane"))
    val state = sut.asBackendStateAccessor<ProjectViewTestUserObject>()
    val suspendingState = sut.asSuspendingBackendStateAccessor<ProjectViewTestUserObject>()
    val id = AtomicLong(0L)

    /** Makes a new node with [text] the only child of [parentId], as the pane does when it loads the children. */
    suspend fun loadChild(parentId: Long, text: String): Long {
      val model = createModel(text)
      sut.setNodeChildren(parentId, listOf(model))
      return model.id
    }

    /** Adds a new node with [text] to the loaded children of [parentId], as the pane does for a new child. */
    suspend fun addNode(parentId: Long, text: String): Long {
      val model = createModel(text)
      sut.addNode(parentId, 0, model)
      return model.id
    }

    private fun createModel(text: String): BackendProjectViewNodeModel<ProjectViewTestUserObject> {
      return buildProjectViewNodeModel(id.incrementAndFetch(), ProjectViewTestUserObject(text)) { builder ->
        builder.buildPresentation { presentationBuilder ->
          presentationBuilder.setMainText(text)
        }
      }
    }
  }
}

private data class ProjectViewTestUserObject(val value: String) : ProjectViewNodeUserObject {
  override val name: String
    get() = value
}
