#!/usr/bin/env bash
# Run on the Oracle Always Free VM (Oracle Linux / Ubuntu) after cloning the repo.
set -euo pipefail

APP_DIR="${HOME}/trading-agent"
BACKEND="${APP_DIR}/backend"

echo "==> Installing Java 21"
if command -v dnf >/dev/null 2>&1; then
  sudo dnf install -y java-21-openjdk-headless git
elif command -v apt-get >/dev/null 2>&1; then
  sudo apt-get update
  sudo apt-get install -y openjdk-21-jre-headless git
else
  echo "Unsupported package manager" >&2
  exit 1
fi

echo "==> Building bootJar"
cd "${BACKEND}"
chmod +x ./gradlew
./gradlew bootJar --no-daemon
JAR="$(ls -1 build/libs/*.jar | head -n 1)"
cp -f "${JAR}" "${BACKEND}/app.jar"

if [[ ! -f "${BACKEND}/.env" ]]; then
  cat > "${BACKEND}/.env" <<'EOF'
ETORO_DEMO_API_KEY=INCOLLA_QUI_LA_API_KEY
ETORO_DEMO_USER_KEY=INCOLLA_QUI_LA_USER_KEY
EOF
  chmod 600 "${BACKEND}/.env"
  echo "Created ${BACKEND}/.env — edit keys before starting the service."
fi

echo "==> Installing systemd unit"
sudo cp "${APP_DIR}/infra/oracle/trading-agent.service" /etc/systemd/system/trading-agent.service
sudo sed -i "s|/home/opc/trading-agent|${APP_DIR}|g" /etc/systemd/system/trading-agent.service
sudo sed -i "s|User=opc|User=${USER}|g" /etc/systemd/system/trading-agent.service
sudo systemctl daemon-reload
sudo systemctl enable trading-agent.service

echo "==> Opening OS firewall for 8080 (if firewalld present)"
if command -v firewall-cmd >/dev/null 2>&1; then
  sudo firewall-cmd --permanent --add-port=8080/tcp || true
  sudo firewall-cmd --reload || true
fi

echo "Done. Next:"
echo "  1) nano ${BACKEND}/.env   # put Demo keys"
echo "  2) sudo systemctl start trading-agent"
echo "  3) In Oracle Console: Security List / NSG allow TCP 8080 from your IP (or 0.0.0.0/0 for Demo)"
echo "  4) Open http://PUBLIC_IP:8080/"
