# Build with the Gradle wrapper (Gradle 8.5), the same as local and CI builds, so the image does not
# depend on the Gradle version of a base image. The build includes the :identity module.
FROM eclipse-temurin:17-jdk as build

WORKDIR /home/gradle/src
COPY . /home/gradle/src

#RUN ./gradlew build -x test
# gradlew may have CRLF line endings when the context comes from a Windows checkout
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew && ./gradlew build --no-daemon


# TODO: check slim version of eclipse-temurin:17 and update it here
FROM eclipse-temurin:17
RUN mkdir /usr/src/app
COPY --from=build /home/gradle/src/build/libs/*SNAPSHOT.war /usr/src/app/app.war
USER root

EXPOSE 9090
RUN apt-get update
RUN apt-get -y upgrade
RUN apt-get install curl

CMD ["java", "-jar", "/usr/src/app/app.war"]
