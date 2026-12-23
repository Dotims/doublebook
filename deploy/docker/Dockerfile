# Runtime image for one service. Build the jar first: ./gradlew bootJar
FROM eclipse-temurin:25-jre-noble
RUN useradd --system --uid 10001 --no-create-home app \
 && mkdir -p /work/var/incident-drafts \
 && chown -R 10001 /work
WORKDIR /work
ARG JAR
COPY ${JAR} app.jar
USER 10001
# The JVM needs up to 200 MB next to its heap, and both have to fit into the limit of the container.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=40 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "app.jar"]
