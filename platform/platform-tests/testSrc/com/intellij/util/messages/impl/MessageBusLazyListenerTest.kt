// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.messages.impl

import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.util.messages.ListenerDescriptor
import com.intellij.util.messages.MessageBusConnection
import com.intellij.util.messages.MessageBusOwner
import com.intellij.util.messages.Topic
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Checks the lazy listeners whose constructor uses the bus that creates them: a subscription, a publish to the same topic,
 * and a subscription or a publish in another thread that the constructor waits for.
 * Also checks that a publish in another thread waits for the creation.
 */
class MessageBusLazyListenerTest {
  interface EventListener {
    fun event(id: String)
  }

  private val log: MutableList<String> = Collections.synchronizedList(ArrayList())
  private val executor = Executors.newCachedThreadPool()
  private val disposable = Disposer.newCheckedDisposable()

  @Volatile
  private var listenerFactory: () -> Any = { error("set the listener factory") }

  private val bus = MessageBusFactoryImpl.createRootBus(object : MessageBusOwner {
    override fun createListener(descriptor: PluginListenerDescriptor): Any = listenerFactory()

    override fun isDisposed(): Boolean = disposable.isDisposed
  })

  init {
    Disposer.register(disposable, bus)
  }

  @AfterEach
  fun tearDown() {
    executor.shutdownNow()
    Disposer.dispose(disposable)
  }

  @ParameterizedTest
  @EnumSource(value = Topic.BroadcastDirection::class, names = ["NONE", "TO_CHILDREN", "TO_DIRECT_CHILDREN", "TO_PARENT"])
  fun constructorSubscribesToTheSameTopic(direction: Topic.BroadcastDirection) {
    val topic = registerLazyListener(direction)
    listenerFactory = {
      bus.connect(disposable).subscribe(topic, logger("subscribed"))
      logger("lazy")
    }

    bus.syncPublisher(topic).event("first")
    bus.syncPublisher(topic).event("second")

    assertThat(log).containsExactlyInAnyOrder("lazy:first", "subscribed:first", "lazy:second", "subscribed:second")
  }

  @ParameterizedTest
  @EnumSource(value = Topic.BroadcastDirection::class, names = ["NONE", "TO_CHILDREN", "TO_DIRECT_CHILDREN", "TO_PARENT"])
  fun constructorPublishesToTheSameTopic(direction: Topic.BroadcastDirection) {
    val topic = registerLazyListener(direction)
    listenerFactory = {
      bus.syncPublisher(topic).event("nested")
      logger("lazy")
    }

    bus.syncPublisher(topic).event("first")
    bus.syncPublisher(topic).event("second")

    assertThat(log).containsExactly("lazy:first", "lazy:second")
  }

  @ParameterizedTest
  @EnumSource(value = Topic.BroadcastDirection::class, names = ["NONE", "TO_CHILDREN", "TO_DIRECT_CHILDREN", "TO_PARENT"])
  fun constructorWaitsForASubscriptionInAnotherThread(direction: Topic.BroadcastDirection) {
    val topic = registerLazyListener(direction)
    listenerFactory = {
      executor.submit { bus.connect(disposable).subscribe(topic, logger("subscribed")) }.get(10, TimeUnit.SECONDS)
      logger("lazy")
    }

    executor.submit { bus.syncPublisher(topic).event("first") }.get(30, TimeUnit.SECONDS)
    bus.syncPublisher(topic).event("second")

    assertThat(log).containsExactlyInAnyOrder("lazy:first", "subscribed:first", "lazy:second", "subscribed:second")
  }

  @ParameterizedTest
  @EnumSource(value = Topic.BroadcastDirection::class, names = ["NONE", "TO_CHILDREN", "TO_DIRECT_CHILDREN", "TO_PARENT"])
  fun constructorWaitsForAPublishInAnotherThread(direction: Topic.BroadcastDirection) {
    val topic = registerLazyListener(direction)
    listenerFactory = {
      executor.submit { bus.syncPublisher(topic).event("worker") }.get(10, TimeUnit.SECONDS)
      logger("lazy")
    }

    val error = withShortCreationTimeout {
      bus.syncPublisher(topic).event("first")
    }
    bus.syncPublisher(topic).event("second")

    assertThat(error).hasMessageContaining("that creates the lazy listeners")
    assertThat(log).containsExactly("lazy:first", "lazy:second")
  }

  @Test
  fun constructorOfAChildBusListenerWaitsForAPublishToTheChildInAnotherThread() {
    val topic = Topic(EventListener::class.java, Topic.BroadcastDirection.TO_CHILDREN)
    val child = createChildBus()
    child.setLazyListeners(lazyListenerMap())
    listenerFactory = {
      executor.submit { child.syncPublisher(topic).event("worker") }.get(10, TimeUnit.SECONDS)
      logger("lazy")
    }

    val error = withShortCreationTimeout {
      bus.syncPublisher(topic).event("first")
    }
    child.syncPublisher(topic).event("second")

    assertThat(error).hasMessageContaining("that creates the lazy listeners")
    assertThat(log).containsExactly("lazy:first", "lazy:second")
  }

