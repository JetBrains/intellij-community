// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `pom.xml` of an artifact, in the form that `MavenXpp3Writer` writes.

use std::fmt::{Display, Write as _};

use quick_xml::escape::partial_escape;

use crate::manifest::Scope;
use crate::publication::{Artifact, ArtifactDependency};

const HEADER: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<project xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd" xmlns="http://maven.apache.org/POM/4.0.0"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <modelVersion>4.0.0</modelVersion>
"#;

const ORGANIZATION: &str = "  <organization>
    <name>JetBrains</name>
    <url>https://www.jetbrains.com</url>
  </organization>
  <developers>
    <developer>
      <id>JetBrains</id>
      <name>JetBrains Team</name>
      <organization>JetBrains</organization>
      <organizationUrl>https://www.jetbrains.com</organizationUrl>
    </developer>
  </developers>
";

const COMMUNITY_URL: &str = "https://github.com/JetBrains/intellij-community";

const COMMUNITY_SCM: &str = "  <scm>
    <connection>scm:git:https://github.com/JetBrains/intellij-community.git</connection>
    <developerConnection>scm:git:https://github.com/JetBrains/intellij-community.git</developerConnection>
    <url>https://github.com/JetBrains/intellij-community</url>
  </scm>
";

/// The POM of a library can state dependencies that the library of the project excludes or replaces. So the POM of the
/// artifact names each jar itself, and takes nothing from the POM of the library.
const NO_TRANSITIVE_DEPENDENCIES: &str = "      <exclusions>
        <exclusion>
          <groupId>*</groupId>
          <artifactId>*</artifactId>
        </exclusion>
      </exclusions>
";

pub(crate) fn render(artifact: &Artifact<'_>) -> String {
    let coordinates = &artifact.coordinates;
    let mut pom = String::from(HEADER);
    element(&mut pom, "  ", "groupId", &coordinates.group);
    element(&mut pom, "  ", "artifactId", &coordinates.artifact);
    element(&mut pom, "  ", "version", &coordinates.version);
    element(
        &mut pom,
        "  ",
        "name",
        format_args!("{}:{}", coordinates.group, coordinates.artifact),
    );
    if artifact.community {
        element(&mut pom, "  ", "url", COMMUNITY_URL);
    }
    pom.push_str(ORGANIZATION);
    if artifact.community {
        pom.push_str(COMMUNITY_SCM);
    }
    if !artifact.dependencies.is_empty() {
        pom.push_str("  <dependencies>\n");
        for dependency in &artifact.dependencies {
            render_dependency(&mut pom, dependency);
        }
        pom.push_str("  </dependencies>\n");
    }
    pom.push_str("</project>\n");
    pom
}

fn render_dependency(pom: &mut String, dependency: &ArtifactDependency) {
    let coordinates = &dependency.coordinates;
    pom.push_str("    <dependency>\n");
    element(pom, "      ", "groupId", &coordinates.group);
    element(pom, "      ", "artifactId", &coordinates.artifact);
    element(pom, "      ", "version", &coordinates.version);
    if let Some(classifier) = &coordinates.classifier {
        element(pom, "      ", "classifier", classifier);
    }
    match dependency.scope {
        Scope::Runtime => element(pom, "      ", "scope", "runtime"),
        // Maven assumes the scope `compile`.
        Scope::Compile => {}
    }
    if !dependency.is_module {
        pom.push_str(NO_TRANSITIVE_DEPENDENCIES);
    }
    pom.push_str("    </dependency>\n");
}

fn element(pom: &mut String, indent: &str, name: &str, value: impl Display) {
    let value = value.to_string();
    // A write to a string does not fail.
    let _ = writeln!(pom, "{indent}<{name}>{}</{name}>", partial_escape(value.as_str()));
}
