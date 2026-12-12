// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.jetbrains.signatureverifier.ILogger
import com.jetbrains.signatureverifier.InvalidDataException
import com.jetbrains.signatureverifier.PeFile
import com.jetbrains.signatureverifier.SignatureData
import com.jetbrains.signatureverifier.crypt.SignatureVerificationParams
import com.jetbrains.signatureverifier.crypt.SignedMessage
import com.jetbrains.signatureverifier.crypt.SignedMessageVerifier
import com.jetbrains.signatureverifier.crypt.VerifySignatureStatus
import com.jetbrains.signatureverifier.macho.MachoArch
import com.jetbrains.util.filetype.FileProperties
import com.jetbrains.util.filetype.FileType
import com.jetbrains.util.filetype.FileTypeDetector.DetectFileType
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.Span
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.runBlocking
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.io.AddDirEntriesMode
import org.jetbrains.intellij.build.io.PackageIndexBuilder
import org.jetbrains.intellij.build.io.WRITE_OPEN_OPTION
import org.jetbrains.intellij.build.io.ZipEntryProcessorResult
import org.jetbrains.intellij.build.io.readZipFile
import org.jetbrains.intellij.build.io.writeToFileChannelFully
import org.jetbrains.intellij.build.io.writeZipUsingTempFile
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import javax.naming.ldap.LdapName
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name
import kotlin.io.path.relativeTo
import kotlin.io.path.walk

@org.jetbrains.annotations.ApiStatus.Internal
fun isMacLibrary(name: String): Boolean =
  name.endsWith(".jnilib") || name.endsWith(".dylib") || name.endsWith(".so") || name.endsWith(".tbd")

/** Signs the binaries under [root] and repacks the archives under it whose binaries are not signed. */
internal fun recursivelySignMacBinaries(root: Path, context: BuildContext) {
  val inputs = collectMacSigningInputs(root)
  taskScope {
    fork("signing macOS binaries") {
      signMacBinaries(inputs.binaries.filter { !isSigned(it) }, context)
    }

    for (file in inputs.archives) {
      fork("signing macOS binaries in ${file.relativeTo(root)}") {
        signAndRepackZipIfMacSignaturesAreMissing(file, context)
      }
    }
    join()
  }
}

/** The files under a directory that macOS signing reads: the `.jar` and `.zip` [archives], and the Mach-O [binaries]. */
internal class MacSigningInputs(@JvmField val archives: List<Path>, @JvmField val binaries: List<Path>)

/** Collects the [MacSigningInputs] under [root]. The content of a file decides a Mach-O binary, not its name or its mode. */
internal fun collectMacSigningInputs(root: Path): MacSigningInputs {
  val archives = mutableListOf<Path>()
  val binaries = mutableListOf<Path>()
  Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
      val name = file.fileName.toString()
      if (name.endsWith(".jar") || name.endsWith(".zip")) {
        archives.add(file)
      }
      else if (attrs.isRegularFile && attrs.size() >= MACH_O_MAGIC_SIZE && isMacBinary(file)) {
        binaries.add(file)
      }
      return FileVisitResult.CONTINUE
    }
  })
  return MacSigningInputs(archives = archives, binaries = binaries)
}

private const val MACH_O_MAGIC_SIZE = 4

private fun signAndRepackZipIfMacSignaturesAreMissing(zip: Path, context: BuildContext) {
  val filesToBeSigned = LinkedHashMap<String, Path>()
  forEachUnsignedMacEntry(zip) { name, data ->
    val fileToBeSigned = Files.createTempFile(context.paths.tempDir, name.replace('/', '-').takeLast(128), "")
    FileChannel.open(fileToBeSigned, WRITE_OPEN_OPTION).use { fileChannel ->
      writeToFileChannelFully(fileChannel, data)
    }
    filesToBeSigned[name] = fileToBeSigned
  }

  if (filesToBeSigned.isEmpty()) {
    return
  }

  signMacBinaries(filesToBeSigned.values.toList(), context, checkPermissions = false)

  copyZipReplacing(origin = zip, entries = filesToBeSigned, lastModifiedTimeInSeconds = context.options.buildDateInSeconds)

  for (file in filesToBeSigned.values) {
    Files.deleteIfExists(file)
  }
}