  /** The topic of `DynamicPluginListener` has this kind. */
  @Test
  fun constructorSubscribesToTheSameImmediateDeliveryTopic() {
    val topic = registerLazyListener(Topic.BroadcastDirection.TO_DIRECT_CHILDREN, immediateDelivery = true)
    listenerFactory = {
      bus.connect(disposable).subscribe(topic, logger("subscribed"))
      logger("lazy")
    }

    bus.syncPublisher(topic).event("first")
    bus.syncPublisher(topic).event("second")

    assertThat(log).containsExactlyInAnyOrder("lazy:first", "subscribed:first", "lazy:second", "subscribed:second")
  }

  @Test
  fun constructorOfAParentBusListenerSubscribesOnAPublishFromAChild() {
    val topic = registerLazyListener(Topic.BroadcastDirection.TO_PARENT)
    val child = createChildBus()
    listenerFactory = {
      bus.connect(disposable).subscribe(topic, logger("subscribed"))
      logger("lazy")
    }

    child.syncPublisher(topic).event("first")
    child.syncPublisher(topic).event("second")

    assertThat(log).containsExactlyInAnyOrder("lazy:first", "subscribed:first", "lazy:second", "subscribed:second")
  }

  @Test
  fun constructorOfAParentBusListenerPublishesFromAChild() {
    val topic = registerLazyListener(Topic.BroadcastDirection.TO_PARENT)
    val child = createChildBus()
    listenerFactory = {
      child.syncPublisher(topic).event("nested")
      logger("lazy")
    }

    child.syncPublisher(topic).event("first")
    child.syncPublisher(topic).event("second")

    assertThat(log).containsExactly("lazy:first", "lazy:second")
  }

  @Test
  fun immediateDeliverySkipsAHandlerThatAnEarlierHandlerDisconnectsOnTheFirstPublish() {
    val topic = registerLazyListener(Topic.BroadcastDirection.NONE, immediateDelivery = true)
    listenerFactory = { logger("lazy") }
    lateinit var disconnected: MessageBusConnection
    bus.connect(disposable).subscribe(topic, object : EventListener {
      override fun event(id: String) {
        log.add("first:$id")
        disconnected.disconnect()
      }
    })
    disconnected = bus.connect(disposable)
    disconnected.subscribe(topic, logger("disconnected"))

    bus.syncPublisher(topic).event("event")

    assertThat(log).containsExactly("first:event", "lazy:event")
  }

  @Test
  fun concurrentPublishWaitsForTheLazyListener() {
    val topic = registerLazyListener(Topic.BroadcastDirection.NONE)
    val constructorMayEnd = CountDownLatch(1)
    val constructorStarted = CountDownLatch(1)
    listenerFactory = {
      constructorStarted.countDown()
      assertThat(constructorMayEnd.await(30, TimeUnit.SECONDS)).isTrue()
      logger("lazy")
    }

    val creatingPublish = executor.submit { bus.syncPublisher(topic).event("creating") }
    assertThat(constructorStarted.await(30, TimeUnit.SECONDS)).isTrue()
    val concurrentThread = CompletableFuture<Thread>()
    val concurrentPublish = executor.submit {
      concurrentThread.complete(Thread.currentThread())
      bus.syncPublisher(topic).event("concurrent")
    }
    awaitTimedWaiting(concurrentThread.get(30, TimeUnit.SECONDS))
    constructorMayEnd.countDown()
    creatingPublish.get(30, TimeUnit.SECONDS)
    concurrentPublish.get(30, TimeUnit.SECONDS)
    bus.syncPublisher(topic).event("after")

    assertThat(log).containsExactlyInAnyOrder("lazy:creating", "lazy:concurrent", "lazy:after")
  }

  @Test
  fun immediateDeliveryAfterTheCreationTimeoutSkipsAHandlerThatAnEarlierHandlerDisconnects() {
    val topic = registerLazyListener(Topic.BroadcastDirection.NONE, immediateDelivery = true)
    val constructorMayEnd = CountDownLatch(1)
    val constructorStarted = CountDownLatch(1)
    listenerFactory = {
      constructorStarted.countDown()
      assertThat(constructorMayEnd.await(30, TimeUnit.SECONDS)).isTrue()
      logger("lazy")
    }
    lateinit var disconnected: MessageBusConnection
    bus.connect(disposable).subscribe(topic, object : EventListener {
      override fun event(id: String) {
        log.add("first:$id")
        if (id == "concurrent") {
          disconnected.disconnect()
        }
      }
    })
    disconnected = bus.connect(disposable)
    disconnected.subscribe(topic, logger("disconnected"))

    val creatingPublish = executor.submit { bus.syncPublisher(topic).event("creating") }
    assertThat(constructorStarted.await(30, TimeUnit.SECONDS)).isTrue()
    val error = withShortCreationTimeout {
      executor.submit { bus.syncPublisher(topic).event("concurrent") }.get(30, TimeUnit.SECONDS)
    }
    constructorMayEnd.countDown()
    creatingPublish.get(30, TimeUnit.SECONDS)

    assertThat(error).hasMessageContaining("that creates the lazy listeners")
    assertThat(log).containsExactly("first:concurrent", "first:creating", "lazy:creating")
  }

