/**
 * Filex must never report to anyone. This stops the build if any library appears that isn't part of
 * Android's or Kotlin's own open-source toolkits, which is how trackers usually get into an app.
 */
val shipped = project.extra["shipped"] as String
tasks.register("checkPrivacy") {
    val libraries = configurations.named(shipped).flatMap { it.incoming.artifacts.resolvedArtifacts }
        .map { all -> all.map { it.id.componentIdentifier.displayName }.toSortedSet().toList() }
    inputs.property("libraries", libraries)
    doLast {
        val allowed = listOf(
            "androidx.", "org.jetbrains.", "org.jetbrains:annotations:", "org.jspecify:", "com.google.guava:listenablefuture:",
            // Reads and writes one text format, and nothing else. Android has it built in, Windows doesn't.
            "org.json:json:",
            // Tor itself, and nothing else from its makers. See Tor.kt.
            "info.guardianproject:tor-android:", "info.guardianproject:jtorctl:",
        )
        val others = libraries.get().filter { lib -> allowed.none(lib::startsWith) }
        check(others.isEmpty()) { "Not allowed in Filex: $others" }
    }
}
