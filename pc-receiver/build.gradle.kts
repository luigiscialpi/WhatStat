plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jlleitschuh.gradle.ktlint")
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("it.luigiscialpi.chatstat.receiver.MainKt")
}

dependencies {
    implementation("com.formdev:flatlaf:3.8")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
}
