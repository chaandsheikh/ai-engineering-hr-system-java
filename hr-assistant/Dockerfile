# Stage 1: build the jar with the Maven wrapper.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -q -DskipTests package

# Stage 2: run it, as a normal user.
FROM eclipse-temurin:25-jre
# tesseract-ocr: local OCR for scanned pages of policy documents.
RUN apt-get update && apt-get install -y --no-install-recommends curl tesseract-ocr \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --uid 10001 assistant \
    && mkdir -p /models /policy-files && chown assistant:assistant /models /policy-files
WORKDIR /app
COPY --from=build /build/target/hr-assistant-*.jar app.jar
COPY db/enable_pgvector.sql /app/db/enable_pgvector.sql
USER assistant
EXPOSE 8100
HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
  CMD curl -fs http://127.0.0.1:8100/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "app.jar"]
