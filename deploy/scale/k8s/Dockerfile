FROM docker.xuanyuan.run/library/eclipse-temurin@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
WORKDIR /srv
COPY --chown=10001:10001 rerag-boot-0.1.0-SNAPSHOT.jar /srv/app.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/srv/app.jar"]
