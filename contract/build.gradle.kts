// Holds real answers against docs/openapi.yaml. Only the tests of the other modules use it.
dependencies { implementation("com.networknt:json-schema-validator:3.0.9") }

tasks.processResources { from(rootProject.file("docs/openapi.yaml")) }
