plugins {
    id("java-library")
}

dependencies {
    api(project(":ltr8-tson-rest"))
    api("io.javalin:javalin:6.7.0")

    testImplementation("org.slf4j:slf4j-simple:2.0.17")
}

// The demo server lives in its own source set, so it is compiled by `build` -- and so cannot rot against an
// API change -- without shipping in the published jar. The test source set can see it, which is how the
// smoke test drives the real demo rather than a copy of it.
val demo = sourceSets.create("demo") {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}

// The three demos are one server. Their schemas are shared rather than copied per adapter, so a change to the order
// schema cannot land in one and not the others -- and they are real .tn files rather than Java text blocks, which is
// how every other schema in this repo lives. Packaged under a package path rather than at the classpath root, where
// the first jar holding a name wins.
tasks.named<ProcessResources>("processDemoResources") {
    from(rootProject.file("demo/schemas")) { into("io/ltr8/tson/rest/demo") }
}

configurations["demoImplementation"].extendsFrom(configurations["api"], configurations["implementation"])
// The library of every document a demo file imports is declared here: numeric.tn's, which the shared order-1.tn
// imports. tson-java's own module. It covers the test source set too, through sourceSets["test"].runtimeClasspath +=
// demo.runtimeClasspath below.
dependencies {
    "demoImplementation"("io.ltr8:ltr8-tson-numeric:${property("tson.version")}")
}
configurations["demoRuntimeOnly"].extendsFrom(configurations["runtimeOnly"])

sourceSets["test"].compileClasspath += demo.output
sourceSets["test"].runtimeClasspath += demo.output + demo.runtimeClasspath

tasks.named("build") { dependsOn("demoClasses") }

tasks.register<JavaExec>("runDemo") {
    group = "application"
    description = "Runs this adapter's demo order server on port 8080 (override with -Pport=...)."
    classpath = demo.runtimeClasspath
    mainClass.set("io.ltr8.tson.rest.javalin.demo.OrderServer")
    args = listOf(project.findProperty("port")?.toString() ?: "8080")
}

dependencies {
    // Javalin logs through slf4j; without a binding the demo starts but says nothing about itself. Declared
    // after the demo source set exists, which is what creates this configuration.
    "demoRuntimeOnly"("org.slf4j:slf4j-simple:2.0.17")
}

tasks.register("printDemoClasspath") {
    val cp = demo.runtimeClasspath
    doLast { println(cp.asPath) }
}
