# Multi-stage build: Maven never runs inside the published runtime container.
# Compila e empacota o backend na etapa de construção, separada do ambiente de execução.
FROM maven:3.10.2-eclipse-temurin-25-noble AS build
WORKDIR /workspace
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package

# Imagem final contém apenas o ambiente Java necessário para executar o JAR.
FROM eclipse-temurin:25-jre-noble
RUN groupadd --system --gid 10001 stockos && \
    useradd --system --uid 10001 --gid 10001 --home-dir /opt/stockos stockos
WORKDIR /opt/stockos
COPY --from=build --chown=10001:10001 /workspace/target/sistema-gerenciamento-1.0.0.jar app.jar
# Executa a aplicação com usuário sem privilégios de root.
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/stockos/app.jar"]
