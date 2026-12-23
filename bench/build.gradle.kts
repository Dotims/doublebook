// Measures other ways to claim a seat against the one the core uses. It ships in no image.
plugins { application }

application {
  mainClass = "dev.doublebook.bench.Bench"
  applicationDefaultJvmArgs = listOf("-Xmx1g")
}

dependencies {
  implementation(project(":core"))
  implementation("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  implementation("org.springframework.boot:spring-boot-starter-flyway")
  implementation("org.testcontainers:testcontainers-postgresql")
  implementation("io.lettuce:lettuce-core")
  implementation("org.postgresql:postgresql")
  runtimeOnly("org.flywaydb:flyway-database-postgresql")
}
