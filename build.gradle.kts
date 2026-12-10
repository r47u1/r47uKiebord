plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// TEMP CI DIAGNOSTIC (remove before merge): surface the real failure as
// GitHub annotations, since job logs are not visible to the connector.
gradle.buildFinished {
    val f = failure
    if (f != null) {
        var e: Throwable? = f
        var depth = 0
        while (e != null && depth < 6) {
            val msg = (e.message ?: "").replace("\n", " | ").take(900)
            println("::error::CI-DIAG ${e.javaClass.name}: $msg")
            e = e.cause
            depth++
        }
        rootDir.walkTopDown()
            .filter { it.isFile && it.name.startsWith("TEST-") && it.extension == "xml" && it.path.contains("test-results") }
            .forEach { xml ->
                val text = xml.readText()
                if (text.contains("<failure") || text.contains("<error")) {
                    val cls = Regex("""<testsuite[^>]*name="([^"]+)"""").find(text)?.groupValues?.get(1) ?: xml.name
                    Regex("""<testcase[^>]*name="([^"]+)"[^>]*>\s*<(?:failure|error)[^>]*message="([^"]*)"""")
                        .findAll(text).take(5).forEach { m ->
                            val msg = m.groupValues[2].replace("\n", " | ").take(700)
                            println("::error::CI-DIAG TESTFAIL $cls.${m.groupValues[1]}: $msg")
                        }
                }
            }
    }
}