/**
 * Signs the Windows binaries of the Windows IDE home [home] that the signing of its `bin` directory leaves out: each `.exe`
 * and `.dll` file below `lib` and `plugins`. [signNativesInJar] signs the binaries inside the jars.
 *
 * The signing replaces an existing signature. A home of a Bazel distribution export needs it, because the export holds
 * the natives as the libraries ship them, and no presigned file replaces them.
 * A file that already has a valid signature of JetBrains stays as it is, see [isSignedByJetBrains]. The Bazel export
 * signs the native files of a library in a cached action when its signing setting is on.
 */
internal fun signWindowsBinariesOutsideBin(home: Path, context: BuildContext) {
  val files = ArrayList<Path>()
  for (dirName in listOf("lib", "plugins")) {
    val dir = home.resolve(dirName)
    if (!Files.isDirectory(dir)) {
      continue
    }
    Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (attrs.isRegularFile && isWindowsBinaryName(file.fileName.toString())) {
          files.add(file)
        }
        return FileVisitResult.CONTINUE
      }
    })
  }

  val (signed, unsigned) = files.partition { isWindowsBinary(it) && isSignedByJetBrains(it) }
  val span = Span.current()
  span.setAttribute(AttributeKey.stringArrayKey("files"), unsigned.map { home.relativize(it).invariantSeparatorsPathString })
  span.setAttribute(AttributeKey.stringArrayKey("signedByJetBrains"), signed.map { home.relativize(it).invariantSeparatorsPathString })
  if (unsigned.isNotEmpty()) {
    context.signFiles(unsigned, WINDOWS_REPLACING_SIGN_OPTIONS)
  }
}

/** The sign options of a Windows binary whose existing signature the new one replaces. */
private val WINDOWS_REPLACING_SIGN_OPTIONS: PersistentMap<String, String>
  get() = BuildOptions.WIN_SIGN_OPTIONS.putAll(mapOf("contentType" to "application/x-exe", "jsign_replace" to "true"))

/** Returns `true` when an entry of [jar] has the name of a native binary that [signNativesInJar] signs. */
internal fun hasNativeBinaryEntry(jar: Path): Boolean {
  var found = false
  readZipFile(jar) { name, _ ->
    if (isMacLibrary(name) || isWindowsBinaryName(name)) {
      found = true
      ZipEntryProcessorResult.STOP
    }
    else {
      ZipEntryProcessorResult.CONTINUE
    }
  }
  return found
}

/**
 * Signs the native binaries inside [jar] and writes the jar again with the signed binaries. With [signMac], each unsigned
 * Mach-O entry gets a macOS signature. With [signWindows], each `.exe` and `.dll` entry gets an Authenticode signature that
 * replaces an existing one. Returns `true` when the jar changed.
 */
internal fun signNativesInJar(jar: Path, signMac: Boolean, signWindows: Boolean, context: BuildContext): Boolean {
  val macEntries = LinkedHashMap<String, Path>()
  val windowsEntries = LinkedHashMap<String, Path>()
  if (signMac) {
    forEachUnsignedMacEntry(jar) { name, data ->
      macEntries.put(name, writeEntryToTempFile(name, data, context))
    }
  }
  if (signWindows) {
    readZipFile(jar) { name, dataSupplier ->
      if (isWindowsBinaryName(name)) {
        windowsEntries.put(name, writeEntryToTempFile(name, dataSupplier(), context))
      }
      ZipEntryProcessorResult.CONTINUE
    }
  }
  if (macEntries.isEmpty() && windowsEntries.isEmpty()) {
    return false
  }

  try {
    if (macEntries.isNotEmpty()) {
      signMacBinaries(macEntries.values.toList(), context, checkPermissions = false)
    }
    if (windowsEntries.isNotEmpty()) {
      context.signFiles(windowsEntries.values.toList(), WINDOWS_REPLACING_SIGN_OPTIONS)
    }
    copyZipReplacing(origin = jar, entries = macEntries + windowsEntries, lastModifiedTimeInSeconds = context.options.buildDateInSeconds)
  }
  finally {
    for (file in macEntries.values + windowsEntries.values) {
      Files.deleteIfExists(file)
    }
  }
  return true
}

