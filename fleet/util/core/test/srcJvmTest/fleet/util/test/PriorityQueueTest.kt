package fleet.util.test

import fleet.util.PriorityQueue
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.util.PriorityQueue as CorrectPriorityQueue


class TestPriorityQueue {
  private val comp = Comparator { s1: String, s2: String -> return@Comparator -s1.compareTo(s2) }

  private var priorityQueue: PriorityQueue<String> = PriorityQueue()
  private var correctPriorityQueue: CorrectPriorityQueue<String> = CorrectPriorityQueue()

  private var priorityQueueComparator: PriorityQueue<String> = PriorityQueue(comp)
  private var correctPriorityQueueComparator: CorrectPriorityQueue<String> = CorrectPriorityQueue(comp)

  private val s1 = "Han"
  private val s2 = "Ana"
  private val s3 = "R2D2"
  private val s4 = "C3PO"

  @BeforeTest
  fun setup() {
    correctPriorityQueue.add(s1)
    correctPriorityQueue.add(s2)
    correctPriorityQueue.add(s3)
    correctPriorityQueue.add(s4)

    correctPriorityQueueComparator.add(s1)
    correctPriorityQueueComparator.add(s2)
    correctPriorityQueueComparator.add(s3)
    correctPriorityQueueComparator.add(s4)

    priorityQueue.add(s1)
    priorityQueue.add(s2)
    priorityQueue.add(s3)
    priorityQueue.add(s4)

    priorityQueueComparator.add(s1)
    priorityQueueComparator.add(s2)
    priorityQueueComparator.add(s3)
    priorityQueueComparator.add(s4)
  }

  @AfterTest
  fun tearDown() {
    priorityQueue = PriorityQueue()
    correctPriorityQueue = CorrectPriorityQueue()
  }

  private fun assertPriorityQueueEqual(pq: PriorityQueue<String>, correctPQ: CorrectPriorityQueue<String>) {
    assertEquals(pq.size, correctPQ.size)
    correctPQ.forEachIndexed { index, s -> assertTrue(pq.contains(s) && pq.indexOf(s) == index) }

    val iter = pq.iterator()
    val correctIter = correctPQ.iterator()

    repeat(correctPQ.size) {
      assertEquals(iter.next(), correctIter.next())
    }
  }


  @Test
  fun testAddElem() {
    val s = "BAB"
    priorityQueue.add(s)
    correctPriorityQueue.add(s)
    assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
  }

  @Test
  fun testAddElemComparator() {
    val s = "BAB"
    priorityQueueComparator.add(s)
    correctPriorityQueueComparator.add(s)
    assertPriorityQueueEqual(priorityQueueComparator, correctPriorityQueueComparator)
  }

  @Test
  fun testAddAboveCapacity() {
    for (i in 5 until 100) {
      priorityQueue.add(i.toString())
      priorityQueueComparator.add(i.toString())
      correctPriorityQueueComparator.add(i.toString())
      correctPriorityQueue.add(i.toString())
    }
    assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
    assertPriorityQueueEqual(priorityQueueComparator, correctPriorityQueueComparator)
  }

  @Test
  fun testRemoveAt() {
    val strings = listOf(s2, s3, s3, s1)
    for (s in strings) {
      priorityQueue.remove(s)
      priorityQueueComparator.remove(s)
      correctPriorityQueue.remove(s)
      correctPriorityQueueComparator.remove(s)
      assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
      assertPriorityQueueEqual(priorityQueueComparator, correctPriorityQueueComparator)
    }

  }

  @Test
  fun testIsEmptyFalse() {
    assertEquals(priorityQueue.isEmpty(), correctPriorityQueue.isEmpty())
  }

  @Test
  fun testIsEmptyTrue() {
    assertEquals(PriorityQueue<String>().isEmpty(), CorrectPriorityQueue<String>().isEmpty())
  }

  @Test
  fun testPoll() {
    for (i in 0..priorityQueue.size) {
      //assertEquals(priorityQueue.poll(), correctPriorityQueue.poll())
      assertEquals(priorityQueueComparator.poll(), correctPriorityQueueComparator.poll())
      assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
      assertPriorityQueueEqual(priorityQueueComparator, correctPriorityQueueComparator)
    }
  }

  @Test
  fun testPeek() {
    for (i in 0..priorityQueue.size + 1) {
      assertEquals(priorityQueue.peek(), correctPriorityQueue.peek())
      assertEquals(priorityQueue.poll(), correctPriorityQueue.poll())

      assertEquals(priorityQueueComparator.peek(), correctPriorityQueueComparator.peek())
      assertEquals(priorityQueueComparator.poll(), correctPriorityQueueComparator.poll())
      assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
      assertPriorityQueueEqual(priorityQueueComparator, correctPriorityQueueComparator)
    }
  }

  @Test
  fun testClear() {
    priorityQueue.clear()
    correctPriorityQueue.clear()
    assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
  }

  @Test
  fun testRemoveIf() {
    val pred = { elem: String -> elem.contains("e") }
    assertEquals(correctPriorityQueue.removeIf(pred), priorityQueue.removeIf(pred))
    assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)


  }

  @Test
  fun testRemoveIfEmptyList() {
    val pred = { elem: String -> elem.contains("e") }
    assertEquals(correctPriorityQueueComparator.removeIf(pred), priorityQueueComparator.removeIf(pred))
    assertPriorityQueueEqual(priorityQueueComparator, correctPriorityQueueComparator)
  }

  @Test
  fun testRemoveIfEmpty() {
    val pred = { elem: String -> elem.contains("e") }
    assertEquals(PriorityQueue<String>().removeIf(pred), CorrectPriorityQueue<String>().removeIf(pred))
  }

  @Test
  fun testRemoveAll() {
    val coll = listOf(s1, s3)
    assertEquals(correctPriorityQueue.removeAll(coll), priorityQueue.removeAll(coll))
    assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
  }

  @Test
  fun testRetainAll() {
    val coll = listOf(s2, s4)
    assertEquals(correctPriorityQueue.retainAll(coll), priorityQueue.retainAll(coll))
    assertPriorityQueueEqual(priorityQueue, correctPriorityQueue)
  }

}