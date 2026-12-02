#!/bin/bash
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y openjdk-17-jre-headless curl
install -d /opt/civic-atlas
cd /opt/civic-atlas
curl -fLsS --retry 4 -o atlas.war https://github.com/PHJ2000/civic-atlas/releases/download/v1.3.0/civic-atlas-1.3.0.war
echo '3e744b054f63c4b9c7977ec91ad7645ccf2efd105290a3279c1753d0460400aa  atlas.war' | sha256sum -c -
cat >/etc/systemd/system/civic-atlas.service <<'UNIT'
[Unit]
Description=Civic Atlas
After=network.target
[Service]
DynamicUser=yes
StateDirectory=civic-atlas
Environment=ATLAS_DATA=/var/lib/civic-atlas/atlas
ExecStart=/usr/bin/java -Xmx384m -jar /opt/civic-atlas/atlas.war
Restart=on-failure
PrivateTmp=yes
NoNewPrivileges=yes
[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now civic-atlas
