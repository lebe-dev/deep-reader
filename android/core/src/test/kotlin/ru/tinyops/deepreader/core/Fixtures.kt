package ru.tinyops.deepreader.core

/** Loads a recorded JSON fixture from the test resources. */
fun readFixture(name: String): String {
    val stream = checkNotNull(object {}.javaClass.getResourceAsStream("/fixtures/$name")) {
        "missing fixture: $name"
    }
    return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}
