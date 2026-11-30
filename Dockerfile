
# ==========================================
# STAGE 1: BUILD APPLICATION
# ==========================================
FROM eclipse-temurin:25-jdk-noble AS build

WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends maven \
    && rm -rf /var/lib/apt/lists/*

COPY pom.xml .

RUN mvn -B dependency:go-offline

COPY src ./src

RUN mvn -B clean package -DskipTests

# ==========================================
# STAGE 2: RUN APPLICATION
# ==========================================
FROM eclipse-temurin:25-jre-noble

WORKDIR /app

# Install OCR and native runtime dependencies
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
       tesseract-ocr \
       tesseract-ocr-eng \
       libgomp1 \
       libstdc++6 \
       fontconfig \
       fonts-dejavu-core \
    && rm -rf /var/lib/apt/lists/*

# Copy compiled Spring Boot application
COPY --from=build /app/target/knowledge-ai-0.0.1-SNAPSHOT.jar app.jar

# Production environment
ENV SERVER_ADDRESS=0.0.0.0
ENV PORT=8080
ENV TESSERACT_PATH=/usr/bin/tesseract
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65.0 -Djava.awt.headless=true"

EXPOSE 8080

# Start application
ENTRYPOINT ["sh", "-c", "exec java -jar app.jar --server.port=${PORT}"]
