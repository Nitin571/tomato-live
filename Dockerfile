FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package && java -Djarmode=tools -jar target/tomato-live.jar extract --destination app

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/app/ ./
# Practice start: Java records the classes it loads, and the real start then reads them from this file. Needs no database.
RUN java -XX:ArchiveClassesAtExit=app.jsa -Dspring.context.exit=onRefresh -Dspring.flyway.enabled=false -jar tomato-live.jar >/tmp/cds.log 2>&1 \
 || { cat /tmp/cds.log; exit 1; }; \
 test -s app.jsa && rm /tmp/cds.log && useradd --system tomato
USER tomato
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:SharedArchiveFile=app.jsa -Xlog:cds=off -Xlog:cds+dynamic=off -XX:MaxRAMPercentage=50 -XX:+UseSerialGC -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=64m -Xss512k"
ENTRYPOINT ["java", "-jar", "tomato-live.jar"]
