# Run first: ./gradlew :apps:server:installDist :apps:web:wasmJsBrowserDistribution
# With no RUN steps, the Raspberry Pi image can be built on a regular computer without emulation.
FROM eclipse-temurin:21-jre
COPY apps/server/build/install/server /app
COPY apps/web/build/dist/wasmJs/productionExecutable /app/web
ENV DB_PATH=/data/gastos.db WEB_DIR=/app/web
USER 1000:1000
EXPOSE 8080
ENTRYPOINT ["/app/bin/server"]
