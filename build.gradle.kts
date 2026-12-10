plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// TEMP CI DIAGNOSTIC (remove before merge): surface compiler errors as
// GitHub annotations, since job logs are not visible to the connector.
gradle.buildFinished {
    if (failure != null) {
        val found = mutableListOf<String>()
        val roots = listOf(
            rootDir,
            File(System.getProperty("user.home"), ".gradle/daemon"),
            File(System.getProperty("user.home"), ".gradle/kotlin")
        )
        roots.forEach { base ->
            if (base.exists()) {
                base.walkTopDown()
                    .filter { it.isFile && (it.extension == "log" || it.name.contains("daemon")) && it.length() in 1..20_000_000 }
                    .forEach { f ->
                        try {
                            f.useLines { lines ->
                                lines.forEach { line ->
                                    if ((line.contains("e: file") || line.contains("error: unresolved") ||
                                            line.contains("Unresolved reference")) && found.size < 30) {
                                        found.add(line.trim())
                                    }
                                }
                            }
                        } catch (_: Exception) { }
                    }
            }
        }
        found.distinct().take(8).forEach { line ->
            println("::error::CI-DIAG KOTLIN: " + line.replace("\n", " | ").take(900))
        }
        if (found.isEmpty()) println("::error::CI-DIAG no compiler lines found in logs")
    }
}
