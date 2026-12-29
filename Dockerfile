# Build stage
FROM maven:3.9.6-eclipse-temurin-21-alpine AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
# maven.test.skip leaves the tests uncompiled too: CI compiles and runs them in its own job.
RUN mvn -B -q package -Dmaven.test.skip=true \
 && java -Djarmode=tools -jar target/*.jar extract --destination target/extracted \
 && mv target/extracted/*.jar target/extracted/app.jar

# Run stage
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Morocco went back to GMT for good on 2026-09-20. Time-zone rules older than 2026c still say GMT+1,
# which puts reminders, opening hours and "today" an hour off, so such a Java does not ship.
RUN v=$(java -XshowSettings:locale -version 2>&1 | sed -n 's/.*tzdata version = //p'); \
    expr "$v" ">=" 2026c > /dev/null || { echo "Java's time-zone rules are ${v:-unknown}; 2026c or later is needed"; exit 1; }

# Run as a non-root user (audit M7). The jars are copied read-only and owned by
# root; the app never needs to write to the image filesystem.
RUN addgroup -S app && adduser -S -G app app
# PDF/Excel export: fontconfig and freetype are what the JDK's AWT classes load
# even in headless mode; the PDF fonts themselves ship inside the jar.
RUN apk add --no-cache fontconfig freetype ttf-dejavu
# The one writable path: uploaded files. A named volume mounted here inherits
# this ownership the first time it is created.
RUN mkdir -p /data/files && chown app:app /data/files

# The app unpacked: its libraries as plain jars beside a small app.jar. Java reads
# them without unzipping a jar inside a jar, and the libraries are a layer of their
# own that a code change leaves alone.
COPY --from=build /app/target/extracted/lib ./lib
COPY --from=build /app/target/extracted/app.jar ./app.jar

# Class data sharing: start the app once here, up to the point where it would begin
# serving, and keep the classes it loaded in app.jsa. The server then maps them
# instead of reading and checking some 25,000 classes on its single core, which was
# most of a two-minute start. No database is reached: migrations, schema checks and
# connection metadata are off for this run, and the secrets are throwaway values
# that exist only in this command. If the archive ever stops matching (another JVM,
# another jar), Java ignores it and starts the slow way.
RUN SPRING_PROFILES_ACTIVE=prod \
    JWT_SECRET=image-build-only-never-used-0123456789abcdef \
    FRONTEND_URL=http://localhost CORS_ALLOWED_ORIGINS=http://localhost \
    java -XX:ArchiveClassesAtExit=app.jsa -XX:TieredStopAtLevel=1 -Dspring.context.exit=onRefresh \
      -Dspring.flyway.enabled=false \
      -Dspring.jpa.hibernate.ddl-auto=none \
      -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
      -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
      -jar app.jar > /tmp/cds.log 2>&1 \
    || { cat /tmp/cds.log; exit 1; }; \
    test -s app.jsa || { cat /tmp/cds.log; exit 1; }; \
    rm /tmp/cds.log
USER app

EXPOSE 8080

# Container-level health for `docker run` (compose/Traefik define their own).
HEALTHCHECK --interval=15s --timeout=5s --start-period=180s --start-interval=3s --retries=5 \
    CMD wget --no-verbose --tries=1 --spider http://127.0.0.1:8080/api/v1/actuator/health || exit 1

# TieredStopAtLevel=1: the fast compiler only. The server has one core, and the optimising
# compiler competed for it with the start itself (17.6 s against 10.0 s, measured on one core).
ENTRYPOINT ["java", "-XX:SharedArchiveFile=/app/app.jsa", "-XX:TieredStopAtLevel=1", "-jar", "app.jar"]
