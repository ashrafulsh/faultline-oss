ARG JRE_IMAGE
FROM ${JRE_IMAGE} AS layers
ARG SERVICE
WORKDIR /layers
COPY services/${SERVICE}/target/${SERVICE}.jar service.jar
RUN java -Djarmode=tools -jar service.jar extract --layers --launcher --destination extracted

FROM ${JRE_IMAGE}
RUN apk upgrade --no-cache
RUN addgroup -S -g 10001 faultline && adduser -S -D -H -u 10001 -G faultline faultline
WORKDIR /service
COPY --from=layers /layers/extracted/dependencies/ ./
COPY --from=layers /layers/extracted/spring-boot-loader/ ./
COPY --from=layers /layers/extracted/snapshot-dependencies/ ./
COPY --from=layers /layers/extracted/application/ ./
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+UseSerialGC", "-XX:+ExitOnOutOfMemoryError", "org.springframework.boot.loader.launch.JarLauncher"]
