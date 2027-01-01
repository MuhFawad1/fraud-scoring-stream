# The jar is built by Maven first (mvn package); it is architecture-independent and ONNX
# Runtime ships native libraries for linux x86_64 and aarch64, so one Dockerfile serves both.
FROM gcr.io/distroless/java25-debian13:nonroot@sha256:1824306a43ade0e23658a606e8b6bd4422778a5e5d437cfc7c4035dce32396ca
LABEL org.opencontainers.image.source="https://github.com/MuhFawad1/fraud-scoring-stream" \
      org.opencontainers.image.description="Real-time card fraud scoring with Kafka Streams and ONNX Runtime" \
      org.opencontainers.image.licenses="MIT"
COPY target/fraud-scoring-stream-0.1.0.jar /app/app.jar
# /tmp is writable in distroless; on Kubernetes STATE_DIR points at a mounted volume instead.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError" STATE_DIR=/tmp/fraud-scoring
EXPOSE 9090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