/**
 * Signs the native binaries of the plugin directory [dir]: with [signMac], each unsigned Mach-O file and each unsigned Mach-O
 * entry of a jar; with [signWindows], each `.exe` and `.dll` file and entry of a jar. Returns `true` when a file changed.
 */
internal fun signNativesInDirectory(dir: Path, signMac: Boolean, signWindows: Boolean, context: BuildContext): Boolean {
  val inputs = collectMacSigningInputs(dir)
  val macFiles = if (signMac) inputs.binaries.filter { !isSigned(it) } else emptyList()
  val windowsFiles = if (signWindows) {
    Files.walk(dir).use { stream -> stream.filter { Files.isRegularFile(it) && isWindowsBinaryName(it.fileName.toString()) }.sorted().toList() }
  }
  else {
    emptyList()
  }
  if (macFiles.isNotEmpty()) {
    signMacBinaries(macFiles, context, checkPermissions = false)
  }
  if (windowsFiles.isNotEmpty()) {
    context.signFiles(windowsFiles, WINDOWS_REPLACING_SIGN_OPTIONS)
  }
  var changed = macFiles.isNotEmpty() || windowsFiles.isNotEmpty()
  for (jar in inputs.archives) {
    if (jar.fileName.toString().endsWith(".jar") && signNativesInJar(jar = jar, signMac = signMac, signWindows = signWindows, context = context)) {
      changed = true
    }
  }
  return changed
}

/**
 * Calls [consumer] with the name and the data of each entry of [zip] that is a Mach-O binary without a signature, see
 * [isSigned]. Only an entry with the name of a macOS library is read, see [isMacLibrary].
 *
 * An entry that starts with a Mach-O magic, but that the Mach-O reader cannot read, fails the scan. Such an entry
 * stays unsigned, and the notarization rejects it.
 */
internal fun forEachUnsignedMacEntry(zip: Path, consumer: (name: String, data: ByteBuffer) -> Unit) {
  readZipFile(zip) { name, dataSupplier ->
    if (isMacLibrary(name)) {
      val data = dataSupplier()
      val byteChannel = ByteBufferChannel(data)
      val (type, properties) = byteChannel.DetectFileType()
      if (type == FileType.MachO) {
        if (properties.any { it in SIGNED_MACH_O_TYPES } && !isSigned(byteChannel, name)) {
          consumer(name, data)
        }
      }
      else {
        check(!hasMachOMagic(data)) { "The Mach-O reader cannot read the entry $name of $zip" }
      }
    }
    ZipEntryProcessorResult.CONTINUE
  }
}

/** Returns whether [data] starts with the magic of a thin or a fat Mach-O binary, in either byte order. */
private fun hasMachOMagic(data: ByteBuffer): Boolean {
  return data.remaining() >= MACH_O_MAGIC_SIZE && data.getInt(data.position()) in MACH_O_MAGICS
}

/** The magics of a thin and a fat Mach-O binary. Each magic is also in the set with its bytes in the other order. */
private val MACH_O_MAGICS: Set<Int> = java.util.Set.of(
  0xFEEDFACE.toInt(), 0xCEFAEDFE.toInt(), // MH_MAGIC, MH_CIGAM
  0xFEEDFACF.toInt(), 0xCFFAEDFE.toInt(), // MH_MAGIC_64, MH_CIGAM_64
  0xCAFEBABE.toInt(), 0xBEBAFECA.toInt(), // FAT_MAGIC, FAT_CIGAM
  0xCAFEBABF.toInt(), 0xBFBAFECA.toInt(), // FAT_MAGIC_64, FAT_CIGAM_64
)

/** Writes the entry [name] with [data] into a temporary file that keeps the extension of the entry, for a sign tool. */
private fun writeEntryToTempFile(name: String, data: ByteBuffer, context: BuildContext): Path {
  val fileName = name.substringAfterLast('/')
  val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
  val file = Files.createTempFile(context.paths.tempDir, fileName.substringBeforeLast('.').takeLast(64), if (extension.isEmpty()) "" else ".$extension")
  FileChannel.open(file, WRITE_OPEN_OPTION).use { writeToFileChannelFully(it, data) }
  return file
}

