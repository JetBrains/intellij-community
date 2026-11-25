// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.async

import app.cash.turbine.test
import com.intellij.collaboration.async.ComputedListChange.Insert
import com.intellij.collaboration.async.ComputedListChange.Remove
import com.intellij.collaboration.util.HashingUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.util.containers.HashingStrategy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CoroutineUtilTest {
  @Test
  fun `flatMapLatestEach emits an empty list for empty inputs`() = runTest {
    val input = flowOf(emptyList<Int>())
    val output = input.flatMapLatestEach { flowOf(it + 1 /* this one is 'latest' */) }.toList()

    assertThat(output)
      .containsExactly(arrayOf())
  }

  @Test
  fun `flatMapLatestEach correctly handles single item`() = runTest {
    val input = flowOf(listOf(1))
    val output = input.flatMapLatestEach { flowOf(it + 1) }.toList()

    assertThat(output)
      .containsExactly(arrayOf(2))
  }

  @Test
  fun `flatMapLatestEach correctly handles many items`() = runTest {
    val input = flowOf(listOf(), listOf(1), listOf(1, 3)).onEach { delay(100.milliseconds) }
    val output = input.flatMapLatestEach { flowOf(it + 1) }.toList()

    assertThat(output)
      .containsExactly(arrayOf(), arrayOf(2), arrayOf(2, 4))
  }

  @Test
  fun `Collecting batches works`() = runTest {
    val collectedList = flowOf(listOf(1, 2), listOf(3), listOf(4, 5))
      .collectBatches()
      .last()

    assertEquals(listOf(1, 2, 3, 4, 5), collectedList)
  }

  private sealed interface Action<T> {
    data class Emit<T>(val value: T) : Action<T>
  }

  private val testException = Exception()

  /**
   * Tries to make sure the actions given to this function are executed in-order,
   * even though they might be executed asynchronously.
   */
  private suspend fun <T, R> executeFlowInstructionsAndCollectAsListIn(
    cs: CoroutineScope,
    actions: List<Action<T>>,
    transformer: Flow<T>.() -> Flow<R>,
  ): List<R> {
    val mutActions = actions.toMutableList()
    val results = mutableListOf<R>()

    val job = cs.launch {
      flow {
        var prevSize = mutActions.size + 1
        while (mutActions.isNotEmpty()) {
          while ((mutActions.isNotEmpty() && mutActions.first() !is Action.Emit) || mutActions.size == prevSize) {
            delay(200.milliseconds)
          }

          if (mutActions.isEmpty()) {
            currentCoroutineContext().cancel()
            this@launch.ensureActive()
            return@flow
          }

          emit((mutActions.first() as Action.Emit).value)
          prevSize = mutActions.size
        }
      }.transformer()
        .collect {
          results.add(it)
          mutActions.removeFirstOrNull()
        }
    }

    while (mutActions.isNotEmpty()) {
      delay(200.milliseconds)
    }
    job.cancel()

    return results.toList()
  }

  @Test
  fun `Transforming consecutive successes works`() = runTest {
    val actions = listOf(
      Action.Emit(Result.success(listOf(1))),
      Action.Emit(Result.success(listOf(2))),
      Action.Emit(Result.failure(testException)),
      Action.Emit(Result.success(listOf(3))),
    )

    val results = executeFlowInstructionsAndCollectAsListIn(this, actions) {
      transformConsecutiveSuccesses { collectBatches() }
    }

    assertContentEquals(listOf(
      Result.success(listOf(1)),
      Result.success(listOf(1, 2)),
      Result.failure(testException),
      Result.success(listOf(3)),
    ), results.toList())
  }

  @Test
  fun `Transforming consecutive successes without interrupting works`() = runTest {
    val actions = listOf(
      Action.Emit(Result.success(listOf(1))),
      Action.Emit(Result.success(listOf(2))),
      Action.Emit(Result.failure(testException)),
      Action.Emit(Result.success(listOf(3))),
    )

    val results = executeFlowInstructionsAndCollectAsListIn(this, actions) {
      transformConsecutiveSuccesses(false) { collectBatches() }
    }

    assertContentEquals(listOf(
      Result.success(listOf(1)),
      Result.success(listOf(1, 2)),
      Result.failure(testException),
      Result.success(listOf(1, 2, 3)),
    ), results.toList())
  }

  @Test
  fun `Transforming consecutive successes resets after every failure`() = runTest {
    val actions = listOf(
      Action.Emit(Result.success(listOf(1))),
      Action.Emit(Result.failure(testException)),
      Action.Emit(Result.success(listOf(2))),
      Action.Emit(Result.failure(testException)),
      Action.Emit(Result.success(listOf(3))),
      Action.Emit(Result.success(listOf(4))),
      Action.Emit(Result.failure(testException)),
      Action.Emit(Result.success(listOf(5))),
    )

    val results = executeFlowInstructionsAndCollectAsListIn(this, actions) {
      transformConsecutiveSuccesses { collectBatches() }
    }

    assertContentEquals(listOf(
      Result.success(listOf(1)),
      Result.failure(testException),
      Result.success(listOf(2)),
      Result.failure(testException),
      Result.success(listOf(3)),
      Result.success(listOf(3, 4)),
      Result.failure(testException),
      Result.success(listOf(5)),
    ), results.toList())
  }

  @Test
  fun `mapStatefulToStateful preserves order`() = runTest {
    val inputFlow = MutableStateFlow(listOf<Int>())
    val outputFlow = inputFlow.mapStatefulToStateful(mapper = { it })

    outputFlow.test {
      assertThat(awaitItem()).isEmpty()

      // initial add
      inputFlow.value = listOf(1, 2, 3)
      assertThat(awaitItem()).isEqualTo(listOf(1, 2, 3))

      // simple add
      inputFlow.value = listOf(1, 2, 3, 4)
      assertThat(awaitItem()).isEqualTo(listOf(1, 2, 3, 4))

      // simple remove
      inputFlow.value = listOf(1, 3, 4)
      assertThat(awaitItem()).isEqualTo(listOf(1, 3, 4))

      // simple remove + add
      inputFlow.value = listOf(1, 2, 3)
      assertThat(awaitItem()).isEqualTo(listOf(1, 2, 3))
    }
  }

  @Test
  fun `mapDataToModel updates existing values`() = runTest {
    val inputFlow = MutableStateFlow(listOf<UpdatableValue<String>>())
    val outputFlow = inputFlow.mapDataToModel(
      sourceIdentifier = { it.key },
      mapper = { this to it },
      update = { this.second.value = it.value }
    )

    val v1 = UpdatableValue(1, "a")
    val v2 = UpdatableValue(1, "b") // different references

    outputFlow.test {
      assertThat(awaitItem()).isEmpty()

      // initial add
      inputFlow.value = listOf(v1)

      val emittedItem1 = awaitItem().firstOrNull()
      assertThat(emittedItem1?.second).isEqualTo(v1)

      // simple change
      inputFlow.value = listOf(v2)

      val emittedItem2 = awaitItem().firstOrNull()
      assertThat(emittedItem2?.second).isEqualTo(v2)          // The right value is emitted according to equality
      assertThat(v1.value).isEqualTo(v2.value).isEqualTo("b") // The initial value was updated, rather than the v2 was emitted
      assertThat(emittedItem2).isSameAs(emittedItem1)         // Sanity-check: it's the same exact reference right?
      assertThat(emittedItem1?.first).isEqualTo(emittedItem2?.first) // The scope was not re-created
    }
  }

  @Test
  fun `MappingScopedItemsContainer byIdentity cancels replaced item scopes`() = runTest {
    val container = MappingScopedItemsContainer.byIdentity<KeyItem, ScopedItem<KeyItem>>(backgroundScope) {
      ScopedItem(this, it)
    }
    val first = KeyItem(1)
    val second = KeyItem(2)

    val identityHashingStrategy = HashingStrategy.identity<KeyItem>()
    // make sure that the test items are NOT equal, and if we use identity hashing strategy, they also are NOT equal
    assertThat(first).isNotEqualTo(second)
    assertThat(identityHashingStrategy.equals(first, second)).isFalse()

    container.update(listOf(first))
    val firstMapped = container.mappedState.value.single()

    assertThat(firstMapped.item).isEqualTo(first)
    assertThat(firstMapped.scope.isActive).isTrue()

    container.update(listOf(second))
    val secondMapped = container.mappedState.value.single()

    assertThat(secondMapped).isNotSameAs(firstMapped)

    assertThat(secondMapped.item).isSameAs(second)
    assertThat(secondMapped.item).isNotSameAs(first)
    assertThat(secondMapped.scope).isNotSameAs(firstMapped.scope)
    assertThat(secondMapped.scope.isActive).isTrue()
    assertThat(firstMapped.scope.isActive).isFalse()
  }

  @Test
  fun `MappingScopedItemsContainer byIdentity cancels replaced canonically equal item scopes`() = runTest {
    val container = MappingScopedItemsContainer.byIdentity<KeyItem, ScopedItem<KeyItem>>(backgroundScope) {
      ScopedItem(this, it)
    }
    val first = KeyItem(1)
    val second = KeyItem(1)

    val identityHashingStrategy = HashingStrategy.identity<KeyItem>()
    // make sure that the test items are equal, but if we use identity hashing strategy, they are NOT equal
    assertThat(first).isEqualTo(second)
    assertThat(identityHashingStrategy.equals(first, second)).isFalse()

    container.update(listOf(first))
    val firstMapped = container.mappedState.value.single()

    assertThat(firstMapped.item).isEqualTo(first)
    assertThat(firstMapped.scope.isActive).isTrue()

    container.update(listOf(second))
    val secondMapped = container.mappedState.value.single()

    assertThat(secondMapped).isNotSameAs(firstMapped)

    assertThat(secondMapped.item).isSameAs(second)
    assertThat(secondMapped.item).isNotSameAs(first)
    assertThat(secondMapped.scope).isNotSameAs(firstMapped.scope)
    assertThat(secondMapped.scope.isActive).isTrue()
    assertThat(firstMapped.scope.isActive).isFalse()
  }

  @Test
  fun `MappingScopedItemsContainer byEquality (canonical) keeps reused scopes active`() = runTest {
    val container = MappingScopedItemsContainer.byEquality<KeyItem, ScopedItem<KeyItem>>(backgroundScope) {
      ScopedItem(this, it)
    }
    val first = KeyItem(1)
    val second = KeyItem(1)

    val identityHashingStrategy = HashingStrategy.canonical<KeyItem>()
    // make sure that the test items are equal, and if we use identity hashing strategy, they are also equal
    assertThat(first).isEqualTo(second)
    assertThat(identityHashingStrategy.equals(first, second)).isTrue()

    container.update(listOf(first))
    val firstMapped = container.mappedState.value.single()

    assertThat(firstMapped.item).isEqualTo(first)
    assertThat(firstMapped.scope.isActive).isTrue()

    container.update(listOf(second))
    val secondMapped = container.mappedState.value.single()

    assertThat(secondMapped).isSameAs(firstMapped)

    assertThat(secondMapped.item).isNotSameAs(second)
    assertThat(secondMapped.item).isSameAs(first)
    assertThat(secondMapped.scope).isSameAs(firstMapped.scope)
    assertThat(secondMapped.scope.isActive).isTrue()
    assertThat(firstMapped.scope.isActive).isTrue()
  }

  @Test
  fun `MappingScopedItemsContainer custom hashing keeps reused scopes active`() = runTest {
    val keyMappingHashingStrategy = HashingUtil.mappingStrategy(KeyValueItem::key)
    val container = MappingScopedItemsContainer(
      cs = backgroundScope,
      hashingStrategy = keyMappingHashingStrategy,
      mapper = { ScopedItem(this, it) },
      update = {},
    )
    val first = KeyValueItem(1, "a")
    val second = KeyValueItem(1, "b")

    // make sure that the test items are NOT equal, but if we use a custom hashing strategy, they are equal
    assertThat(first).isNotEqualTo(second)
    assertThat(keyMappingHashingStrategy.equals(first, second)).isTrue()

    container.update(listOf(first))
    val firstMapped = container.mappedState.value.single()

    container.update(listOf(second))
    val secondMapped = container.mappedState.value.single()

    assertThat(secondMapped.item).isNotSameAs(second)
    assertThat(secondMapped.item).isSameAs(first)
    assertThat(secondMapped.scope).isSameAs(firstMapped.scope)
    assertThat(secondMapped.scope.isActive).isTrue()
    assertThat(firstMapped.scope.isActive).isTrue()
  }

  @Test
  fun `MappingScopedItemsContainer update function is applied to the value and its scope stays the same`() = runTest {
    val keyMappingHashingStrategy = HashingUtil.mappingStrategy(KeyValueItem::key)
    val container = MappingScopedItemsContainer(
      cs = backgroundScope,
      hashingStrategy = keyMappingHashingStrategy,
      mapper = { ScopedItem(this, it) },
      update = { item = it },
    )
    // items are equal by the custom hashing strategy
    val first = KeyValueItem(1, "a")
    val second = KeyValueItem(1, "b")
    assertThat(keyMappingHashingStrategy.equals(first, second)).isTrue()

    container.update(listOf(first))
    val firstMapped = container.mappedState.value.single()

    container.update(listOf(second))
    val secondMapped = container.mappedState.value.single()

    assertThat(secondMapped.item).isNotSameAs(first)
    assertThat(secondMapped.item).isSameAs(second)
    assertThat(secondMapped.scope).isSameAs(firstMapped.scope)
    assertThat(secondMapped.scope.isActive).isTrue()
    assertThat(firstMapped.scope.isActive).isTrue()
  }

  @Test
  fun `mapStatefulToStateful cancels deleted scopes`() = runTest {
    val inputFlow = MutableStateFlow(listOf<Int>())
    val outputFlow = inputFlow.mapStatefulToStateful(mapper = { this to it })

    outputFlow.test {
      assertThat(awaitItem()).isEmpty()

      // initial add
      inputFlow.value = listOf(1)

      val emittedItem1 = awaitItem().firstOrNull()
      assertThat(emittedItem1?.second).isEqualTo(1)

      // simple remove
      inputFlow.value = listOf()
      assertThat(awaitItem()).isEmpty()

      assertThat(emittedItem1?.first?.isActive).isFalse()
    }
  }

  @Test
  fun `mapStatefulToStateful does not give two items the same scope`() = runTest {
    val inputFlow = MutableStateFlow(listOf<Int>())
    val outputFlow = inputFlow.mapStatefulToStateful(mapper = { this to it })

    outputFlow.test {
      assertThat(awaitItem()).isEmpty()

      // initial add
      inputFlow.value = listOf(1, 2)

      val emitted1 = awaitItem()
      assertThat(emitted1.map { it.second }).isEqualTo(listOf(1, 2))
      assertThat(emitted1[0].first).isNotSameAs(emitted1[1].first)
    }
  }

  @Test
  fun `mapDataToModel distinguishes between reordered items`() = runTest {
    val inputFlow = MutableStateFlow(listOf(2, 1))
    val outputFlow = inputFlow.mapStatefulToStateful(mapper = { it })

    outputFlow.test {
      assertThat(awaitItem()).isEqualTo(listOf(2, 1))
      inputFlow.value = listOf(1, 2)
      assertThat(awaitItem()).isEqualTo(listOf(1, 2))
    }
  }

  @Test
  fun `MappingScopedItemsContainer addIfAbsent works properly`() = runTest {
    val container = MappingScopedItemsContainer.byEquality<Int, Int>(backgroundScope, mapper = { it })
    container.addIfAbsent(1)
    assertThat(container.mappedState.value[0]).isEqualTo(1)
    container.addIfAbsent(1)
    assertThat(container.mappedState.value.size).isEqualTo(1)
    container.addIfAbsent(2)
    assertThat(container.mappedState.value.size).isEqualTo(2)
  }

  data class UpdatableValue<T>(
    val key: Int,
    var value: T,
  )

  data class KeyItem(val key: Int)

  data class KeyValueItem(
    val key: Int,
    val value: String,
  )

  data class ScopedItem<T>(
    val scope: CoroutineScope,
    var item: T,
  )

  @Test
  fun `changesFlow sends an initial value`() = runTest {
    val underlying = MutableStateFlow(listOf(1, 2, 3))

    underlying.changesFlow().test(timeout = 1.seconds) {
      assertThat(awaitItem()).isEqualTo(listOf(Insert(0, listOf(1, 2, 3))))

      expectNoEvents()
    }
  }

  @Test
  fun `changesFlow sends the initial value before the collector suspends`() = timeoutRunBlocking {
    val underlying = MutableStateFlow(listOf(1, 2, 3))

    var firstChanges: List<ComputedListChange<Int>>? = null
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      underlying.changesFlow().collect {
        if (firstChanges == null) firstChanges = it
      }
    }
    assertThat(firstChanges).isEqualTo(listOf(Insert(0, listOf(1, 2, 3))))
    job.cancel()
  }

  @Test
  fun `changesFlow sends an add-update`() = runTest {
    val underlying = MutableStateFlow(listOf(1, 2, 3))

    underlying.changesFlow().test(timeout = 1.seconds) {
      awaitItem() // initial

      underlying.value = listOf(1, 2, 3, 4)
      assertThat(awaitItem()).isEqualTo(listOf(Insert(3, listOf(4))))

      expectNoEvents()
    }
  }

  @Test
  fun `changesFlow sends a remove-update`() = runTest {
    val underlying = MutableStateFlow(listOf(1, 2, 3))

    underlying.changesFlow().test(timeout = 1.seconds) {
      awaitItem() // initial

      underlying.value = listOf(1, 3)
      assertThat(awaitItem()).isEqualTo(listOf(Remove(1, 1)))

      expectNoEvents()
    }
  }

  @Test
  fun `changesFlow sends a list of reproducible changes`() = runTest {
    val l1 = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
    val l2 = listOf(1, 3, 2, 7, 20, 10, 2, 5, 7, 3)

    val underlying = MutableStateFlow(l1)

    underlying.changesFlow().test(timeout = 1.seconds) {
      awaitItem() // initial

      underlying.value = l2
      val updates = awaitItem()
      assertThat(applyUpdates(l1, updates)).isEqualTo(l2)

      expectNoEvents()
    }
  }

  @Test
  fun `changesFlow fuzzy test`() = runTest {
    // Deterministic random. With this seed, no list repeats in a block, so each awaited update gives a non-empty change.
    val rand = Random(123456789)

    fun randomList(): MutableList<Int> {
      val l = mutableListOf(1, 2, 3, 4, 5, 6, 6, 7, 8, 9, 10, 10, 10, 11, 11, 11)
      l.shuffle(rand)
      repeat(rand.nextInt(until = l.size)) {
        l.removeAt(rand.nextInt(until = l.size))
      }
      return l
    }

    (1..10).forEach { _ ->
      val underlying = MutableStateFlow(randomList())
      val nUpdates = rand.nextInt(until = 10)

      underlying.changesFlow().test(timeout = 10.seconds) {
        var outputState = (awaitItem().first() as Insert<Int>).values

        repeat(nUpdates) { i ->
          // update the list
          underlying.value = randomList()

          // await the coming updates or not
          if (i == nUpdates - 1 || rand.nextBoolean()) {
            while (outputState != underlying.value) {
              val updates = awaitItem()
              assertThat(updates).isNotEmpty()
              outputState = applyUpdates(outputState, updates)
            }
          }
        }

        expectNoEvents()
      }
    }
  }

  @Test
  fun `mapConcurrent caps active transforms and preserves order`() = timeoutRunBlocking {
    val concurrency = 3
    val input = (0..4).toList()
    val firstCanComplete = CompletableDeferred<Unit>()
    val othersCanComplete = CompletableDeferred<Unit>()
    val firstBatchStarted = CompletableDeferred<Unit>()
    val othersCompleted = CompletableDeferred<Unit>()
    val started = mutableListOf<Int>()
    val completed = mutableListOf<Int>()
    var active = 0
    var maxActive = 0

    val result = async {
      input.mapConcurrentOrdered(concurrency) { item ->
        started.add(item)
        if (started.size == concurrency) firstBatchStarted.complete(Unit)
        active++
        maxActive = maxOf(maxActive, active)
        assertTrue(active <= concurrency)
        try {
          when (item) {
            0 -> firstCanComplete.await()
            1, 2 -> othersCanComplete.await()
          }
          completed.add(item)
          if (completed.size == input.size - 1) othersCompleted.complete(Unit)
          item.toString()
        }
        finally {
          active--
        }
      }
    }

    firstBatchStarted.await()

    assertEquals(listOf(0, 1, 2), started)
    assertEquals(concurrency, maxActive)

    othersCanComplete.complete(Unit)
    othersCompleted.await()

    assertEquals(input, started.sorted())
    assertEquals(input.drop(1), completed.sorted())
    assertEquals(1, active)
    assertFalse(result.isCompleted)

    firstCanComplete.complete(Unit)

    assertEquals(input.map(Int::toString), result.await())
    assertEquals(input, completed.sorted())
    assertEquals(0, active)
  }

  @Test
  fun `mapConcurrent caps active transforms on a multithreaded dispatcher`() = timeoutRunBlocking {
    val concurrency = 4
    val input = (0 until 100).toList()
    val active = AtomicInteger()
    val maxActive = AtomicInteger()
    val capReached = CompletableDeferred<Unit>()

    val result = withContext(Dispatchers.Default) {
      input.mapConcurrentOrdered(concurrency) { item ->
        val nowActive = active.incrementAndGet()
        maxActive.updateAndGet { maxOf(it, nowActive) }
        try {
          if (nowActive == concurrency) capReached.complete(Unit)
          capReached.await()
          delay(1.milliseconds)
          item.toString()
        }
        finally {
          active.decrementAndGet()
        }
      }
    }

    assertEquals(input.map(Int::toString), result)
    assertEquals(concurrency, maxActive.get())
    assertEquals(0, active.get())
  }

  @Test
  fun `mapConcurrent runs all transforms at once when concurrency exceeds the input size`() = timeoutRunBlocking {
    val input = (0..2).toList()
    val canComplete = CompletableDeferred<Unit>()
    val allStarted = CompletableDeferred<Unit>()
    val started = mutableListOf<Int>()

    val result = async {
      input.mapConcurrentOrdered(input.size + 2) { item ->
        started.add(item)
        if (started.size == input.size) allStarted.complete(Unit)
        canComplete.await()
        item.toString()
      }
    }

    allStarted.await()

    assertEquals(input, started)
    assertFalse(result.isCompleted)

    canComplete.complete(Unit)

    assertEquals(input.map(Int::toString), result.await())
  }

  @Test
  fun `mapConcurrent handles empty and single-item input`() = timeoutRunBlocking {
    assertEquals(emptyList(), emptyList<Int>().mapConcurrentOrdered(3) { error("Unexpected transform") })
    assertEquals(listOf("42"), listOf(42).mapConcurrentOrdered(3) { it.toString() })
  }

  @Test
  fun `mapConcurrent rejects nonpositive concurrency`() = timeoutRunBlocking {
    for (concurrency in listOf(0, -1)) {
      val thrown = assertFailsWith<IllegalArgumentException> {
        emptyList<Int>().mapConcurrentOrdered(concurrency) { it }
      }
      assertEquals("Concurrency must be positive, but was $concurrency", thrown.message)
    }
  }

  @Test
  fun `mapConcurrent cancels siblings and stops after failure`() = timeoutRunBlocking {
    val started = mutableListOf<Int>()
    val firstStarted = CompletableDeferred<Unit>()
    var firstCancelled = false
    val failure = IllegalStateException("Transform failed")

    val thrown = assertFailsWith<IllegalStateException> {
      (1..3).mapConcurrentOrdered(2) { item ->
        started.add(item)
        if (item == 1) {
          firstStarted.complete(Unit)
          try {
            awaitCancellation()
          }
          finally {
            firstCancelled = true
          }
        }
        firstStarted.await()
        throw failure
      }
    }

    assertEquals(failure.message, thrown.message)
    assertEquals(listOf(1, 2), started)
    assertTrue(firstCancelled)
  }


  @Test
  fun `mapConcurrent cancels active transforms and stops when the caller is cancelled`() = timeoutRunBlocking {
    val started = mutableListOf<Int>()
    val cancelled = mutableListOf<Int>()
    val firstBatchStarted = CompletableDeferred<Unit>()

    val caller = async {
      (1..4).mapConcurrentOrdered(2) { item ->
        started.add(item)
        if (started.size == 2) firstBatchStarted.complete(Unit)
        try {
          awaitCancellation()
        }
        finally {
          cancelled.add(item)
        }
      }
    }

    firstBatchStarted.await()

    assertEquals(listOf(1, 2), started)
    assertTrue(cancelled.isEmpty())

    caller.cancelAndJoin()

    assertEquals(listOf(1, 2), cancelled.sorted())
    assertEquals(listOf(1, 2), started)
  }

  private fun <V> applyUpdates(base: List<V>, changes: List<ComputedListChange<V>>): List<V> {
    val list = base.toMutableList()
    changes.forEach { change ->
      when (change) {
        is Remove -> repeat(change.length) { list.removeAt(change.atIndex) }
        is Insert -> list.addAll(change.atIndex, change.values)
      }
    }
    return list.toList()
  }
}
