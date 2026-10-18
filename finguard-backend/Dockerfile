# ============================================================================
# FinGuard Backend - Java 21 / Spring Boot 3 Dockerfile
# Multi-stage build for production optimization
# ============================================================================

# Stage 1: Build
FROM maven:3.9.6-eclipse-temurin-21 AS build
WORKDIR /app

# Cache dependencies
COPY pom.xml .
RUN mvn dependency:go-offline -B -q

# Build application
COPY src ./src
RUN mvn package -B -DskipTests -q

# Stage 2: Runtime
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Create non-root user
RUN addgroup -S finguard && adduser -S finguard -G finguard

# Copy built jar
COPY --from=build /app/target/*.jar app.jar

# Health check
RUN apk add --no-cache curl

USER finguard

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]