private fun isWindowsBinaryName(name: String): Boolean = name.endsWith(".exe") || name.endsWith(".dll")

/**
 * Rewrites the zip [origin] with the file of [entries] in place of each entry of the same name. The package index of the zip
 * is written again. [lastModifiedTimeInSeconds], when given, becomes the modification time of the zip.
 */
internal fun copyZipReplacing(origin: Path, entries: Map<String, Path>, lastModifiedTimeInSeconds: Long?) {
  spanBuilder("replacing unsigned entries in zip")
    .setAttribute("zip", origin.toString())
    .setAttribute(AttributeKey.stringArrayKey("unsigned"), entries.keys.toList())
    .use {
      val packageIndexBuilder = PackageIndexBuilder(AddDirEntriesMode.NONE)
      writeZipUsingTempFile(file = origin, packageIndexBuilder) { zipWriter ->
        readZipFile(origin) { name, dataSupplier ->
          packageIndexBuilder.addFile(name)
          if (entries.containsKey(name)) {
            zipWriter.file(name, entries.getValue(name))
          }
          else {
            zipWriter.uncompressedData(name, dataSupplier())
          }
          ZipEntryProcessorResult.CONTINUE
        }
      }
      if (lastModifiedTimeInSeconds != null) {
        Files.setLastModifiedTime(origin, FileTime.from(lastModifiedTimeInSeconds, TimeUnit.SECONDS))
      }
    }
}

internal fun macSigningOptions(contentType: String, context: BuildContext): PersistentMap<String, String> {
  val certificateID = context.proprietaryBuildTools.signTool.macOsCodesignIdentity?.certificateID
  check(certificateID != null || context.isStepSkipped(BuildOptions.MAC_SIGN_STEP)) { "Missing certificate ID" }
  val entitlements = context.paths.communityHomeDir.resolve("platform/build-scripts/tools/mac/scripts/entitlements.xml")
  check(entitlements.exists()) { "Missing $entitlements file" }
  return persistentMapOf(
    "mac_codesign_options" to "runtime",
    "mac_codesign_identity" to "$certificateID",
    "mac_codesign_entitlements" to "$entitlements",
    "mac_codesign_force" to "true",
    "contentType" to contentType
  )
}

internal fun signMacBinaries(
  files: List<Path>,
  context: BuildContext,
  additionalOptions: Map<String, String> = emptyMap(),
  checkPermissions: Boolean = true,
) {
  if (files.isEmpty() || !context.isMacCodeSignEnabled) {
    return
  }

  check(files.none { it.extension == "sit" })
  val permissions = if (checkPermissions && SystemInfoRt.isUnix) {
    files.associateWith {
      HashSet(Files.getPosixFilePermissions(it))
    }
  }
  else {
    emptyMap()
  }

  val span = spanBuilder("sign binaries for macOS distribution")
  span.setAttribute("contentType", "application/x-mac-app-bin")
  span.setAttribute(AttributeKey.stringArrayKey("files"), files.map { it.name })
  val options = macSigningOptions(contentType = "application/x-mac-app-bin", context).puttingAll(additionalOptions)
  span.use {
    context.proprietaryBuildTools.signTool.signFiles(files, context, options)
    if (!permissions.isEmpty()) {
      // SRE-1223 workaround
      files.forEach {
        Files.setPosixFilePermissions(it, permissions.getValue(it))
      }
    }

    if (!context.options.isInDevelopmentMode) {
      val missingSignature = files.filter { !isSigned(it) }
      check(missingSignature.isEmpty()) {
        "Missing signature for:\n" + missingSignature.joinToString(separator = "\n\t")
      }
    }
  }
}

/**
 * Returns whether [path] is a Mach-O executable, dynamic library or bundle. Only these types carry a code signature, so a
 * Mach-O object file (`MH_OBJECT`) is not a binary to sign.
 */