  @Test
  fun waitsForAStuckCreationEndAtOneDeadlineWhenAnInvalidationOverlapsAWait() {
    val topic = registerLazyListener(Topic.BroadcastDirection.NONE, immediateDelivery = true)
    val constructorMayEnd = CountDownLatch(1)
    val constructorStarted = CountDownLatch(1)
    listenerFactory = {
      constructorStarted.countDown()
      assertThat(constructorMayEnd.await(30, TimeUnit.SECONDS)).isTrue()
      logger("lazy")
    }
    bus.connect(disposable).subscribe(topic, logger("first"))

    val creatingPublish = executor.submit { bus.syncPublisher(topic).event("creating") }
    assertThat(constructorStarted.await(30, TimeUnit.SECONDS)).isTrue()
    // a second wait or a second error fails the task
    val error = withShortCreationTimeout {
      val concurrentThread = CompletableFuture<Thread>()
      val concurrentPublish = executor.submit {
        concurrentThread.complete(Thread.currentThread())
        bus.syncPublisher(topic).event("concurrent")
      }
      awaitTimedWaiting(concurrentThread.get(30, TimeUnit.SECONDS))
      // the subscription invalidates the cached subscribers, so the computation of the concurrent publish runs again
      bus.connect(disposable).subscribe(topic, logger("subscribed"))
      concurrentPublish.get(30, TimeUnit.SECONDS)
      bus.syncPublisher(topic).event("late")
    }
    constructorMayEnd.countDown()
    creatingPublish.get(30, TimeUnit.SECONDS)
    bus.syncPublisher(topic).event("after")

    assertThat(error).hasMessageContaining("that creates the lazy listeners")
    assertThat(log).containsExactlyInAnyOrder(
      "first:concurrent", "subscribed:concurrent",
      "first:late", "subscribed:late",
      "first:creating", "subscribed:creating", "lazy:creating",
      "first:after", "subscribed:after", "lazy:after",
    )
  }

  @Test
  fun immediateDeliveryOfANestedPublishSkipsAHandlerThatAnEarlierHandlerDisconnects() {
    val topic = registerLazyListener(Topic.BroadcastDirection.NONE, immediateDelivery = true)
    listenerFactory = {
      bus.syncPublisher(topic).event("nested")
      logger("lazy")
    }
    lateinit var disconnected: MessageBusConnection
    bus.connect(disposable).subscribe(topic, object : EventListener {
      override fun event(id: String) {
        log.add("first:$id")
        if (id == "nested") {
          disconnected.disconnect()
        }
      }
    })
    disconnected = bus.connect(disposable)
    disconnected.subscribe(topic, logger("disconnected"))

    bus.syncPublisher(topic).event("creating")

    assertThat(log).containsExactly("first:nested", "first:creating", "lazy:creating")
  }

  /** Runs [task] with a short wait for a lazy listener creation, and returns the one error that the wait logs. */
  private fun withShortCreationTimeout(task: () -> Unit): Throwable {
    val savedTimeout = MessageBusImpl.lazyListenerCreationTimeoutMillis
    MessageBusImpl.lazyListenerCreationTimeoutMillis = 500
    try {
      return LoggedErrorProcessor.executeAndReturnLoggedError(task)
    }
    finally {
      MessageBusImpl.lazyListenerCreationTimeoutMillis = savedTimeout
    }
  }

  private fun awaitTimedWaiting(thread: Thread) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (thread.state != Thread.State.TIMED_WAITING) {
      assertThat(System.nanoTime()).describedAs("the state of $thread").isLessThan(deadline)
      Thread.onSpinWait()
    }
  }

  private fun registerLazyListener(direction: Topic.BroadcastDirection, immediateDelivery: Boolean = false): Topic<EventListener> {
    bus.setLazyListeners(lazyListenerMap())
    return Topic(EventListener::class.java, direction, immediateDelivery)
  }

  private fun createChildBus(): MessageBusImpl {
    val child = MessageBusFactoryImpl().createMessageBus(object : MessageBusOwner {
      override fun createListener(descriptor: PluginListenerDescriptor): Any = listenerFactory()

      override fun isDisposed(): Boolean = disposable.isDisposed
    }, bus) as MessageBusImpl
    Disposer.register(disposable, child)
    return child
  }

  private fun lazyListenerMap(): ConcurrentHashMap<String, MutableList<PluginListenerDescriptor>> {
    val descriptor = PluginListenerDescriptor(
      descriptor = ListenerDescriptor(
        os = null,
        listenerClassName = "LazyListener",
        topicClassName = EventListener::class.java.name,
        activeInTestMode = true,
        activeInHeadlessMode = true,
      ),
      pluginDescriptor = DefaultPluginDescriptor("lazy.listener.test"),
    )
    val map = ConcurrentHashMap<String, MutableList<PluginListenerDescriptor>>()
    map.put(EventListener::class.java.name, mutableListOf(descriptor))
    return map
  }

  private fun logger(name: String): EventListener = object : EventListener {
    override fun event(id: String) {
      log.add("$name:$id")
    }
  }
}
