# Packs the built app into an image. Build the jar first with: .\gradlew.bat bootJar

# JRE only: the jar is compiled on the host, so the image only needs to run it.
FROM eclipse-temurin:21-jre

WORKDIR /app

COPY build/libs/encore.jar app.jar

EXPOSE 8081

# List form, so Java itself receives the stop signal and shuts down cleanly.
# 75% of the container's memory limit goes to the Java heap; the rest is left for threads and the JVM.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
