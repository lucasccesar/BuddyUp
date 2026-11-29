FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN sh ./mvnw -B -DskipTests dependency:go-offline
COPY src src
RUN sh ./mvnw -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd --system buddyup && useradd --system --gid buddyup buddyup
COPY --from=build --chown=buddyup:buddyup /build/target/buddyup-api-0.0.1-SNAPSHOT.jar app.jar
USER buddyup
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
