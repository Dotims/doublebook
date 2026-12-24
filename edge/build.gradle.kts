plugins { id("org.springframework.boot") }

// The built front end, if there is one. "make build" always makes it first.
val site = rootProject.layout.projectDirectory.dir("web/dist")

tasks.processResources {
  from(rootProject.file("docs/openapi.yaml"))
  from(site) { into("static") }
  from(site) {
    include("index.html")
    into("static/error")
    rename { "404.html" }
  }
}

dependencies {
  implementation("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-actuator")
  implementation("org.apache.kafka:kafka-clients")

  testImplementation(project(":contract"))
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.testcontainers:testcontainers-kafka")
}
