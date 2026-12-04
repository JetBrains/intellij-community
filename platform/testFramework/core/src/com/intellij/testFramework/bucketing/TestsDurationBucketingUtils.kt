// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.bucketing

import com.intellij.GroupBasedTestClassFilter
import com.intellij.TestCaseLoader
import com.intellij.TestCaseLoader.TEST_RUNNERS_COUNT
import com.intellij.TestCaseLoader.TEST_RUNNER_INDEX
import com.intellij.platform.bazel.runfiles.BazelLabel
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import com.intellij.platform.testFramework.teamCity.TeamCityReporter
import com.intellij.testFramework.TeamCityLogger
import jetbrains.buildServer.messages.serviceMessages.ServiceMessage
import jetbrains.buildServer.messages.serviceMessages.ServiceMessageTypes
import org.jetbrains.annotations.ApiStatus
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.PriorityQueue
import java.util.TreeSet
import java.util.function.BiFunction
import kotlin.io.path.absolute
import kotlin.io.path.absolutePathString
import kotlin.io.path.createParentDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.outputStream
import kotlin.io.path.useLines
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds

@ApiStatus.Internal
internal object TestsDurationBucketingUtils {
  data class BucketClassFilter(val classes: Set<String>)

  /**
   * `null` as entry value in `packageClasses` means all classes in package
   */
  data class BucketFilter(val index: Int, val packageClasses: Map<String, BucketClassFilter?>)

  @JvmStatic
  fun calculateBucketFilters(filter: TestCaseLoader.TestClassesFilterArgs, classes: Set<String>): List<BucketFilter> {
    val classesDurations: MutableMap<String, Int> = HashMap(loadDurationData(filter))
    val loadedSize = classesDurations.size
    classesDurations.keys.retainAll(classes)
    val relevantSize = classesDurations.size
    System.out.printf("Loaded tests duration for %d classes. Filtered out of scope ones, left with %d relevant classes%n",
                      loadedSize, relevantSize)

    var missing: MutableSet<String> = HashSet(classes)
    missing.removeAll(classesDurations.keys)
    missing.remove("_FirstInSuiteTest")
    missing.remove("_LastInSuiteTest")
    missing = TreeSet(missing)
    if (missing.isNotEmpty()) {
      System.out.printf("%d classes are in scope, but without duration info:%n", missing.size)
      for (name in missing) {
        System.out.printf("  %s%n", name)
      }
    }
    if (TeamCityLogger.isUnderTC) {
      TeamCityReporter.reportStatisticValue("testDurationClasses.loaded", loadedSize)
      TeamCityReporter.reportStatisticValue("testDurationClasses.relevant", relevantSize)
      TeamCityReporter.reportStatisticValue("testDurationClasses.missing", missing.size)
    }

    if (classesDurations.isEmpty()) return emptyList()
    val filters = getBucketFilter(classesDurations, TEST_RUNNERS_COUNT, TEST_RUNNER_INDEX)
    dump(filter, classes, classesDurations, filters)
    return filters
  }

  @JvmStatic
  fun loadSeasonBucketFilters(
    filter: TestCaseLoader.TestClassesFilterArgs,
    seasonData: Map<String, Int>,
  ): List<BucketFilter> {
    val filters = getBucketFilter(seasonData, TEST_RUNNERS_COUNT, TEST_RUNNER_INDEX)
    dump(filter, null, seasonData, filters)
    return filters
  }

