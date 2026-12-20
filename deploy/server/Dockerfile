# Arc-Sim web app in a container (any machine with Docker; ARM64 and x86-64).
#   docker build -t arcsim -f deploy/server/Dockerfile .
#   docker run -d --name arcsim -p 127.0.0.1:8765:8765 -v arcsim-data:/srv/arcsim \
#     -e ARCSIM_ADDRESS=https://arcsim.dpdns.org --restart unless-stopped arcsim
#   docker exec -it arcsim java -jar /opt/arc-sim/ArcSim.jar password          (site password)
#   docker exec -it arcsim java -jar /opt/arc-sim/ArcSim.jar admin-password    (yours, for /admin)
# Then point a tunnel (cloudflared) or reverse proxy at 127.0.0.1:8765.
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends fontconfig fonts-dejavu-core && rm -rf /var/lib/apt/lists/*
WORKDIR /opt/arc-sim
COPY ArcSim.jar ./
COPY motors ./motors
COPY OpenRocket ./OpenRocket
ENV ARCSIM_HOME=/srv/arcsim
VOLUME /srv/arcsim
EXPOSE 8765
# First start: seed the data folder with the motor files and designs, then run the server on all interfaces
# (inside the container; publish the port to 127.0.0.1 only on the host).
CMD ["sh", "-c", "mkdir -p /srv/arcsim && [ -d /srv/arcsim/motors ] || cp -r /opt/arc-sim/motors /srv/arcsim/; [ -d /srv/arcsim/OpenRocket ] || cp -r /opt/arc-sim/OpenRocket /srv/arcsim/; exec java -XX:MaxRAMPercentage=70 -Djava.awt.headless=true -jar /opt/arc-sim/ArcSim.jar server 8765 --bind-all ${ARCSIM_ADDRESS:+--address $ARCSIM_ADDRESS}"]
