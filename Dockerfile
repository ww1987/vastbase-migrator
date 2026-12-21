FROM eclipse-temurin:17-jre

WORKDIR /app

COPY target/vastbase-migrator-0.1.0-SNAPSHOT.jar /app/app/vastbase-migrator.jar
COPY lib /app/lib
COPY tools /app/tools

RUN mkdir -p /app/data /app/staging /app/reports

ENV TZ=Asia/Shanghai \
    SERVER_ADDRESS=0.0.0.0 \
    JAVA_OPTS="-Xms512m -Xmx2g -Dfile.encoding=UTF-8 -Duser.timezone=Asia/Shanghai"

EXPOSE 8080
STOPSIGNAL SIGTERM

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app/vastbase-migrator.jar \"$@\"", "--"]