  private fun loadSeasonData(season: String, reportFailure: Boolean): Path? {
    val files = if (BazelRunfiles.isRunningFromBazel) {
      val label = BazelLabel.fromString("//:tests/classes-duration")
      val file = BazelRunfiles.getFileByLabelOrNull(label)?.absolute()?.resolve("seasons/$season.csv")
      listOfNotNull(file?.takeIf { Files.isRegularFile(it) })
    }
    else {
      getDataDirectories().map { it.resolve("seasons/$season.csv") }.filter { Files.isRegularFile(it) }.distinct().toList()
    }
    if (files.isEmpty()) {
      val msg = "No CSV file for season '$season' found"
      if (reportFailure) {
        println(ServiceMessage.asString(ServiceMessageTypes.BUILD_PROBLEM, mapOf("description" to msg)))
      }
      else {
        println(msg)
      }
    }
    if (files.size > 1) {
      val msg = "Multiple files for season '$season' found, will use the first one: ${files.joinToString { it.absolutePathString() }}"
      if (reportFailure) {
        println(ServiceMessage.asString(ServiceMessageTypes.BUILD_PROBLEM, mapOf("description" to msg)))
      }
      else {
        println(msg)
      }
    }
    return files.firstOrNull()
  }

  @JvmStatic
  fun loadSeasonData(season: String?, fallbackSeason: String?): Map<String, Int>? {
    if (season == null) {
      require(fallbackSeason == null) {
        "No season specified but the fallback season is: $fallbackSeason"
      }
      return null
    }
    var file = loadSeasonData(season, reportFailure = fallbackSeason == null)
    if (file != null) {
      println("Tests duration bucketing with the season: $season")
    }
    else if (fallbackSeason != null) {
      file = loadSeasonData(fallbackSeason, reportFailure = true)
      if (file != null) {
        println("Tests duration bucketing with the season fallback: $fallbackSeason")
      }
    }
    if (file == null) return null
    val result = HashMap<String, Int>()
    loadCSV(file, result)
    return result
  }

  private fun dump(
    filter: TestCaseLoader.TestClassesFilterArgs,
    classes: Set<String>?,
    durations: Map<String, Int>,
    filters: List<BucketFilter>,
  ) {
    try {
      val dumpData = mutableMapOf(
        "filter" to filter,
        "index" to TEST_RUNNER_INDEX,
        "count" to TEST_RUNNERS_COUNT,
        "durations" to durations.toSortedMap(),
        "buckets" to filters,
      )
      if (classes != null) {
        dumpData["classes"] = classes.sorted()
      }

      val objectMapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build()
      val outputFile = Path.of(System.getProperty("java.io.tmpdir"))
        .resolve("test-bucketing-dump-${System.currentTimeMillis()}.json")
        .createParentDirectories()
      outputFile.outputStream().buffered().use { objectMapper.writeValue(it, dumpData) }

      println("Dumped bucketing data to: $outputFile")
      if (TeamCityLogger.isUnderTC) {
        TeamCityReporter.reportPublishArtifacts(outputFile.absolutePathString())
      }
    }
    catch (e: Exception) {
      println(ServiceMessage.asString(ServiceMessageTypes.BUILD_PROBLEM,
                                      mapOf("description" to "Failed to dump bucketing data: ${e.stackTraceToString()}")))
    }
  }

