FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/agencia-1.0.0.jar /app/agencia.jar
ENV DATA_DIR=/dados
VOLUME /dados
EXPOSE 4000
CMD ["java", "-jar", "/app/agencia.jar"]
