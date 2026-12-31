plugins {
    kotlin("jvm") version "2.2.21"
    application
}

repositories { mavenCentral() }

kotlin { jvmToolchain(17) }
application { mainClass.set("delivery.MainKt") }

val ktor = "3.3.3"
dependencies {
    implementation("io.ktor:ktor-server-netty-jvm:$ktor")
    implementation("io.ktor:ktor-server-status-pages-jvm:$ktor")
    implementation("org.freemarker:freemarker:2.3.34")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("commons-codec:commons-codec:1.18.0")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.ktor:ktor-server-test-host-jvm:$ktor")
}
