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
try {
    val addMethod = logging.javaClass.methods.firstOrNull { it.name == "addOutputEventListener" }
    if (addMethod != null) {
        val iface = addMethod.parameterTypes[0]
        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            iface.classLoader, arrayOf(iface)
        ) { _, method, args ->
            if (method.name == "onOutput" && args != null && args.isNotEmpty()) {
                try {
                    val msg = args[0].javaClass.getMethod("getMessage").invoke(args[0]) as? String
                    if (msg != null && (msg.contains("e: ") || msg.contains("error:", ignoreCase = true))) {
                        synchronized(captured) { if (captured.size < 40) captured.add(msg) }
                    }
                } catch (_: Exception) { }
            }
            null
        }
        addMethod.invoke(logging, proxy)
    }
} catch (_: Exception) { }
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
