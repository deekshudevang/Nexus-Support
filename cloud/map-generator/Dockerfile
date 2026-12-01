FROM debian:bookworm-slim

ENV DEBIAN_FRONTEND=noninteractive \
    PYTHONUNBUFFERED=1 \
    JAVACMD_OPTIONS="-Xmx2048m" \
    MAPS_DATA_DIR=/app/maps_data

RUN apt-get update && apt-get install -y --no-install-recommends \
    osmium-tool \
    osmosis \
    openjdk-17-jre-headless \
    python3 \
    python3-venv \
    curl \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# Non-root user matching backend uid/gid 1000
RUN useradd -m -u 1000 -s /bin/bash mapgen && \
    mkdir -p /home/mapgen/.openstreetmap/osmosis/plugins /app/maps_data/cache /app/maps_data/extracts && \
    curl -fsSL -o /home/mapgen/.openstreetmap/osmosis/plugins/mapsforge-map-writer.jar \
      https://repo1.maven.org/maven2/org/mapsforge/mapsforge-map-writer/0.20.0/mapsforge-map-writer-0.20.0-jar-with-dependencies.jar && \
    chown -R mapgen:mapgen /home/mapgen /app

WORKDIR /app
COPY --chown=mapgen:mapgen generator_server.py seed_extract.py cron_refresh.sh /app/
RUN chmod +x /app/cron_refresh.sh

USER mapgen
ENV HOME=/home/mapgen

EXPOSE 8090
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD curl -f http://127.0.0.1:8090/health || exit 1

CMD ["python3", "/app/generator_server.py"]
