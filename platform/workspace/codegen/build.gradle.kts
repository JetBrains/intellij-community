// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
plugins {
  id("maven-publish")
  id("java")
  id("org.jetbrains.kotlin.jvm") version "2.2.20"
}

group = "com.jetbrains.intellij.platform"
version = "0.0.10"

repositories {
  mavenCentral()
  maven {
    url = uri("https://cache-redirector.jetbrains.com/maven/ultimate-public")
  }
}

kotlin {
  jvmToolchain(21)
}

tasks.withType(Jar::class) {
  val resources = sourceSets.main.get().resources
  File("${resources.srcDirs.first().path}/codegen-api-metadata.json")
    .writeText("{ \"Codegen-Api-Version\": \"$version\" }")
}

publishing {
  repositories {
    maven {
      (System.getProperty("intellij.dependencies.repo.url") ?: System.getenv("INTELLIJ_DEPENDENCIES_PUBLISH_URL"))?.let { url = uri(it) }
      credentials {
        username = System.getProperty("intellij.workspace.codegen.repository.user") ?: System.getenv("INTELLIJ_DEPENDENCIES_BOT")
        password = System.getProperty("intellij.workspace.codegen.repository.password") ?: System.getenv("INTELLIJ_DEPENDENCIES_TOKEN")
      }
    }
  }
  publications {
    register("mavenJava", MavenPublication::class) {
      from(components["java"])
    }
  }
}

dependencies {
  implementation("org.jetbrains:annotations:24.0.0")
}