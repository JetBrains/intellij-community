// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.messages.impl

import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.progress.Cancellation
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.util.messages.ListenerDescriptor
import com.intellij.util.messages.Topic
import com.intellij.util.messages.impl.MessageBusImpl.Companion.LOG
import com.intellij.util.messages.impl.MessageBusImpl.MessageHandlerHolder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiConsumer
import java.util.function.Predicate

/** The creation of the lazy listeners of one topic class that [thread] runs now. */
internal class LazyListenerCreation(@JvmField val thread: Thread) {
  @JvmField
  val done: CountDownLatch = CountDownLatch(1)

  @JvmField
  val isTimeoutReported: AtomicBoolean = AtomicBoolean()
}

/**
 * Creates the lazy listeners of [topic] and subscribes them to [bus].
 * The caller must not run in `ConcurrentHashMap.computeIfAbsent` of the subscriber cache: a listener constructor can use the bus.
 *
 * One thread creates the listeners of a topic class, and [creations] holds its [LazyListenerCreation] until the creation ends.
 * Another thread that meets the creation waits for it up to [MessageBusImpl.lazyListenerCreationTimeoutMillis].
 * The creating thread meets its own creation when a listener constructor publishes to the same topic, and does not wait.
 * At the end, the creation invalidates the subscribers that a publish cached without the new listeners.
 */
internal fun subscribeLazyListeners(
  topic: Topic<*>,
  topicClassToListenerDescriptor: MutableMap<String, MutableList<PluginListenerDescriptor>>,
  creations: ConcurrentMap<String, LazyListenerCreation>,
  bus: MessageBusImpl,
) {
  val topicClassName = topic.listenerClass.name
  while (true) {
    if (!topicClassToListenerDescriptor.containsKey(topicClassName)) {
      // the creation removes the descriptors before it ends, so check the creation in progress after the descriptors
      creations.get(topicClassName)?.let { awaitLazyListenerCreation(it, topicClassName) }
      return
    }

    val creation = LazyListenerCreation(Thread.currentThread())
    val existing = creations.putIfAbsent(topicClassName, creation)
    if (existing != null) {
      if (!awaitLazyListenerCreation(existing, topicClassName)) {
        return
      }
      // a plugin can add descriptors of the topic class while the creation runs
      continue
    }

    try {
      if (createLazyListeners(topic, topicClassName, topicClassToListenerDescriptor, bus)) {
        bus.notifyOnSubscription(topic)
      }
    }
    finally {
      creations.remove(topicClassName, creation)
      creation.done.countDown()
    }
    return
  }
}

/** Returns `false` when the creation can still be in progress. */
private fun awaitLazyListenerCreation(creation: LazyListenerCreation, topicClassName: String): Boolean {
  if (creation.thread === Thread.currentThread()) {
    return false
  }

  val timeoutMillis = MessageBusImpl.lazyListenerCreationTimeoutMillis
  val isDone = try {
    creation.done.await(timeoutMillis, TimeUnit.MILLISECONDS)
  }
  catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    false
  }
  if (isDone) {
    return true
  }

  if (!Thread.currentThread().isInterrupted && creation.isTimeoutReported.compareAndSet(false, true)) {
    val creatingThreadTrace = Throwable("The stack of ${creation.thread} that creates the lazy listeners")
    creatingThreadTrace.stackTrace = creation.thread.stackTrace
    LOG.error("The creation of the lazy listeners of $topicClassName did not end in $timeoutMillis ms, " +
              "the publish goes on without them", creatingThreadTrace)
  }
  return false
}

/** Returns `true` when it took the descriptors of the topic class. */
private fun createLazyListeners(
  topic: Topic<*>,
  topicClassName: String,
  topicClassToListenerDescriptor: MutableMap<String, MutableList<PluginListenerDescriptor>>,
  bus: MessageBusImpl,
): Boolean {
  Cancellation.withNonCancelableSection().use {
    // use a linked hash map for repeatable results
    val listenerDescriptors = topicClassToListenerDescriptor.remove(topicClassName) ?: return false
    val listenerMap = LinkedHashMap<PluginDescriptor, MutableList<Any>>()
    for (listenerDescriptor in listenerDescriptors) {
      try {
        listenerMap.computeIfAbsent(listenerDescriptor.pluginDescriptor) { mutableListOf() }
          .add(bus.owner.createListener(listenerDescriptor))
      }
      catch (_: ExtensionNotApplicableException) {
      }
      catch (e: ProcessCanceledException) {
        // ProgressManager have an asserting for this case
        throw e
      }
      catch (e: Throwable) {
        LOG.error("Cannot create listener", e)
      }
    }
    listenerMap.forEach(BiConsumer { key, listeners ->
      bus.subscribers.add(DescriptorBasedMessageBusConnection(key, topic, listeners))
    })
  }
  return true
}

internal fun unsubscribeLazyListeners(
  module: IdeaPluginDescriptor,
  listenerDescriptors: List<ListenerDescriptor>,
  topicClassToListenerDescriptor: MutableMap<String, MutableList<PluginListenerDescriptor>>,
  subscribers: ConcurrentLinkedQueue<MessageHandlerHolder>,
): Boolean {
  topicClassToListenerDescriptor.values.removeIf(Predicate { descriptors ->
    if (descriptors.removeIf { it.pluginDescriptor === module }) {
      return@Predicate descriptors.isEmpty()
    }
    false
  })
  if (listenerDescriptors.isEmpty() || subscribers.isEmpty()) {
    return false
  }

  val topicToDescriptors = HashMap<String, MutableSet<String>>()
  for (descriptor in listenerDescriptors) {
    topicToDescriptors.computeIfAbsent(descriptor.topicClassName) { HashSet() }.add(descriptor.listenerClassName)
  }

  var isChanged = false
  var newSubscribers: MutableList<DescriptorBasedMessageBusConnection?>? = null
  val connectionIterator = subscribers.iterator()
  while (connectionIterator.hasNext()) {
    val connection = connectionIterator.next() as? DescriptorBasedMessageBusConnection ?: continue
    if (module !== connection.module) {
      continue
    }

    val listenerClassNames = topicToDescriptors.get(connection.topic.listenerClass.name) ?: continue
    val newHandlers = computeNewHandlers(connection.handlers, listenerClassNames) ?: continue
    isChanged = true
    connectionIterator.remove()
    if (newHandlers.isNotEmpty()) {
      if (newSubscribers == null) {
        newSubscribers = mutableListOf()
      }
      newSubscribers.add(DescriptorBasedMessageBusConnection(module, connection.topic, newHandlers))
    }
  }

  // todo it means that order of subscribers is not preserved
  // it is a very minor requirement, but still, makes sense to comply it
  if (newSubscribers != null) {
    subscribers.addAll(newSubscribers)
  }
  return isChanged
}

private fun computeNewHandlers(handlers: List<Any>, excludeClassNames: Set<String?>): List<Any>? {
  var newHandlers: MutableList<Any>? = null
  var i = 0
  val size = handlers.size
  while (i < size) {
    val handler = handlers[i]
    if (excludeClassNames.contains(handler::class.java.name)) {
      if (newHandlers == null) {
        newHandlers = if (i == 0) mutableListOf() else handlers.subList(0, i).toMutableList()
      }
    }
    else {
      newHandlers?.add(handler)
    }
    i++
  }
  return newHandlers
}