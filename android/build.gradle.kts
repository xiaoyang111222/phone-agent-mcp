// Declaring the Kotlin plugin here puts one Kotlin version on the build
// classpath; AGP's built-in Kotlin uses it too (same trick as MuseDive).
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.jvm") version "2.4.21" apply false
}