  /**
   * @param statistics map from class name to test duration
   */
  @Suppress("SameParameterValue")
  private fun getBucketFilter(statistics: Map<String, Int>, bucketsCount: Int, currentBucketIndex: Int): List<BucketFilter> {
    require(bucketsCount > 0) {
      "Total buckets count '$bucketsCount' must be greater than zero"
    }

    val buckets = createBucketsFromTestsStatistics(statistics, bucketsCount)
    val groupsPerPackages = buckets.flatMap { it.items }.groupBy { it.packageName }

    val filters = buckets.mapIndexed { index, bucket ->
      val packageClassesForCurrentBucket: MutableMap<String, BucketClassFilter?> = HashMap(bucket.items.map { it.packageName }.distinct().count())
      bucket.items.forEach {
        if (groupsPerPackages.getValue(it.packageName).size == 1) {
          packageClassesForCurrentBucket[it.packageName] = null
          return@forEach
        }
        // We might have multiple BucketClassFilter for the same package, combine them
        val classNames = it.classes.mapTo(LinkedHashSet(it.classes.size)) { cls -> cls.key }
        packageClassesForCurrentBucket.compute(it.packageName, BiFunction { _, previous ->
          if (previous == null) return@BiFunction BucketClassFilter(classNames)
          BucketClassFilter(previous.classes + classNames)
        })
      }
      BucketFilter(index, packageClassesForCurrentBucket)
    }

    val averageTime = (buckets.sumOf { it.totalTime.inWholeMilliseconds } / bucketsCount).milliseconds
    println("*** Calculated bucket partitions, average bucket time is ${averageTime}")
    if (TeamCityLogger.isUnderTC) {
      TeamCityReporter.reportStatisticValue("buckets.averageMs", averageTime.inWholeMilliseconds)
      val bucket = buckets.getOrNull(currentBucketIndex)
      TeamCityReporter.reportStatisticValue("buckets.currentMs", bucket?.totalTime?.inWholeMilliseconds ?: 0)
    }
    filters.forEachIndexed { index, filter ->
      val bucket = buckets[index]
      val current = if (index == currentBucketIndex) " (current)" else ""
      println(
        "  Bucket ${index + 1}$current, total time: ${bucket.totalTime}, total packages: ${bucket.items.size}, total classes: ${bucket.items.sumOf { it.classes.size }}:")
      println(filter.packageClasses.entries.sortedBy { it.key }.joinToString(separator = "\n") {
        val pkg = it.key
        val value = it.value
        "    ${pkg.ifEmpty { "<root>" }} => " + when (value) {
          null -> "whole package"
          else -> value.classes.joinToString(prefix = "only classes: [", postfix = "]") { cls ->
            cls.removePrefix(pkg).removePrefix(".")
          }
        }
      })
    }
    return filters
  }

  private data class PackageClassesGroup(val packageName: String,
                                         val classes: List<Map.Entry<String, Int>>,
                                         val groupTime: Duration,
                                         val groupIndex: Int)

  private fun createBucketsFromTestsStatistics(statistics: Map<String, Int>,
                                               bucketsCount: Int): List<ItemsAndTotalTime<PackageClassesGroup>> {
    val partitionPerPackages = statistics.entries.groupBy { it.packageName() }.map {  // TODO: partition per jars
      ItemsAndTotalTime(it.value, it.value.sumOf { it.value }.milliseconds)
    }
    val averageTime = (partitionPerPackages.sumOf { it.totalTime.inWholeMilliseconds } / bucketsCount).milliseconds
    val deltaTimeMax = averageTime * 0.10

    val partition = partitionPerPackages.sortedBy { it.items[0].packageName() }.flatMap {
      if (it.totalTime < averageTime + deltaTimeMax)
        return@flatMap listOf(PackageClassesGroup(it.items[0].packageName(), it.items, it.totalTime, 0))

      val result = mutableListOf<PackageClassesGroup>()
      val pendingClasses = it.items.sortedBy { it.key }.toMutableList()
      while (pendingClasses.isNotEmpty()) {
        val group = mutableListOf(pendingClasses.removeFirst())
        var groupTime = group[0].value.milliseconds

        pendingClasses.removeIf { pending ->
          if (groupTime < averageTime &&
              groupTime + pending.value.milliseconds < averageTime + deltaTimeMax) {
            group.add(pending)
            groupTime += pending.value.milliseconds
            true
          }
          else
            false
        }

        result.add(PackageClassesGroup(group[0].packageName(), group, groupTime, result.size))
      }

      result
    }

    return tossElementsIntoBuckets(partition.map { Pair(it, it.groupTime) }, bucketsCount, averageTime, deltaTimeMax)
  }

  private data class ItemsAndTotalTime<T>(val items: List<T>, val totalTime: Duration)

