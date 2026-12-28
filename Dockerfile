# Single-image deployment: three RaftDB node processes plus a small public
# gateway that listens on Render's $PORT.

FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

COPY backend/pom.xml backend/pom.xml
RUN cd backend && mvn -B -q dependency:go-offline

COPY backend/src backend/src
RUN cd backend && mvn -B -q package -DskipTests

COPY gateway/src gateway/src
RUN mkdir -p gateway-classes \
    && javac -d gateway-classes gateway/src/main/java/com/raftx/gateway/PublicGateway.java

FROM eclipse-temurin:17-jre-jammy

RUN useradd --system --create-home --uid 10001 --shell /usr/sbin/nologin raftx

WORKDIR /app
COPY --from=build /build/backend/target/raftdb-0.1.0.jar /app/raftdb-0.1.0.jar
COPY --from=build /build/gateway-classes /app/gateway-classes
COPY scripts/start-container.sh /app/start-container.sh

RUN chmod 0755 /app/start-container.sh \
    && mkdir -p /app/data /app/logs \
    && chown -R raftx:raftx /app

USER raftx
ENV PORT=10000
EXPOSE 10000

ENTRYPOINT ["/app/start-container.sh"]
