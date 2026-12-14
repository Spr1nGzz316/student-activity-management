#!/bin/bash
set -eu
cd /opt/activity
ip="${1:?IP required}"
test -s https.ready
certbot=/opt/activity-certbot/bin/certbot
"$certbot" certonly --non-interactive --agree-tos --register-unsafely-without-email --preferred-profile shortlived --webroot --webroot-path /opt/activity/acme --ip-address "$ip" --cert-name activity-ip --keep-until-expiring
install -m 755 reload-tls.sh /usr/local/sbin/activity-reload-tls
RENEWED_LINEAGE=/etc/letsencrypt/live/activity-ip /usr/local/sbin/activity-reload-tls
cat >/etc/systemd/system/activity-renew.service <<'EOF'
[Unit]
Description=Renew the activity site IP certificate
After=network-online.target docker.service
Wants=network-online.target
[Service]
Type=oneshot
ExecStart=/opt/activity-certbot/bin/certbot renew --quiet --cert-name activity-ip --deploy-hook /usr/local/sbin/activity-reload-tls
EOF
cat >/etc/systemd/system/activity-renew.timer <<'EOF'
[Unit]
Description=Check the activity site certificate twice a day
[Timer]
OnCalendar=*-*-* 02,14:15:00
RandomizedDelaySec=1800
Persistent=true
[Install]
WantedBy=timers.target
EOF
systemctl daemon-reload
systemctl enable --now activity-renew.timer
systemctl list-timers activity-renew.timer --no-pager
openssl x509 -in tls/fullchain.pem -noout -issuer -dates -ext subjectAltName
