package org.elwit

data class MavenDependency(
    val groupId: String,
    val artifactId: String,
    val version: String?,
    val scope: String = "compile",
)
