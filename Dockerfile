FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /build
COPY pom.xml .
COPY src src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:25-jre
LABEL org.opencontainers.image.source="https://github.com/wsoubar/fintech"
WORKDIR /app
RUN useradd --system --uid 10001 appuser
COPY --from=build /build/target/fintech-0.1.0-SNAPSHOT.jar /app/fintech.jar
USER appuser
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/fintech.jar"]
