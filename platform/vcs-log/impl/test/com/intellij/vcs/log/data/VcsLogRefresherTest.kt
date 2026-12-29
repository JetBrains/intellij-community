// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.data

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ExceptionUtil
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.TimedCommitParser
import com.intellij.vcs.log.TimedVcsCommit
import com.intellij.vcs.log.graph.GraphCommit
import com.intellij.vcs.log.impl.HashImpl
import com.intellij.vcs.log.impl.TestVcsLogProvider
import com.intellij.vcs.log.impl.TimedVcsCommitImpl
import com.intellij.vcs.log.impl.VcsLogSharedSettings
import com.intellij.vcs.log.impl.VcsRefImpl
import com.intellij.vcs.test.vcsPlatformContextFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.fail
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlin.concurrent.Volatile

private const val RECENT_COMMITS_COUNT = 2

private val LOG = Logger.getInstance(VcsLogRefresherTest::class.java)

@TestApplication
class VcsLogRefresherTest {
  private val fixture = vcsPlatformContextFixture()
  private val project get() = fixture.get().project
  private val projectRoot get() = fixture.get().projectRoot

  private lateinit var logProvider: TestVcsLogProvider
  private lateinit var testCs: CoroutineScope
  private lateinit var logData: VcsLogData

  private lateinit var refresherTestHelper: LogRefresherTestHelper
  private lateinit var dataWaiter: DataWaiter
  private lateinit var loader: VcsLogRefresher

  private lateinit var commits: List<String>

  @BeforeEach
  fun setUp() {
    logProvider = TestVcsLogProvider()
    val logProviders = mapOf(projectRoot to logProvider)

    commits = listOf("3|-a2|-a1", "2|-a1|-a", "1|-a|-")
    logProvider.appendHistory(TimedCommitParser.log(commits))
    logProvider.addRef(createBranchRef("master", "a2", projectRoot))
    @Suppress("RAW_SCOPE_CREATION")
    testCs = CoroutineScope(SupervisorJob())
    logData = VcsLogData(project, testCs, logProviders, LoggingErrorHandler(LOG), VcsLogSharedSettings.isIndexSwitchedOn(project))
    refresherTestHelper = LogRefresherTestHelper(testCs.childScope("Refresher"), logData, RECENT_COMMITS_COUNT)

    dataWaiter = refresherTestHelper.dataWaiter
    loader = refresherTestHelper.loader
  }

  @AfterEach
  fun tearDown() {
    runAll(
      { refresherTestHelper.tearDown() },
      {
        runBlocking {
          testCs.coroutineContext.job.cancelAndJoin()
        }
      }
    )
  }

  @Test
  fun test_initialize_shows_short_history() {
    logProvider.blockFullLog()
    loader.initialize()
    val result = dataWaiter.get()
    logProvider.unblockFullLog()
    assertThat(result).isNotNull()
    assertDataPack(TimedCommitParser.log(commits.subList(0, RECENT_COMMITS_COUNT)), result.permanentGraph.allCommits)
    refresherTestHelper.waitForBackgroundTasksToComplete()
    dataWaiter.get()
  }

  @Test
  fun test_first_refresh_reports_full_history() {
    loader.initialize()

    val firstDataPack = dataWaiter.get()
    assertDataPack(TimedCommitParser.log(commits.subList(0, RECENT_COMMITS_COUNT)), firstDataPack.permanentGraph.allCommits)

    val fullDataPack = dataWaiter.get()
    assertDataPack(TimedCommitParser.log(commits), fullDataPack.permanentGraph.allCommits)
  }

  @Test
  fun test_first_refresh_waits_for_full_log() {
    logProvider.blockFullLog()
    loader.initialize()
    dataWaiter.get()
    refresherTestHelper.assertTimeout("Refresh waiter should have failed on the timeout")
    logProvider.unblockFullLog()

    val result = dataWaiter.get()
    assertDataPack(TimedCommitParser.log(commits), result.permanentGraph.allCommits)
  }

  @Test
  fun test_refresh_captures_new_commits() {
    refresherTestHelper.initAndWaitForFirstRefresh()

    val newCommit = "4|-a3|-a2"
    logProvider.appendHistory(TimedCommitParser.log(newCommit))
    loader.refresh(listOf(projectRoot), false)
    val result = dataWaiter.get()

    val allCommits: MutableList<String?> = ArrayList<String?>()
    allCommits.add(newCommit)
    allCommits.addAll(commits)
    assertDataPack(TimedCommitParser.log(allCommits), result.permanentGraph.allCommits)
  }

  @Test
  fun test_single_refresh_causes_single_data_read() {
    refresherTestHelper.initAndWaitForFirstRefresh()

    logProvider.resetReadFirstBlockCounter()
    loader.refresh(listOf(projectRoot), false)
    dataWaiter.get()
    assertThat(logProvider.getReadFirstBlockCounter()).describedAs("Unexpected first block read count").isEqualTo(1)
  }

  @Test
  fun test_reinitialize_makes_refresh_cancelled() {
    refresherTestHelper.initAndWaitForFirstRefresh()

    // initiate the refresh and make it hang
    logProvider.blockRefresh()
    loader.refresh(listOf(projectRoot), false)

    // initiate reinitialize; the full log will await because the Task is busy waiting for the refresh
    loader.initialize()

    // the task queue now contains (1) blocked ongoing refresh request; (2) queued complete refresh request
    // we want to make sure only one data pack is reported
    logProvider.unblockRefresh()
    dataWaiter.get()
    refresherTestHelper.assertNoMoreResultsArrive()
  }

