// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker.eel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Platform configuration for parameterized tests.
 */
data class Platform(
  val name: String,
  val isWindows: Boolean,
  val dockerPrefix: String,
  val devcontainerPrefix: String,
) {
  override fun toString(): String = name
}

/**
 * Comprehensive tests for Docker EEL path formats.
 * Uses platform parameterization to avoid duplication between Unix and Windows tests.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DockerEelPathFormatTest {

  companion object {
    @JvmStatic
    fun platforms(): List<Platform> = listOf(
      Platform(
        name = "Unix",
        isWindows = false,
        dockerPrefix = "/${'$'}docker.ij/",
        devcontainerPrefix = "/${'$'}devcontainer.ij/"
      ),
      Platform(
        name = "Windows",
        isWindows = true,
        dockerPrefix = "//docker.ij/",
        devcontainerPrefix = "//devcontainer.ij/"
      )
    )

    @JvmStatic
    fun endpointEncodings(): List<org.junit.jupiter.params.provider.Arguments> {
      return platforms().flatMap { platform ->
        listOf(
          org.junit.jupiter.params.provider.Arguments.of(platform, "u~path~~with~~tildes~socket", "unix:///path~with~tildes/socket"),
          org.junit.jupiter.params.provider.Arguments.of(platform, "ssh~user@host~22~var~run~docker.sock", "ssh://user@host:22/var/run/docker.sock"),
          org.junit.jupiter.params.provider.Arguments.of(platform, "tcp~192.168.1.10~2375", "tcp://192.168.1.10:2375"),
          org.junit.jupiter.params.provider.Arguments.of(platform, "np~.~pipe~docker_engine", "npipe:////./pipe/docker_engine"),
          org.junit.jupiter.params.provider.Arguments.of(platform, "wsl~Ubuntu-22.04", "wsl://Ubuntu-22.04"),
          org.junit.jupiter.params.provider.Arguments.of(platform, "sshcfg~my-docker-host", "sshcfg://my-docker-host")
        )
      }
    }
  }

  // ===== DockerEndpointEncoder Tests =====

  @Nested
  inner class DockerEndpointEncoderTest {

    @ParameterizedTest
    @CsvSource(
      "unix:///var/run/docker.sock, u~var~run~docker.sock",
      "npipe:////./pipe/docker_engine, np~.~pipe~docker_engine",
      "tcp://192.168.1.10:2375, tcp~192.168.1.10~2375",
      "ssh://user@host:22/var/run/docker.sock, ssh~user@host~22~var~run~docker.sock",
      "wsl://Ubuntu-22.04, wsl~Ubuntu-22.04",
      "sshcfg://my-docker-host, sshcfg~my-docker-host"
    )
    fun `encode should properly encode endpoint URLs`(input: String, expected: String) {
      assertEquals(expected, DockerEndpointEncoder.encode(input))
    }

    @ParameterizedTest
    @CsvSource(
      "u~var~run~docker.sock, unix:///var/run/docker.sock",
      "np~.~pipe~docker_engine, npipe:////./pipe/docker_engine",
      "tcp~192.168.1.10~2375, tcp://192.168.1.10:2375",
      "ssh~user@host~22~var~run~docker.sock, ssh://user@host:22/var/run/docker.sock",
      "wsl~Ubuntu-22.04, wsl://Ubuntu-22.04",
      "sshcfg~my-docker-host, sshcfg://my-docker-host"
    )
    fun `decode should properly decode encoded endpoints`(input: String, expected: String) {
      assertEquals(expected, DockerEndpointEncoder.decode(input))
    }

    @Test
    fun `encode and decode should be reversible`() {
      val endpoints = listOf(
        "unix:///var/run/docker.sock",
        "npipe:////./pipe/docker_engine",
        "tcp://192.168.1.10:2375",
        "ssh://user@host:22/var/run/docker.sock",
        "unix:///path~with~tildes/socket",
        "wsl://Ubuntu-22.04",
        "wsl://Debian",
        "sshcfg://my-docker-host",
        "sshcfg://production-server-123"
      )
      for (endpoint in endpoints) {
        assertEquals(endpoint, DockerEndpointEncoder.decode(DockerEndpointEncoder.encode(endpoint)))
      }
    }

    @Test
    fun `encode should escape tildes correctly`() {
      assertEquals("u~path~~with~~tildes~socket", DockerEndpointEncoder.encode("unix:///path~with~tildes/socket"))
    }

    @Test
    fun `decode should unescape tildes correctly`() {
      assertEquals("unix:///path~with~tildes/socket", DockerEndpointEncoder.decode("u~path~~with~~tildes~socket"))
    }

    @Test
    fun `encodeOrAlias should return empty string for default endpoint`() {
      assertEquals("", DockerEndpointEncoder.encodeOrAlias(DockerEndpointEncoder.getDefaultEndpoint()))
    }

    @Test
    fun `encodeOrAlias should encode non-default endpoints`() {
      assertEquals("tcp~192.168.1.10~2375", DockerEndpointEncoder.encodeOrAlias("tcp://192.168.1.10:2375"))
    }

    @Test
    fun `decodeOrDefault should return default endpoint for empty string`() {
      assertEquals(DockerEndpointEncoder.getDefaultEndpoint(), DockerEndpointEncoder.decodeOrDefault(""))
    }

    @Test
    fun `decodeOrDefault should decode non-empty strings`() {
      assertEquals("tcp://192.168.1.10:2375", DockerEndpointEncoder.decodeOrDefault("tcp~192.168.1.10~2375"))
    }

    @Test
    fun `isDefaultEndpoint should return true for default endpoint`() {
      assertTrue(DockerEndpointEncoder.isDefaultEndpoint(DockerEndpointEncoder.getDefaultEndpoint()))
    }

    @Test
    fun `isDefaultEndpoint should return false for non-default endpoint`() {
      assertFalse(DockerEndpointEncoder.isDefaultEndpoint("tcp://192.168.1.10:2375"))
    }

    @Test
    fun `getDefaultEndpointAlias should return empty string`() {
      assertEquals("", DockerEndpointEncoder.getDefaultEndpointAlias())
    }

    @Test
    fun `encode should handle very long endpoint`() {
      val longPath = "/very/long/path/" + "segment/".repeat(100)
      val endpoint = "unix://$longPath"
      val encoded = DockerEndpointEncoder.encode(endpoint)
      val decoded = DockerEndpointEncoder.decode(encoded)
      assertEquals(endpoint, decoded)
    }

    @Test
    fun `decode should handle very long encoded string`() {
      val longEncoded = "u~" + "segment~".repeat(100) + "socket"
      val decoded = DockerEndpointEncoder.decode(longEncoded)
      val reencoded = DockerEndpointEncoder.encode(decoded)
      assertEquals(longEncoded, reencoded)
    }

    @Test
    fun `encode should handle ssh endpoint with password`() {
      val endpoint = "ssh://user:pass@host:22/path"
      val encoded = DockerEndpointEncoder.encode(endpoint)
      val decoded = DockerEndpointEncoder.decode(encoded)
      // Should roundtrip correctly preserving password colon
      assertEquals(endpoint, decoded)
    }

    // Negative tests for decode()

    @Test
    fun `decode should throw exception for string without recognized prefix`() {
      assertThrows<IllegalArgumentException> {
        DockerEndpointEncoder.decode("invalid~format~without~prefix")
      }
    }

    @Test
    fun `decode should throw exception for empty string`() {
      assertThrows<IllegalArgumentException> { 
        DockerEndpointEncoder.decode("") 
      }
    }

    @Test
    fun `decode should handle multiple consecutive tildes`() {
      assertEquals("unix:///path~~~with~~~tildes", DockerEndpointEncoder.decode("u~path~~~~~~with~~~~~~tildes"))
    }

    // Boundary cases for encode()

    @Test
    fun `encode should throw exception for empty string`() {
      assertThrows<IllegalArgumentException> { 
        DockerEndpointEncoder.encode("") 
      }
    }

    @Test
    fun `encode should throw exception for URL without schema prefix`() {
      assertThrows<IllegalArgumentException> { 
        DockerEndpointEncoder.encode("no-schema-prefix-url") 
      }
    }

    @Test
    fun `encode should throw exception for unknown schema`() {
      // Unknown schemas should fail-fast rather than silently produce incorrect encoding
      assertThrows<IllegalArgumentException> { 
        DockerEndpointEncoder.encode("unknown://some/path") 
      }
    }

    @Test
    fun `encode should throw exception for string with only slashes`() {
      assertThrows<IllegalArgumentException> { 
        DockerEndpointEncoder.encode("///") 
      }
    }

    @Test
    fun `encode should throw exception for string with only tildes`() {
      assertThrows<IllegalArgumentException> { 
        DockerEndpointEncoder.encode("~~~") 
      }
    }
  }

  @Nested
  inner class ContainerIdentifierTest {

    @Test
    fun `Id should accept valid 12-character alphanumeric string`() {
      assertEquals("abc123def456", DockerEelPathFormat.ContainerIdentifier.Id("abc123def456").value)
    }

    @Test
    fun `Id should reject empty string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("") }
    }

    @Test
    fun `Id should reject non-12-character string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("short") }
    }

    @Test
    fun `Id should reject non-alphanumeric characters`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("abc123-ef456") }
    }

    @Test
    fun `DevcontainerId should accept valid 12-character string`() {
      assertEquals("abc123def456", DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc123def456").value)
    }

    @Test
    fun `DevcontainerId should reject empty string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.DevcontainerId("") }
    }

    @Test
    fun `DevcontainerId should reject non-12-character string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.DevcontainerId("short") }
    }

    @Test
    fun `Both Id and DevcontainerId reject non-alphanumeric characters`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("abc-123_def!") }
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc-123_def!") }
    }

    // Edge cases for Id validation

    @Test
    fun `Id should accept uppercase letters`() {
      assertEquals("ABC123DEF456", DockerEelPathFormat.ContainerIdentifier.Id("ABC123DEF456").value)
    }

    @Test
    fun `Id should accept mixed case alphanumeric`() {
      assertEquals("AbC123dEf456", DockerEelPathFormat.ContainerIdentifier.Id("AbC123dEf456").value)
    }

    @Test
    fun `Id should reject 11 character string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("abc123def45") }
    }

    @Test
    fun `Id should reject 13 character string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("abc123def4567") }
    }

    @Test
    fun `Id should reject string with leading space`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id(" abc123def456") }
    }

    @Test
    fun `Id should reject string with trailing space`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("abc123def456 ") }
    }

    @Test
    fun `Id should reject string with Unicode characters`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("abc123деф456") }
    }

    @Test
    fun `Id should reject string with special characters`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.Id("abc@123#def$") }
    }

    // Edge cases for DevcontainerId validation

    @Test
    fun `DevcontainerId should reject 11 character string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc123def45") }
    }

    @Test
    fun `DevcontainerId should reject 13 character string`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc123def4567") }
    }

    @Test
    fun `DevcontainerId should reject string with leading space`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.DevcontainerId(" abc123def456") }
    }

    @Test
    fun `DevcontainerId should reject string with trailing space`() {
      assertThrows<IllegalArgumentException> { DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc123def456 ") }
    }
  }

  @Nested
  inner class PathRepresentationTest {

    @Test
    fun `endpoint should decode to correct value`() {
      val pathRep = DockerEelPathFormat.PathRepresentation(
        prefix = "/prefix/",
        containerIdentifier = DockerEelPathFormat.ContainerIdentifier.Id("abc123def456"),
        encodedEndpoint = "tcp~192.168.1.10~2375",
        innerPath = "/home/user"
      )
      assertEquals("tcp://192.168.1.10:2375", pathRep.endpoint)
    }

    @Test
    fun `endpoint should decode default alias to default endpoint`() {
      val pathRep = DockerEelPathFormat.PathRepresentation(
        prefix = "/prefix/",
        containerIdentifier = DockerEelPathFormat.ContainerIdentifier.Id("abc123def456"),
        encodedEndpoint = "",
        innerPath = "/home/user"
      )
      assertEquals(DockerEndpointEncoder.getDefaultEndpoint(), pathRep.endpoint)
    }

    @Test
    fun `toString should concatenate root and innerPath`() {
      val pathRep = DockerEelPathFormat.PathRepresentation(
        prefix = "/prefix/",
        containerIdentifier = DockerEelPathFormat.ContainerIdentifier.Id("abc123def456"),
        encodedEndpoint = "tcp~host~2375",
        innerPath = "/inner/path"
      )
      assertEquals("/prefix/abc123def456@tcp~host~2375/inner/path", pathRep.toString())
    }
  }

  // ===== Standard Format Tests =====

  @Nested
  inner class StandardFormatTest {

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `matches should correctly identify Standard paths`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      
      // Should match valid Standard paths
      assertTrue(format.matches("${platform.dockerPrefix}abc123def456@u~var~run~docker.sock/home/user"))
      assertTrue(format.matches("${platform.dockerPrefix}abc123def456@/home/user"))
      
      // Should not match other formats
      assertFalse(format.matches("${platform.devcontainerPrefix}abc123def456@/workspace"))
      assertFalse(format.matches("/regular/path"))
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `buildRootPath should produce correct path with endpoint encoding`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      val id = DockerEelPathFormat.ContainerIdentifier.Id("abc123def456")
      
      // Custom endpoint
      val result1 = format.buildRootPath(id, "tcp://192.168.1.10:2375")
      assertEquals("${platform.dockerPrefix}abc123def456@tcp~192.168.1.10~2375", result1.toString())
      
      // Default endpoint (should use empty alias)
      val result2 = format.buildRootPath(id, DockerEndpointEncoder.getDefaultEndpoint())
      assertEquals("${platform.dockerPrefix}abc123def456@", result2.toString())
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `parse should extract all components correctly`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      
      // With custom endpoint and inner path
      val result1 = format.parse("${platform.dockerPrefix}abc123def456@u~var~run~docker.sock/home/user/file.txt")
      assertNotNull(result1)
      assertEquals("abc123def456", result1.containerIdentifier.value)
      assertEquals("unix:///var/run/docker.sock", result1.endpoint)
      assertEquals("/home/user/file.txt", result1.innerPath)
      assertEquals(platform.dockerPrefix, result1.prefix)
      
      // With default endpoint (empty string after @)
      val result2 = format.parse("${platform.dockerPrefix}abc123def456@/workspace")
      assertNotNull(result2)
      assertEquals(DockerEndpointEncoder.getDefaultEndpoint(), result2.endpoint)
      assertEquals("/workspace", result2.innerPath)
      
      // Without inner path (only root)
      val result3 = format.parse("${platform.dockerPrefix}abc123def456@tcp~host~2375")
      assertNotNull(result3)
      assertEquals("tcp://host:2375", result3.endpoint)
      assertEquals("", result3.innerPath)
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `parse should return null for invalid paths`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      
      // Missing @ separator
      assertNull(format.parse("${platform.dockerPrefix}abc123def456/home"))
      
      // Empty container ID
      assertNull(format.parse("${platform.dockerPrefix}@u~var~run~docker.sock/home"))
      
      // Invalid container ID length
      assertNull(format.parse("${platform.dockerPrefix}short@/home"))
      
      // Invalid container ID characters
      assertNull(format.parse("${platform.dockerPrefix}abc-123-def@/home"))
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `roundtrip should preserve all components`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      val id = DockerEelPathFormat.ContainerIdentifier.Id("abc123def456")
      val endpoint = "ssh://user@host:22/var/run/docker.sock"
      val innerPath = "/home/user/file.txt"
      
      val built = format.buildRootPath(id, endpoint) + innerPath
      val parsed = format.parse(built.toString())
      
      assertNotNull(parsed)
      assertEquals(id.value, parsed.containerIdentifier.value)
      assertEquals(endpoint, parsed.endpoint)
      assertEquals(innerPath, parsed.innerPath)
      assertEquals(built, parsed)
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `matches returns true but parse returns null for non-alphanumeric container IDs`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      val path = "${platform.dockerPrefix}nginx_prod@u~var~run~docker.sock/var/www"
      
      // matches() only checks prefix, doesn't validate container ID
      assertTrue(format.matches(path))
      
      // parse() validates container ID format
      assertNull(format.parse(path))
    }
  }

  // ===== Devcontainer Format Tests =====

  @Nested
  inner class DevcontainerFormatTest {

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `matches should correctly identify Devcontainer paths`(platform: Platform) {
      val format = DockerEelPathFormat.Devcontainer(platform.isWindows)
      
      // Should match valid Devcontainer paths
      assertTrue(format.matches("${platform.devcontainerPrefix}abc123def456@u~var~run~docker.sock/workspace"))
      assertTrue(format.matches("${platform.devcontainerPrefix}abc123def456@/workspace"))
      
      // Should not match other formats
      assertFalse(format.matches("${platform.dockerPrefix}abc123def456@/home"))
      assertFalse(format.matches("/regular/path"))
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `buildRootPath should produce correct path`(platform: Platform) {
      val format = DockerEelPathFormat.Devcontainer(platform.isWindows)
      val id = DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc123def456")
      
      val result = format.buildRootPath(id, "unix:///some/path/docker.sock")
      assertEquals("${platform.devcontainerPrefix}abc123def456@u~some~path~docker.sock", result.toString())
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `parse should extract all components correctly`(platform: Platform) {
      val format = DockerEelPathFormat.Devcontainer(platform.isWindows)
      
      val result = format.parse("${platform.devcontainerPrefix}abc123def456@tcp~host~2375/workspace/src")
      assertNotNull(result)
      assertEquals("abc123def456", result.containerIdentifier.value)
      assertEquals("tcp://host:2375", result.endpoint)
      assertEquals("/workspace/src", result.innerPath)
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `roundtrip should preserve all components`(platform: Platform) {
      val format = DockerEelPathFormat.Devcontainer(platform.isWindows)
      val id = DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc123def456")
      val endpoint = "tcp://192.168.1.10:2375"
      val innerPath = "/workspace"
      
      val built = format.buildRootPath(id, endpoint) + innerPath
      val parsed = format.parse(built.toString())
      
      assertNotNull(parsed)
      assertEquals(id.value, parsed.containerIdentifier.value)
      assertEquals(endpoint, parsed.endpoint)
      assertEquals(innerPath, parsed.innerPath)
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `parse should return null for invalid paths`(platform: Platform) {
      val format = DockerEelPathFormat.Devcontainer(platform.isWindows)
      
      // Missing @ separator
      assertNull(format.parse("${platform.devcontainerPrefix}abc123def456/workspace"))
      
      // Empty container ID
      assertNull(format.parse("${platform.devcontainerPrefix}@u~var~run~docker.sock/workspace"))
      
      // Invalid container ID length (too short)
      assertNull(format.parse("${platform.devcontainerPrefix}short@/workspace"))
    }
  }

  // ===== detect() Function Tests =====

  @Nested
  inner class DetectFunctionTest {

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `detect should identify correct format`(platform: Platform) {
      // Standard format
      val standard = DockerEelPathFormat.detect("${platform.dockerPrefix}abc123def456@u~var~run~docker.sock/home", platform.isWindows)
      assertNotNull(standard)
      assertTrue(standard is DockerEelPathFormat.Standard)
      
      // Devcontainer format
      val devcontainer = DockerEelPathFormat.detect("${platform.devcontainerPrefix}abc123def456@/workspace", platform.isWindows)
      assertNotNull(devcontainer)
      assertTrue(devcontainer is DockerEelPathFormat.Devcontainer)
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `detect should return null for unrecognized paths`(platform: Platform) {
      assertNull(DockerEelPathFormat.detect("/regular/path", platform.isWindows))
      assertNull(DockerEelPathFormat.detect("/home/user/file.txt", platform.isWindows))

      if (platform.isWindows) {
        assertNull(DockerEelPathFormat.detect("C:/Users/file.txt", true))
      }
    }
  }

  // ===== Edge Cases and Integration Tests =====

  @Nested
  inner class EdgeCasesAndIntegrationTest {

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#endpointEncodings")
    fun `parse should correctly decode various endpoint encodings`(platform: Platform, encoded: String, decoded: String) {
      val path = "${platform.dockerPrefix}abc123def456@$encoded/home"
      val result = DockerEelPathFormat.Standard(platform.isWindows).parse(path)

      assertNotNull(result)
      assertEquals(decoded, result.endpoint)
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `empty inner path should be handled correctly`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      
      // Path with endpoint but no inner path
      val path = "${platform.dockerPrefix}abc123def456@tcp~host~2375"
      val result = format.parse(path)
      
      assertNotNull(result)
      assertEquals("abc123def456", result.containerIdentifier.value)
      assertEquals("tcp://host:2375", result.endpoint)
      assertEquals("", result.innerPath)
      assertEquals(path, result.toString())
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `matches and parse should be consistent`(platform: Platform) {
      val testPaths = listOf(
        "${platform.dockerPrefix}abc123def456@/home/user",
        "${platform.devcontainerPrefix}abc123def456@/workspace"
      )
      
      val formats = listOf(
        DockerEelPathFormat.Standard(platform.isWindows),
        DockerEelPathFormat.Devcontainer(platform.isWindows)
      )
      
      for ((index, path) in testPaths.withIndex()) {
        val format = formats[index]
        
        // If matches() returns true, parse() should return non-null (assuming valid container ID)
        assertTrue(format.matches(path), "Format ${format::class.simpleName} should match $path")
        assertNotNull(format.parse(path), "Format ${format::class.simpleName} should parse $path")
      }
    }

    @ParameterizedTest
    @MethodSource("com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormatTest#platforms")
    fun `PathRepresentation root property should match buildRootPath result`(platform: Platform) {
      val format = DockerEelPathFormat.Standard(platform.isWindows)
      val id = DockerEelPathFormat.ContainerIdentifier.Id("abc123def456")
      val endpoint = "tcp://192.168.1.10:2375"
      
      val rootPath = format.buildRootPath(id, endpoint)
      val fullPath = rootPath + "/some/inner/path"
      val parsed = format.parse(fullPath.toString())
      
      assertNotNull(parsed)
      assertEquals(rootPath.toString(), parsed.stringRoot)
    }
  }
}
