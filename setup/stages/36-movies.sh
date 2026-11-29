#!/usr/bin/env bash
# Movies & TV: the bridge service that plays approved Plex, Jellyfin and Netflix titles on the
# chosen TV (the Movies Android app itself is built and installed by stage 35).
set -euo pipefail

# Pillow: Netflix posters are made from Netflix's wide title art. ffmpeg: the
# bridge measures each Plex title's loudness as it streams (to even it out).
DEBIAN_FRONTEND=noninteractive apt-get -y install python3-pil python3-venv >/dev/null
DEBIAN_FRONTEND=noninteractive apt-get -y install --no-install-recommends ffmpeg >/dev/null

# Dance app: yt-dlp lists the Danny Go! channel's songs (titles, lengths; no
# downloads). Its own venv, kept current weekly: YouTube changes often.
[[ -x /opt/kidsos-ytdlp/bin/yt-dlp ]] || python3 -m venv /opt/kidsos-ytdlp
/opt/kidsos-ytdlp/bin/pip install -q -U yt-dlp
cat > /etc/systemd/system/kidsos-ytdlp-update.service <<'EOF'
[Unit]
Description=Kids OS: update yt-dlp (Dance app song list)
After=network-online.target
Wants=network-online.target

[Service]
Type=oneshot
ExecStart=/opt/kidsos-ytdlp/bin/pip install -q -U yt-dlp
EOF
cat > /etc/systemd/system/kidsos-ytdlp-update.timer <<'EOF'
[Unit]
Description=Kids OS: update yt-dlp weekly

[Timer]
OnCalendar=weekly
Persistent=true
RandomizedDelaySec=1h

[Install]
WantedBy=timers.target
EOF
systemctl daemon-reload
systemctl enable --now kidsos-ytdlp-update.timer

# Plex on an LG TV goes over AirPlay (tablet-airplay, run by the bridge). Pinned:
# tablet-airplay patches pyatv internals, and srptools 2.0 breaks pyatv's pairing.
[[ -x /opt/kidsos-airplay/bin/python3 ]] || python3 -m venv /opt/kidsos-airplay
/opt/kidsos-airplay/bin/pip install -q "pyatv==0.18.0" "srptools==1.0.1"
install -m 755 "$TABLET_DIR/files/tablet-airplay" /usr/local/sbin/tablet-airplay

# The other TV kinds (built, not yet tried on real ones): tablet-cast (Google TV /
# Android TV, Chromecast and Vizio: Cast, the Android TV remote protocol,
# SmartCast) in its own pinned venv, and adb for a Fire TV.
[[ -x /opt/kidsos-cast/bin/python3 ]] || python3 -m venv /opt/kidsos-cast
/opt/kidsos-cast/bin/pip install -q "pychromecast==14.1.1" "androidtvremote2==0.3.2"
install -m 755 "$TABLET_DIR/files/tablet-cast" /usr/local/sbin/tablet-cast
DEBIAN_FRONTEND=noninteractive apt-get -y install --no-install-recommends adb >/dev/null

id tablet-movies &>/dev/null || adduser --system --group --home /var/lib/tablet-movies --no-create-home tablet-movies
install -d -m 700 -o tablet-movies -g tablet-movies /var/lib/tablet-movies
install -m 755 "$TABLET_DIR/files/tablet-movies-bridge" /usr/local/sbin/tablet-movies-bridge
# The parents' web portal (http://<hostname>.local:8766/): pause movie time, edit the list.
install -D -m 644 "$TABLET_DIR/files/movies-portal.html" /usr/local/share/tablet-os/movies-portal.html

cat > /etc/systemd/system/tablet-movies-bridge.service <<EOF
[Unit]
Description=Kids OS Movies bridge (Plex to Roku TV)
After=network-online.target
Wants=network-online.target

[Service]
User=tablet-movies
Environment=PARENT_USER=$PARENT_USER
ExecStart=/usr/local/sbin/tablet-movies-bridge
Restart=always
RestartSec=3
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
ReadWritePaths=/var/lib/tablet-movies
PrivateTmp=yes