@org.jetbrains.annotations.ApiStatus.Internal
fun isMacBinary(path: Path): Boolean = isMacBinary(Files.newByteChannel(path))

/**
 * Mach-O libraries under [root], relative to [distDir] and sorted, to be returned from `MacDistributionCustomizer.binariesToSign`.
 * Such libraries may carry a third-party (e.g. Microsoft) signature, which [recursivelySignMacBinaries] keeps as it is,
 * so they must be listed explicitly to be (re)signed with the JetBrains certificate; otherwise, Apple notarization rejects them.
 * Fails if there are no such libraries under [root], since a caller passes a directory that is expected to contain them.
 */
@org.jetbrains.annotations.ApiStatus.Internal
fun collectMacLibrariesForExplicitSigning(root: Path, distDir: Path): List<String> {
  val libraries = root.walk()
    .filter { isMacLibrary(it.name) && isMacBinary(it) }
    .map { it.relativeTo(distDir).invariantSeparatorsPathString }
    .sorted()
    .toList()
  check(libraries.isNotEmpty()) { "No macOS libraries in $root" }
  return libraries
}

internal fun isSigned(path: Path): Boolean {
  return Files.newByteChannel(path).use {
    isSigned(byteChannel = it, binaryId = path.toString())
  }
}

private fun isMacBinary(byteChannel: SeekableByteChannel): Boolean {
  val (type, properties) = detectFileType(byteChannel)
  return type == FileType.MachO && properties.any { it in SIGNED_MACH_O_TYPES }
}

private val SIGNED_MACH_O_TYPES: Set<FileProperties> =
  EnumSet.of(FileProperties.ExecutableType, FileProperties.SharedLibraryType, FileProperties.BundleType)

private fun detectFileType(byteChannel: SeekableByteChannel): Pair<FileType, EnumSet<FileProperties>> = byteChannel.use {
  it.DetectFileType()
}

/**
 * Returns whether each architecture of the Mach-O binary in [byteChannel] has a valid signature that the notarization
 * accepts. The signature of an executable must also enable the hardened runtime, see [hasHardenedRuntime]. Assumes
 * [isMacBinary].
 */
internal fun isSigned(byteChannel: SeekableByteChannel, binaryId: String): Boolean {
  val binaries = MachoArch(byteChannel).Extract()
  val hasValidSignatures = binaries.all { binary ->
    val signatureData = try {
      binary.GetSignatureData()
    }
    catch (_: InvalidDataException) {
      return@all false
    }
    isValidSignature(signatureData, binaryId)
  }
  return hasValidSignatures && (!isMacExecutable(byteChannel) || hasHardenedRuntime(byteChannel))
}

private fun isMacExecutable(byteChannel: SeekableByteChannel): Boolean {
  return FileProperties.ExecutableType in byteChannel.DetectFileType().second
}

/**
 * Returns whether the code directory of each architecture of the Mach-O binary in [byteChannel] has the flag `CS_RUNTIME`.
 * The flag enables the hardened runtime, and the notarization requires it for an executable.
 */
internal fun hasHardenedRuntime(byteChannel: SeekableByteChannel): Boolean {
  return MachoArch(byteChannel).Extract().all { binary ->
    val codeDirectory = try {
      binary.GetSignatureData().SignedData
    }
    catch (_: InvalidDataException) {
      null
    }
    // `CS_CodeDirectory` is big-endian: magic, length, version, then flags
    codeDirectory != null && codeDirectory.size >= 16 && (ByteBuffer.wrap(codeDirectory).getInt(12) and CS_RUNTIME) != 0
  }
}

private const val CS_RUNTIME = 0x10000

/**
 * Collects the `.exe` and `.dll` files under [root], outside [excludedDir], that are Windows PE files without a valid signature.
 * For example, the native files of a library that the distribution gets unsigned, such as `jna`. A signed file stays as it is.
 */
internal fun collectUnsignedWindowsBinaries(root: Path, excludedDir: Path): List<Path> {
  val result = mutableListOf<Path>()
  Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
      return if (dir == excludedDir) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
    }

    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
      if (attrs.isRegularFile && file.extension in WINDOWS_BINARY_EXTENSIONS && isWindowsBinary(file) && !isWindowsSigned(file)) {
        result.add(file)
      }
      return FileVisitResult.CONTINUE
    }
  })
  result.sort()
  return result
}

