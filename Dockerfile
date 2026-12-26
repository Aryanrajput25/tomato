FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -q dependency:go-offline
COPY src ./src
RUN mvn -q -DskipTests package
# Avoid nested-jar class loading overhead on small CPU plans. No training DB or secrets.
RUN java -Djarmode=tools -jar target/tomato-1.0.0.jar extract --destination extracted
FROM eclipse-temurin:17-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* && useradd --system --uid 10001 tomato
WORKDIR /app
COPY --from=build /build/extracted/ ./
USER tomato
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75","-jar","tomato-1.0.0.jar"]