  @Test
  fun test_two_immediately_consecutive_refreshes_causes_only_one_data_pack_update() {
    refresherTestHelper.initAndWaitForFirstRefresh()
    logProvider.blockRefresh()
    loader.refresh(listOf(projectRoot), false) // this refresh hangs in VcsLogProvider.readFirstBlock()
    loader.refresh(listOf(projectRoot), false) // this refresh is queued
    logProvider.unblockRefresh() // this will make the first one complete, and then perform the second as well

    dataWaiter.get()
    refresherTestHelper.assertTimeout("Second refresh shouldn't cause the data pack update") // it may also fail in beforehand in set().
  }

  @Test
  fun test_release_drops_the_data_pack_and_refresh_reloads_it() {
    refresherTestHelper.initAndWaitForFirstRefresh()
    val loader = refresherTestHelper.loader

    loader.release()
    val released = dataWaiter.get()
    assertThat(released.isFull).isFalse()
    assertThat(loader.isReleased).isTrue()

    loader.refresh(listOf(projectRoot), false)
    val reloaded = dataWaiter.get()
    assertThat(reloaded.isFull).isTrue()
    assertThat(loader.isReleased).isFalse()
    assertDataPack(TimedCommitParser.log(commits), reloaded.permanentGraph.allCommits)
  }

  @Test
  fun test_release_does_nothing_while_a_refresh_runs() {
    refresherTestHelper.initAndWaitForFirstRefresh()
    val loader = refresherTestHelper.loader

    logProvider.blockRefresh()
    loader.refresh(listOf(projectRoot), false)
    loader.release()
    assertThat(loader.isReleased).isFalse()
    logProvider.unblockRefresh()

    val result = dataWaiter.get()
    assertThat(result.isFull).isTrue()
    refresherTestHelper.assertNoMoreResultsArrive()
  }

  @Test
  fun test_release_does_nothing_before_the_full_log_is_loaded() {
    logProvider.blockFullLog()
    loader.initialize()
    val firstBlock = dataWaiter.get()
    assertThat(firstBlock.isFull).isFalse()

    refresherTestHelper.loader.release()
    assertThat(refresherTestHelper.loader.isReleased).isFalse()

    logProvider.unblockFullLog()
    val fullDataPack = dataWaiter.get()
    assertThat(fullDataPack.isFull).isTrue()
  }

  private class LogRefresherTestHelper(cs: CoroutineScope, logData: VcsLogData, recentCommitsCount: Int) {
    private val project = logData.project

    val dataWaiter = DataWaiter()
    val loader = VcsLogRefresherImpl(cs, project, logData.storage, logData.logProviders, VcsLogProgress(project),
                                     null, dataWaiter, recentCommitsCount)

    fun initAndWaitForFirstRefresh() {
      // wait for the first block and the whole log to complete
      loader.initialize()

      val firstDataPack = dataWaiter.get()
      assertThat(firstDataPack.isFull).isFalse()

      val fullDataPack = dataWaiter.get()
      assertThat(fullDataPack.isFull).isTrue()
      assertNoMoreResultsArrive()
    }

    fun tearDown() {
      assertNoMoreResultsArrive()
      dataWaiter.tearDown()
      if (dataWaiter.failed()) {
        fail<Unit>("Only one refresh should have happened, an error happened instead: " + dataWaiter.exceptionText)
      }
    }

    fun assertTimeout(message: String) {
      assertThat(dataWaiter.queue.poll(500, TimeUnit.MILLISECONDS)).describedAs(message).isNull()
    }

    fun assertNoMoreResultsArrive() {
      waitForBackgroundTasksToComplete()
      assertThat(dataWaiter.queue).isEmpty()
    }

    fun waitForBackgroundTasksToComplete() {
      runBlocking {
        loader.awaitNotBusy()
      }
    }
  }

  private fun assertDataPack(expectedLog: List<TimedVcsCommit>, actualLog: List<GraphCommit<Int>>) {
    fun getHash(commitIndex: Int): Hash = logData.getCommitId(commitIndex)!!.hash

    val convertedActualLog: List<TimedVcsCommit> = actualLog.map { commit ->
      TimedVcsCommitImpl(getHash(commit.getId()), commit.getParents().map(::getHash), commit.getTimestamp())
    }
    assertThat(convertedActualLog).containsExactlyElementsOf(expectedLog)
  }

  private fun createBranchRef(name: String, commit: String, root: VirtualFile): VcsRefImpl {
    return VcsRefImpl(HashImpl.build(commit), name, TestVcsLogProvider.BRANCH_TYPE, root)
  }

  private class DataWaiter : Consumer<VcsLogGraphData> {
    @Volatile
    private var _queue: BlockingQueue<VcsLogGraphData>? = ArrayBlockingQueue(10)
    val queue: BlockingQueue<VcsLogGraphData>
      get() = _queue!!

    @Volatile
    private var exception: Exception? = null

    override fun accept(t: VcsLogGraphData) {
      try {
        queue.add(t)
      }
      catch (e: Exception) {
        exception = e
        throw AssertionError(e)
      }
    }

    fun get(timeout: Long = 1, timeUnit: TimeUnit = TimeUnit.SECONDS): VcsLogGraphData {
      return queue.poll(timeout, timeUnit)!!
    }

    fun failed(): Boolean {
      return exception != null
    }

    val exceptionText: String
      get() = ExceptionUtil.getThrowableText(exception!!)

    fun tearDown() {
      _queue = null
    }
  }
}