private val WINDOWS_BINARY_EXTENSIONS = java.util.Set.of("exe", "dll")

/** Returns whether [path] is a Windows PE executable or library. */
internal fun isWindowsBinary(path: Path): Boolean = detectFileType(Files.newByteChannel(path)).first == FileType.Pe

/** Returns whether the Windows PE file [path] has a valid Authenticode signature. Assumes [isWindowsBinary]. */
internal fun isWindowsSigned(path: Path): Boolean {
  return Files.newByteChannel(path).use { byteChannel ->
    val signatureData = try {
      PeFile(byteChannel).GetSignatureData()
    }
    catch (_: IllegalStateException) {
      // `PeFile` rejects a PE file of an unknown format
      return false
    }
    isValidSignature(signatureData, binaryId = path.toString())
  }
}

/**
 * Returns whether the Windows PE file [path] has a valid Authenticode signature of JetBrains: the signature is valid, and its
 * certificates hold a code signing certificate of the organization [JETBRAINS_ORGANIZATION]. Assumes [isWindowsBinary].
 */
internal fun isSignedByJetBrains(path: Path): Boolean {
  return Files.newByteChannel(path).use { byteChannel ->
    val signatureData = try {
      PeFile(byteChannel).GetSignatureData()
    }
    catch (_: IllegalStateException) {
      // `PeFile` rejects a PE file of an unknown format
      return false
    }
    isValidSignature(signatureData, binaryId = path.toString()) && hasJetBrainsCodeSigningCertificate(signatureData.CmsData!!)
  }
}

private const val JETBRAINS_ORGANIZATION = "JetBrains s.r.o."

/** The extended key usage of a code signing certificate. */
private const val CODE_SIGNING_KEY_USAGE = "1.3.6.1.5.5.7.3.3"

/** Returns whether the PKCS #7 signed data [cms] holds a code signing certificate of [JETBRAINS_ORGANIZATION]. */
private fun hasJetBrainsCodeSigningCertificate(cms: ByteArray): Boolean {
  val certificates = try {
    CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(cms))
  }
  catch (_: CertificateException) {
    return false
  }
  return certificates.any { certificate ->
    certificate is X509Certificate &&
    certificate.extendedKeyUsage?.contains(CODE_SIGNING_KEY_USAGE) == true &&
    LdapName(certificate.subjectX500Principal.name).rdns.any { it.type.equals("O", ignoreCase = true) && it.value == JETBRAINS_ORGANIZATION }
  }
}

private fun isValidSignature(signatureData: SignatureData, binaryId: String): Boolean {
  if (signatureData.IsEmpty) {
    return false
  }

  val signedMessage = try {
    SignedMessage.CreateInstance(signatureData)
  }
  catch (_: Exception) {
    // assuming Signature=adhoc
    return false
  }

  val verificationParams = SignatureVerificationParams(signRootCertStore = null, timestampRootCertStore = null, buildChain = false, withRevocationCheck = false)
  val result = try {
    val signedMessageVerifier = SignedMessageVerifier(SignatureVerificationLog(binaryId))
    // the signature verifier is a coroutine API, so the check enters coroutines here and nowhere else
    runBlocking {
      signedMessageVerifier.VerifySignatureAsync(signedMessage, verificationParams)
    }
  }
  catch (e: Exception) {
    throw Exception("Failed to verify $binaryId", e)
  }
  return result.Status == VerifySignatureStatus.Valid
}

private class SignatureVerificationLog(val binaryId: String) : ILogger {
  private val span: Span = Span.current()

  fun addEvent(str: String, category: String) {
    span.addEvent(str)
      .setAttribute("binary", binaryId)
      .setAttribute("category", category)
  }

  override fun Info(str: String) = addEvent(str, "INFO")
  override fun Warning(str: String) = addEvent(str, "WARN")
  override fun Error(str: String) = addEvent(str, "ERROR")
  override fun Trace(str: String) {}
}
