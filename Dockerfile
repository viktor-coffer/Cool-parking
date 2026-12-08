FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /workspace
COPY . .
RUN sh ./gradlew --no-daemon bootJar

FROM eclipse-temurin:25-jre-noble
WORKDIR /app
COPY --from=build /workspace/build/libs/cool-parking.jar app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
