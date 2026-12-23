# Runtime image for a program without Spring. Build it first: ./gradlew :attacker:installDist
FROM eclipse-temurin:25-jre-noble
RUN useradd --system --uid 10001 --no-create-home app \
 && mkdir -p /work/ledger \
 && chown -R 10001 /work
WORKDIR /work
ARG APP
COPY ${APP}/build/install/${APP} /opt/app
RUN ln -s "${APP}" /opt/app/bin/run
USER 10001
# The JVM needs up to 200 MB next to its heap, and both have to fit into the limit of the container.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=40 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["/opt/app/bin/run"]
