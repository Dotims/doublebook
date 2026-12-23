# The attack kit. Build it first: ./gradlew :attacker:installDist
FROM eclipse-temurin:25-jre-noble
RUN useradd --system --uid 10001 --no-create-home app
COPY attacker/build/install/attacker /opt/attacker
USER 10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["/opt/attacker/bin/attacker"]
CMD ["all"]
