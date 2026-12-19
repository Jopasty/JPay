FROM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /build
COPY pom.xml .
COPY src src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre
RUN groupadd --system casino \
    && useradd --system --gid casino --no-create-home --shell /usr/sbin/nologin casino
WORKDIR /app
COPY --from=build /build/target/*.jar app.jar
USER casino
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "app.jar"]
