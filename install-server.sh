#!/usr/bin/env bash
# Aura Points server installer - Linux and macOS. In an empty folder it sets up a new NeoForge or Fabric server;
# in a server's folder it updates Aura Points. Same as install.sh --server.
#
#   mkdir aura-server && cd aura-server
#   curl -fsSL https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/install-server.sh | bash
#
# Options: ... | bash -s -- --loader fabric --ram 6G --eula --yes --dir /srv/aura --autoupdate no
set -e
curl -fsSL https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/install.sh | bash -s -- --server "$@"
