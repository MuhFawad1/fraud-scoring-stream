# The jar is built by Maven first (mvn package); it is architecture-independent and ONNX
# Runtime ships native libraries for linux x86_64 and aarch64, so one Dockerfile serves both.
FROM gcr.io/distroless/java25-debian13:nonroot@sha256:4618e7a1a1f5177222985347e1ffd503076f6be5837b89c8fd02800bd8551bde
LABEL org.opencontainers.image.source="https://github.com/MuhFawad1/fraud-scoring-stream" \
      org.opencontainers.image.description="Real-time card fraud scoring with Kafka Streams and ONNX Runtime" \
      org.opencontainers.image.licenses="MIT"
COPY target/fraud-scoring-stream-0.1.0.jar /app/app.jar
# /tmp is writable in distroless; on Kubernetes STATE_DIR points at a mounted volume instead.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError" STATE_DIR=/tmp/fraud-scoring
EXPOSE 9090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