  private fun <T> tossElementsIntoBuckets(elements: List<Pair<T, Duration>>, binCount: Int, averageTime: Duration, deltaTimeMax: Duration): List<ItemsAndTotalTime<T>> {
    val queue = PriorityQueue<ItemsAndTotalTime<T>>(binCount, Comparator.comparing { it.totalTime })
    (0 until binCount).forEach { _ ->
        queue.add(ItemsAndTotalTime(emptyList(), ZERO))
    }

    var smallestBin = queue.poll()
    for (element in elements) {  // keep alphabetical order
      // add consecutive elements while they don't exceed the limit, don't skip the big ones to preserve alphabetical order
      if (smallestBin.totalTime >= averageTime ||
          smallestBin.totalTime + element.second >= averageTime + deltaTimeMax) {
        queue.add(smallestBin)
        smallestBin = queue.poll()
      }

      smallestBin = ItemsAndTotalTime(smallestBin.items + element.first, smallestBin.totalTime + element.second)
    }
    queue.add(smallestBin)

    return queue.sortedBy { it.totalTime }
  }

  private fun loadDurationData(filter: TestCaseLoader.TestClassesFilterArgs): Map<String, Int> {
    val groupsToLoad = getGroupsToLoad(filter)
    val directories = getDataDirectories()
    for (directory in directories) {
      val result = HashMap<String, Int>()
      try {
        val files = directory.listDirectoryEntries("*.csv")
          .filter { groupsToLoad == null || it.nameWithoutExtension in groupsToLoad }
        for (path in files) {
          loadCSV(path, result)
        }
      }
      catch (e: IOException) {
        println(ServiceMessage.asString(ServiceMessageTypes.BUILD_PROBLEM,
                                        mapOf("description" to "Failed to load test classes duration from files in '$directory': ${e.stackTraceToString()}")))
      }
      // load only from the first directory
      return result
    }
    return emptyMap()
  }

  private fun getDataDirectories(): Sequence<Path> {
    // Guess project directory, data located under ultimate repo and not available in the community version.
    val directories = setOfNotNull(
      System.getenv("JPS_PROJECT_HOME"),
      System.getenv("JPS_BOOTSTRAP_COMMUNITY_HOME"),
      System.getProperty("idea.home.path"),
      System.getProperty("user.dir"),
    )
      .asSequence()
      .map { Path.of(it).absolute() }
      .mapNotNull { path ->
        val res = when {
          Files.exists(path.resolve(".ultimate.root.marker")) -> path
          Files.exists(path.resolve("intellij.idea.community.main.iml")) -> path.parent
          else -> null
        }
        println("Probing '$path', result is '$res'")
        res
      }
      .map { it.resolve("tests/classes-duration/") }
      .filter(Files::isDirectory)
    return directories
  }

  private fun loadCSV(path: Path, result: MutableMap<String, Int>) {
    try {
      path.useLines(StandardCharsets.UTF_8) { lines ->
        lines.forEach { line ->
          val split = line.split(',', limit = 3)
          if (split.size == 2) {
            val name = split[0]
            var duration = split[1].toInt()
            val previous = result[name]
            if (previous != null) {
              if (previous != duration) {
                println(ServiceMessage.asString(ServiceMessageTypes.BUILD_PROBLEM, mapOf("description" to "Conflicting test duration for '$name': $previous vs $duration")))
                duration = maxOf(previous, duration)
              }
            }
            result[name] = duration
          }
        }
      }
    }
    catch (e: Exception) {
      println(ServiceMessage.asString(ServiceMessageTypes.BUILD_PROBLEM,
                                      mapOf("description" to "Failed to load test classes duration from '$path': ${e.stackTraceToString()}")))
    }
  }

  private fun getGroupsToLoad(filter: TestCaseLoader.TestClassesFilterArgs): List<String>? {
    if (!filter.patterns.isNullOrEmpty()) return null
    val testGroupNames = filter.testGroupNames
    if (testGroupNames == null) return null
    if (testGroupNames.contains("ALL")) return null
    if (testGroupNames.contains(GroupBasedTestClassFilter.ALL_EXCLUDE_DEFINED)) return null
    return testGroupNames
  }

  private fun <V> Map.Entry<String, V>.packageName(): String {
    return key.substringBeforeLast('.', "")
  }
}
