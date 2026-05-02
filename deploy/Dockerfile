# Stage 1: Build H5 frontend
FROM node:20-alpine AS frontend-builder
WORKDIR /app/nuonuo-h5
COPY nuonuo-h5/package*.json ./
RUN npm ci
COPY nuonuo-h5/ ./
RUN npm run build

# Stage 2: Build Spring Boot backend
FROM maven:3.9-eclipse-temurin-17 AS backend-builder
WORKDIR /app/nuonuo-server
COPY nuonuo-server/ ./
COPY --from=frontend-builder /app/nuonuo-h5/dist /app/nuonuo-server/nuonuo-bootstrap/src/main/resources/static
RUN mvn -B clean package -DskipTests

# Stage 3: Minimal non-root runtime
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
RUN addgroup -S nuonuo && adduser -S nuonuo -G nuonuo
USER nuonuo:nuonuo
COPY --from=backend-builder /app/nuonuo-server/nuonuo-bootstrap/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-Xms512m", "-Xmx1024m", "-XX:+UseG1GC", "-jar", "app.jar"]
