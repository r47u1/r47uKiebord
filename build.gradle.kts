import org.gradle.internal.logging.events.LogEvent
import org.gradle.internal.logging.events.OutputEventListener

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// TEMP CI DIAGNOSTIC (remove before merge): surface compiler errors as
// GitHub annotations, since job logs are not visible to the connector.
val captured = mutableListOf<String>()
logging.addOutputEventListener(OutputEventListener { event ->
    if (event is LogEvent) {
        val m = event.message ?: ""
        if (m.contains("e: ") || m.contains("error:", ignoreCase = true) || m.contains("Unresolved reference")) {
            synchronized(captured) { if (captured.size < 40) captured.add(m) }
        }
    }
})
gradle.buildFinished {
    if (failure != null) {
        synchronized(captured) {
            captured.take(8).forEach { line ->
                println("::error::CI-DIAG KOTLIN: " + line.replace("\n", " | ").take(900))
            }
        }
        var e: Throwable? = failure
        var depth = 0
        while (e != null && depth < 3) {
            println("::error::CI-DIAG ${e.javaClass.name}: " + (e.message ?: "").replace("\n", " | ").take(500))
            e = e.cause
            depth++
        }
    }
}