[Install]
WantedBy=multi-user.target
EOF
# The portal's kid-volume slider: the bridge (no privileges) drops a request
# file, and this root helper passes it to Tablet Home inside Android.
install -m 755 "$TABLET_DIR/files/tablet-volume" /usr/local/sbin/tablet-volume
cat > /etc/systemd/system/tablet-volume.path <<'EOF'
[Unit]
Description=Kids OS kid volume requests from the web portal

[Path]
PathChanged=/var/lib/tablet-movies/volume-request

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/tablet-volume.service <<'EOF'
[Unit]
Description=Kids OS kid volume from the web portal

[Service]
Type=oneshot
ExecStart=/usr/local/sbin/tablet-volume --request
EOF

# The portal's carousel editor (Lists > Apps): the same way, to Tablet Home's
# AppsReceiver (and pm uninstall for an app the parent removes).
install -m 755 "$TABLET_DIR/files/tablet-apps" /usr/local/sbin/tablet-apps
cat > /etc/systemd/system/tablet-apps.path <<'EOF'
[Unit]
Description=Kids OS carousel editor requests from the web portal

[Path]
PathChanged=/var/lib/tablet-movies/apps-request

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/tablet-apps.service <<'EOF'
[Unit]
Description=Kids OS carousel editor from the web portal

[Service]
Type=oneshot
ExecStart=/usr/local/sbin/tablet-apps --request
EOF

# The portal's time zone (Settings): the same way, to timedatectl.
install -m 755 "$TABLET_DIR/files/tablet-timezone" /usr/local/sbin/tablet-timezone
cat > /etc/systemd/system/tablet-timezone.path <<'EOF'
[Unit]
Description=Kids OS time zone requests from the web portal

[Path]
PathChanged=/var/lib/tablet-movies/timezone-request

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/tablet-timezone.service <<'EOF'
[Unit]
Description=Kids OS time zone from the web portal

[Service]
Type=oneshot
ExecStart=/usr/local/sbin/tablet-timezone --request
EOF

# An app found Android broken (a hung video decoder): the bridge drops a
# request, this root helper restarts Android's decoder services ("media") or,
# if that didn't help, the kid's whole Android ("restart", at most once per
# 10 min; the app has said "Oops! A system restart is needed to fix <app>").
install -m 755 "$TABLET_DIR/files/tablet-android-restart" /usr/local/sbin/tablet-android-restart
cat > /etc/systemd/system/tablet-android-restart.path <<'EOF'
[Unit]
Description=Kids OS Android restart requests from the kid's apps

[Path]
PathChanged=/var/lib/tablet-movies/android-restart-request

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/tablet-android-restart.service <<EOF
[Unit]
Description=Kids OS: fix the kid's Android for an app (decoder services or a restart)

[Service]
Type=oneshot
Environment=KID_USER=$KID_USER
ExecStart=/usr/local/sbin/tablet-android-restart --request
EOF

# Restart / Shut down on the parents' web page: the bridge drops a request,
# this root helper waits for a running update to finish, then reboots or
# powers off.
install -m 755 "$TABLET_DIR/files/tablet-power" /usr/local/sbin/tablet-power
cat > /etc/systemd/system/tablet-power.path <<'EOF'
[Unit]
Description=Kids OS restart / shut down requests from the web portal

[Path]
PathChanged=/var/lib/tablet-movies/power-request

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/tablet-power.service <<'EOF'
[Unit]
Description=Kids OS restart / shut down from the web portal

[Service]
Type=oneshot
TimeoutStartSec=25min
ExecStart=/usr/local/sbin/tablet-power --request
EOF

systemctl daemon-reload
systemctl enable --now tablet-volume.path tablet-apps.path tablet-timezone.path tablet-android-restart.path tablet-power.path
systemctl enable tablet-movies-bridge.service
systemctl restart tablet-movies-bridge.service
