# ---- build ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -q -B dependency:go-offline
COPY src src
RUN ./mvnw -q -B package -DskipTests

# ---- run ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 xray
COPY --from=build /app/target/spring-xray-*.jar app.jar
# Class data sharing: a training run records the classes Spring loads at startup, so a cold start after
# Render's free instance wakes up loads them from one file (measured: 3.1 s -> 1.7 s locally, more on 0.1 CPU).
RUN java -Djarmode=tools -jar app.jar extract --destination application \
 && rm app.jar \
 && java -XX:+UseSerialGC -XX:ArchiveClassesAtExit=application/app.jsa -Dspring.context.exit=onRefresh -jar application/app.jar \
 && chown -R xray application
USER xray
# Render's free instance has 512 MB: cap the heap, and restart cleanly instead of limping on after an OOM.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError -Xss512k -XX:SharedArchiveFile=application/app.jsa"
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar application/app.jar"]
