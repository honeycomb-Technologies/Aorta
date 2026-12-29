#!/usr/bin/env python3
import argparse
import collections
import hashlib
import http.server
import json
import os
import shutil
import socket
import socketserver
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ANDROID_DIR = os.path.join(REPO_ROOT, "android")
APK_PATH = os.path.join(ANDROID_DIR, "AortaNode.apk")
SANDBOX_ROOT = os.path.join(ANDROID_DIR, ".preview-state")
NODE_BIN_PATH = os.path.join(REPO_ROOT, ".local-preview", "aorta")

NETWORKS = {
    "preview": {
        "slug": "preview",
        "label": "Preview",
        "magic": 2,
        "host_port": 9120,
        "sandbox_port": 19220,
        "local_dir": os.path.join(REPO_ROOT, ".local-preview"),
        "approx_disk": "740 MB",
    },
    "preprod": {
        "slug": "preprod",
        "label": "Preprod",
        "magic": 1,
        "host_port": 9121,
        "sandbox_port": 19221,
        "local_dir": os.path.join(REPO_ROOT, ".local-preprod"),
        "approx_disk": "1.2 GB",
    },
    "mainnet": {
        "slug": "mainnet",
        "label": "Mainnet",
        "magic": 764824073,
        "host_port": 9122,
        "sandbox_port": 19222,
        "local_dir": os.path.join(REPO_ROOT, ".local-mainnet"),
        "approx_disk": "2.4 GB",
    },
}

PROXY_EXACT = {
    "/dashboard",
    "/dashboard/partial",
    "/api/status",
    "/api/schedule",
    "/metrics",
    "/healthz",
    "/readyz",
}

PROXY_PREFIXES = ("/api/block/", "/api/tx/")

INDEX_HTML = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>Aorta Android Preview</title>
<style>
:root {
  --bg: #050505;
  --ground: #0a0a0a;
  --surface: #111111;
  --raised: #161616;
  --border: #222222;
  --border-strong: #333333;
  --ink: #f2f2f2;
  --muted: #9a9a9a;
  --blood: #dc1f3a;
  --blood-soft: rgba(220, 31, 58, 0.16);
  --warn: #e5a93c;
  --font: -apple-system, BlinkMacSystemFont, "Inter", "Segoe UI", Roboto, sans-serif;
}
* { box-sizing: border-box; }
html, body {
  margin: 0;
  padding: 0;
  min-height: 100%;
  background: var(--bg);
  color: var(--ink);
  font-family: var(--font);
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}
.stage {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 16px;
}
.toolbar {
  width: 412px;
  max-width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.toolbar-label {
  color: var(--muted);
  font-size: 12px;
}
.phone {
  width: 412px;
  max-width: 100%;
  height: 892px;
  max-height: calc(100vh - 64px);
  background: var(--ground);
  border: 1px solid var(--border-strong);
  border-radius: 30px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  box-shadow: 0 24px 80px rgba(0, 0, 0, 0.65);
}
body.fullscreen .stage { padding: 0; gap: 0; }
body.fullscreen .toolbar {
  position: fixed;
  right: 12px;
  bottom: 12px;
  width: auto;
  z-index: 50;
}
body.fullscreen .toolbar-label { display: none; }
body.fullscreen .phone {
  width: 100vw;
  height: 100vh;
  max-height: 100vh;
  border-radius: 0;
  border: none;
}
.statusbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 18px 4px 18px;
  font-size: 11px;
  color: var(--muted);
  background: var(--ground);
}
.accent-line {
  height: 2px;
  background: var(--blood);
  width: 100%;
}
.notif {
  margin: 8px 12px 0 12px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--surface);
  border: 1px solid var(--border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11px;
}
.notif-title { color: var(--ink); font-weight: 500; }
.notif-sub { color: var(--muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.app-hdr {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px 8px 12px;
}
.brand {
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.02em;
}
.pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11px;
  background: var(--raised);
  border: 1px solid var(--border-strong);
  color: var(--ink);
  white-space: nowrap;
}
.pill.live { border-color: var(--blood); background: var(--blood-soft); }
.pill.sync { border-color: var(--warn); }
.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--muted);
}
.pill.live .dot { background: var(--blood); }
.pill.sync .dot { background: var(--warn); }
.spacer { flex: 1; }
button, .link-btn {
  font-family: inherit;
  font-size: 12px;
  color: var(--ink);
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 7px 10px;
  cursor: pointer;
  text-decoration: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}
button:hover, .link-btn:hover { border-color: var(--border-strong); background: var(--raised); }
button.active-net { background: var(--blood); border-color: var(--blood); color: var(--ink); font-weight: 600; }
button.active-tab { background: var(--raised); border-color: var(--border-strong); color: var(--ink); font-weight: 500; }
button.inactive-tab { background: var(--ground); color: var(--muted); }
button.primary { background: var(--blood); border-color: var(--blood); font-weight: 600; }
.seg-row {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
  padding: 0 12px 8px 12px;
}
.divider { height: 1px; background: var(--border); width: 100%; }
.content {
  position: relative;
  flex: 1;
  min-height: 0;
  background: var(--ground);
}
.pane {
  position: absolute;
  inset: 0;
  overflow: auto;
  display: none;
}
.pane.active { display: block; }
#dash-frame {
  width: 100%;
  height: 100%;
  border: none;
  background: var(--ground);
}
.pad { padding: 12px; display: flex; flex-direction: column; gap: 10px; }
.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.card h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}
.muted { color: var(--muted); font-size: 12px; }
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11px;
  line-height: 1.45;
  white-space: pre-wrap;
  word-break: break-word;
}
.net-stat {
  display: grid;
  grid-template-columns: 74px 1fr auto;
  gap: 8px;
  align-items: center;
  padding: 4px 0;
  border-bottom: 1px solid #181818;
  font-size: 12px;
}
.net-stat:last-child { border-bottom: none; }
.chk-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--ink);
  cursor: pointer;
}
.chk-row input { accent-color: var(--blood); }
.btn-row { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.logs-box {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 10px;
  min-height: 360px;
  max-height: 540px;
  overflow: auto;
}
.cmd-box {
  background: var(--ground);
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 8px;
}
.toast {
  color: var(--blood);
  font-size: 12px;
  min-height: 16px;
}
.gesture-bar {
  height: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--ground);
}
.gesture-pill {
  width: 110px;
  height: 4px;
  border-radius: 999px;
  background: #333333;
}
</style>
</head>
<body>
<div class="stage">
  <div class="toolbar">
    <span class="toolbar-label">Aorta Android phone preview (read-only live nodes)</span>
    <button id="layout-btn" type="button">Fullscreen</button>
  </div>
  <main class="phone" aria-label="Aorta Android app preview">
    <div class="statusbar">
      <span id="clock-txt">12:00</span>
      <span>ARM64 · API 35 · 5G</span>
    </div>
    <div class="accent-line"></div>
    <div class="notif">
      <div style="min-width:0">
        <div class="notif-title" id="notif-title">Aorta Node</div>
        <div class="notif-sub" id="notif-sub">Connecting to preview node...</div>
      </div>
      <span class="muted">FGS</span>
    </div>
    <div class="app-hdr">
      <span class="brand">Aorta</span>
      <span class="pill" id="status-pill"><span class="dot"></span><span id="status-txt">Loading</span></span>
      <span class="spacer"></span>
      <button id="refresh-btn" type="button">Refresh</button>
    </div>
    <div class="seg-row" role="group" aria-label="Network selector">
      <button type="button" data-net="preview">Preview</button>
      <button type="button" data-net="preprod">Preprod</button>
      <button type="button" data-net="mainnet">Mainnet</button>
    </div>
    <div class="seg-row" role="tablist" aria-label="App tabs">
      <button type="button" data-tab="dashboard">Dashboard</button>
      <button type="button" data-tab="logs">Logs</button>
      <button type="button" data-tab="maintenance">Maintenance</button>
    </div>
    <div class="divider"></div>
    <div class="content">
      <section class="pane active" id="pane-dashboard">
        <iframe id="dash-frame" title="Aorta live node dashboard" src="/node-dashboard"></iframe>
      </section>
      <section class="pane" id="pane-logs">
        <div class="pad">
          <div class="btn-row">
            <button id="copy-logs-btn" type="button">Copy Logs</button>
            <button id="clear-logs-btn" type="button">Clear Logs</button>
          </div>
          <div class="logs-box mono" id="logs-box">Waiting for events...</div>
          <div class="toast" id="logs-toast"></div>
        </div>
      </section>
      <section class="pane" id="pane-maintenance">
        <div class="pad">
          <div class="card">
            <h3>Networks and disk usage</h3>
            <div id="net-stats-list"></div>
          </div>
          <div class="card">
            <h3>Runtime options</h3>
            <label class="chk-row"><input id="chk-validate" type="checkbox">Validate ChainDB on next start (--validate-db)</label>
            <label class="chk-row"><input id="chk-inbound" type="checkbox">Accept inbound P2P connections on port 3001</label>
            <div class="muted" id="sandbox-note"></div>
            <div class="btn-row">
              <button id="sandbox-start-btn" type="button">Start Sandbox</button>
              <button id="sandbox-stop-btn" type="button">Stop Sandbox</button>
            </div>
          </div>
          <div class="card">
            <h3>Power and battery</h3>
            <div class="btn-row" style="grid-template-columns:repeat(2,1fr)" role="group" aria-label="Power profile">
              <button type="button" data-power="burst">5G Burst</button>
              <button type="button" data-power="eco">Eco</button>
              <button type="button" data-power="balanced">Balanced</button>
              <button type="button" data-power="performance">Performance</button>
            </div>
            <div class="muted" id="power-summary">Sync tip then close all sockets · 30m OS job · Near-zero 5G idle</div>
            <label class="chk-row"><input id="chk-unmetered" type="checkbox">Wi-Fi / unmetered network only (pause on cellular)</label>
            <label class="chk-row"><input id="chk-low-battery" type="checkbox">Auto-stop below 15% battery when unplugged</label>
          </div>
          <div class="card">
            <h3>Install APK on phone</h3>
            <div class="muted" id="apk-meta">Checking android/AortaNode.apk...</div>
            <a class="link-btn primary" id="apk-download" href="/download/AortaNode.apk">Download AortaNode.apk</a>
            <div class="cmd-box mono" id="adb-cmd">adb install -r android/AortaNode.apk</div>
            <button id="copy-adb-btn" type="button">Copy adb command</button>
            <div class="toast" id="maint-toast"></div>
          </div>
        </div>
      </section>
    </div>
    <div class="gesture-bar"><div class="gesture-pill"></div></div>
  </main>
</div>
<script>
(function() {
  var state = null;
  var activeTab = 'dashboard';
  var lastLoadedNet = '';
  var lastLoadedUp = false;

  function fmtBytes(b) {
    if (!b || b <= 0) return '0 B';
    if (b >= 1073741824) return (b / 1073741824).toFixed(2) + ' GiB';
    if (b >= 1048576) return (b / 1048576).toFixed(1) + ' MiB';
    if (b >= 1024) return Math.round(b / 1024) + ' KiB';
    return b + ' B';
  }

  function updateClock() {
    var d = new Date();
    var hh = String(d.getHours()).padStart(2, '0');
    var mm = String(d.getMinutes()).padStart(2, '0');
    document.getElementById('clock-txt').textContent = hh + ':' + mm;
  }

  function setTab(tab) {
    activeTab = tab;
    document.querySelectorAll('[data-tab]').forEach(function(btn) {
      btn.className = btn.getAttribute('data-tab') === tab ? 'active-tab' : 'inactive-tab';
    });
    document.querySelectorAll('.pane').forEach(function(p) {
      p.classList.toggle('active', p.id === 'pane-' + tab);
    });
  }

  function render(s) {
    state = s;
    document.querySelectorAll('[data-net]').forEach(function(btn) {
      btn.className = btn.getAttribute('data-net') === s.active_network ? 'active-net' : '';
    });
    var activeInfo = s.networks[s.active_network];
    var pill = document.getElementById('status-pill');
    var statusTxt = document.getElementById('status-txt');
    var notifTitle = document.getElementById('notif-title');
    var notifSub = document.getElementById('notif-sub');
    if (activeInfo && activeInfo.reachable) {
      var syncing = activeInfo.status && activeInfo.status.syncing === 1;
      pill.className = syncing ? 'pill sync' : 'pill live';
      statusTxt.textContent = activeInfo.label + ' · ' + (syncing ? 'Syncing' : 'Following tip');
      var bno = activeInfo.status ? activeInfo.status.block_num : 0;
      var peers = activeInfo.status ? activeInfo.status.connected_peers : 0;
      var source = activeInfo.mode === 'sandbox' ? 'sandbox' : 'live :' + activeInfo.port;
      notifTitle.textContent = 'Aorta ' + activeInfo.label + ' (' + source + ')';
      notifSub.textContent = 'Block #' + bno.toLocaleString() + ' | ' + peers + ' peers | Epoch ' + (activeInfo.status ? activeInfo.status.epoch_num : 0);
    } else {
      pill.className = 'pill';
      statusTxt.textContent = (activeInfo ? activeInfo.label : s.active_network) + ' · Offline';
      notifTitle.textContent = 'Aorta ' + (activeInfo ? activeInfo.label : s.active_network);
      notifSub.textContent = 'No live listener detected on host port';
    }

    var isUp = !!(activeInfo && activeInfo.reachable);
    if (s.active_network !== lastLoadedNet || isUp !== lastLoadedUp) {
      lastLoadedNet = s.active_network;
      lastLoadedUp = isUp;
      document.getElementById('dash-frame').src = '/node-dashboard?net=' + encodeURIComponent(s.active_network) + '&t=' + Date.now();
    }

    var logsBox = document.getElementById('logs-box');
    logsBox.textContent = s.logs && s.logs.length ? s.logs.join('\\n') : 'No events recorded yet.';

    var list = document.getElementById('net-stats-list');
    list.innerHTML = '';
    ['preview', 'preprod', 'mainnet'].forEach(function(slug) {
      var n = s.networks[slug];
      if (!n) return;
      var row = document.createElement('div');
      row.className = 'net-stat';
      var name = document.createElement('strong');
      name.textContent = n.label;
      var mid = document.createElement('span');
      mid.className = 'muted';
      var btxt = n.status ? ('#' + n.status.block_num.toLocaleString() + ' · ' + n.status.connected_peers + ' peers') : 'offline';
      mid.textContent = n.mode + ' :' + n.port + ' · ' + btxt;
      var sz = document.createElement('span');
      sz.textContent = fmtBytes(n.disk_bytes);
      row.appendChild(name);
      row.appendChild(mid);
      row.appendChild(sz);
      list.appendChild(row);
    });

    var powerSummaries = {
      burst: 'Sync tip then close all sockets · 30m OS job · Near-zero 5G idle',
      eco: '3 peers · Continuous sync · Wake lock only while syncing',
      balanced: '6 peers · Continuous sync · CPU wake lock · 5s/15s polls',
      performance: '32 peers · Continuous sync · CPU + Wi-Fi high-perf locks · 2s polls'
    };
    var pMode = s.maintenance.power_mode || 'burst';
    document.querySelectorAll('[data-power]').forEach(function(btn) {
      btn.className = btn.getAttribute('data-power') === pMode ? 'active-net' : '';
    });
    document.getElementById('power-summary').textContent = powerSummaries[pMode] || powerSummaries.burst;
    document.getElementById('chk-validate').checked = !!s.maintenance.validate_db;
    document.getElementById('chk-inbound').checked = !!s.maintenance.inbound_p2p;
    document.getElementById('chk-unmetered').checked = !!s.maintenance.unmetered_only;
    document.getElementById('chk-low-battery').checked = !!s.maintenance.auto_stop_low_battery;

    var sandboxNote = document.getElementById('sandbox-note');
    var startBtn = document.getElementById('sandbox-start-btn');
    var stopBtn = document.getElementById('sandbox-stop-btn');
    if (activeInfo && activeInfo.mode === 'host') {
      sandboxNote.textContent = 'Attached read-only to running host node on 127.0.0.1:' + activeInfo.port + '. Host nodes are never stopped.';
      startBtn.disabled = true;
      stopBtn.disabled = true;
      startBtn.style.opacity = '0.45';
      stopBtn.style.opacity = '0.45';
    } else if (activeInfo && activeInfo.mode === 'sandbox') {
      sandboxNote.textContent = 'Running isolated sandbox under android/.preview-state/' + activeInfo.slug + ' on 127.0.0.1:' + activeInfo.port + '.';
      startBtn.disabled = true;
      stopBtn.disabled = false;
      startBtn.style.opacity = '0.45';
      stopBtn.style.opacity = '1';
    } else {
      sandboxNote.textContent = 'Host node not listening. You can launch an isolated sandbox under android/.preview-state/.';
      startBtn.disabled = false;
      stopBtn.disabled = true;
      startBtn.style.opacity = '1';
      stopBtn.style.opacity = '0.45';
    }

    var apkMeta = document.getElementById('apk-meta');
    var dl = document.getElementById('apk-download');
    if (s.apk && s.apk.exists) {
      apkMeta.textContent = 'Size: ' + fmtBytes(s.apk.size) + ' | SHA-256: ' + s.apk.sha256.slice(0, 16) + '...';
      dl.style.pointerEvents = 'auto';
      dl.style.opacity = '1';
    } else {
      apkMeta.textContent = 'AortaNode.apk not built yet. Run bash android/build-apk.sh.';
      dl.style.pointerEvents = 'none';
      dl.style.opacity = '0.45';
    }
  }

  function pollState() {
    fetch('/preview/api/state', { cache: 'no-store' })
      .then(function(r) { return r.json(); })
      .then(render)
      .catch(function() {});
  }

  function postJson(path, payload) {
    return fetch(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    }).then(function(r) { return r.json(); }).then(function(data) {
      if (data.state) render(data.state);
      return data;
    });
  }

  document.querySelectorAll('[data-net]').forEach(function(btn) {
    btn.addEventListener('click', function() {
      postJson('/preview/api/select', { network: btn.getAttribute('data-net') });
    });
  });

  document.querySelectorAll('[data-tab]').forEach(function(btn) {
    btn.addEventListener('click', function() {
      setTab(btn.getAttribute('data-tab'));
    });
  });

  document.getElementById('refresh-btn').addEventListener('click', function() {
    lastLoadedNet = '';
    pollState();
  });

  document.getElementById('layout-btn').addEventListener('click', function() {
    var fs = document.body.classList.toggle('fullscreen');
    document.getElementById('layout-btn').textContent = fs ? 'Phone Frame' : 'Fullscreen';
  });

  function sendMaint(extra) {
    var activePower = 'burst';
    document.querySelectorAll('[data-power]').forEach(function(btn) {
      if (btn.classList.contains('active-net')) {
        activePower = btn.getAttribute('data-power');
      }
    });
    var payload = Object.assign({
      validate_db: document.getElementById('chk-validate').checked,
      inbound_p2p: document.getElementById('chk-inbound').checked,
      power_mode: activePower,
      unmetered_only: document.getElementById('chk-unmetered').checked,
      auto_stop_low_battery: document.getElementById('chk-low-battery').checked
    }, extra || {});
    return postJson('/preview/api/maintenance', payload);
  }

  document.querySelectorAll('[data-power]').forEach(function(btn) {
    btn.addEventListener('click', function() {
      sendMaint({ power_mode: btn.getAttribute('data-power') });
    });
  });

  ['chk-validate', 'chk-inbound', 'chk-unmetered', 'chk-low-battery'].forEach(function(id) {
    document.getElementById(id).addEventListener('change', function() { sendMaint({}); });
  });

  document.getElementById('sandbox-start-btn').addEventListener('click', function() {
    sendMaint({ action: 'start_sandbox' });
  });

  document.getElementById('sandbox-stop-btn').addEventListener('click', function() {
    sendMaint({ action: 'stop_sandbox' });
  });

  document.getElementById('copy-logs-btn').addEventListener('click', function() {
    var text = document.getElementById('logs-box').textContent || '';
    navigator.clipboard.writeText(text).then(function() {
      document.getElementById('logs-toast').textContent = 'Logs copied.';
    }).catch(function() {});
  });

  document.getElementById('clear-logs-btn').addEventListener('click', function() {
    sendMaint({ action: 'clear_logs' });
    document.getElementById('logs-toast').textContent = 'Logs cleared.';
  });

  document.getElementById('copy-adb-btn').addEventListener('click', function() {
    var cmd = document.getElementById('adb-cmd').textContent || '';
    navigator.clipboard.writeText(cmd).then(function() {
      document.getElementById('maint-toast').textContent = 'adb command copied.';
    }).catch(function() {});
  });

  updateClock();
  setInterval(updateClock, 15000);
  setTab('dashboard');
  pollState();
  setInterval(pollState, 2000);
})();
</script>
</body>
</html>
"""


def dir_size_bytes(path):
    if not os.path.exists(path):
        return 0
    total = 0
    for root, _, files in os.walk(path):
        for name in files:
            full = os.path.join(root, name)
            try:
                if not os.path.islink(full):
                    total += os.path.getsize(full)
            except OSError:
                pass
    return total


def port_open(port):
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=0.25):
            return True
    except OSError:
        return False


def fetch_status_json(port):
    url = f"http://127.0.0.1:{port}/api/status"
    try:
        with urllib.request.urlopen(url, timeout=1.0) as resp:
            if resp.status == 200:
                return json.loads(resp.read().decode("utf-8"))
    except Exception:
        return None
    return None


def apk_metadata():
    if not os.path.isfile(APK_PATH):
        return {"exists": False, "size": 0, "sha256": ""}
    h = hashlib.sha256()
    with open(APK_PATH, "rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return {
        "exists": True,
        "size": os.path.getsize(APK_PATH),
        "sha256": h.hexdigest(),
    }


class PreviewState:
    def __init__(self):
        self.lock = threading.Lock()
        self.active_network = "preview"
        self.validate_db = False
        self.inbound_p2p = False
        self.power_mode = "burst"
        self.unmetered_only = False
        self.auto_stop_low_battery = True
        self.logs = collections.deque(maxlen=200)
        self.last_tips = {}
        self.sandbox_procs = {}
        self.disk_cache = {}
        self.disk_cache_ts = 0.0
        self.apk_cache = {"exists": False, "size": 0, "sha256": ""}
        self.apk_cache_ts = 0.0
        self.add_log("Preview server started in read-only host-attachment mode.")

    def add_log(self, line):
        stamp = time.strftime("%H:%M:%S")
        self.logs.append(f"[{stamp}] {line}")

    def active_port(self):
        with self.lock:
            slug = self.active_network
            proc = self.sandbox_procs.get(slug)
        spec = NETWORKS[slug]
        if port_open(spec["host_port"]):
            return slug, spec["host_port"], "host"
        if proc is not None and proc.poll() is None and port_open(spec["sandbox_port"]):
            return slug, spec["sandbox_port"], "sandbox"
        return slug, spec["host_port"], "offline"

    def refresh_disk_cache(self):
        now = time.monotonic()
        if now - self.disk_cache_ts < 30.0 and self.disk_cache:
            return
        updated = {}
        for slug, spec in NETWORKS.items():
            updated[slug] = dir_size_bytes(spec["local_dir"])
        self.disk_cache = updated
        self.disk_cache_ts = now

    def refresh_apk_cache(self):
        now = time.monotonic()
        if now - self.apk_cache_ts < 10.0 and self.apk_cache_ts > 0.0:
            return
        self.apk_cache = apk_metadata()
        self.apk_cache_ts = now

    def select_network(self, slug):
        if slug not in NETWORKS:
            return False
        with self.lock:
            if self.active_network != slug:
                prev = self.active_network
                self.active_network = slug
                self.add_log(f"Switched active network from {prev} to {slug}.")
        return True

    def update_maintenance(self, payload):
        with self.lock:
            if "validate_db" in payload:
                self.validate_db = bool(payload["validate_db"])
            if "inbound_p2p" in payload:
                self.inbound_p2p = bool(payload["inbound_p2p"])
            if payload.get("power_mode") in {"burst", "eco", "balanced", "performance"}:
                self.power_mode = payload["power_mode"]
            if "unmetered_only" in payload:
                self.unmetered_only = bool(payload["unmetered_only"])
            if "auto_stop_low_battery" in payload:
                self.auto_stop_low_battery = bool(payload["auto_stop_low_battery"])
            action = payload.get("action")
            slug = self.active_network
        if action == "clear_logs":
            with self.lock:
                self.logs.clear()
        elif action == "start_sandbox":
            self.start_sandbox(slug)
        elif action == "stop_sandbox":
            self.stop_sandbox(slug)

    def start_sandbox(self, slug):
        spec = NETWORKS[slug]
        if port_open(spec["host_port"]):
            with self.lock:
                self.add_log(f"Host {slug} is already running on {spec['host_port']}; keeping read-only attachment.")
            return
        if not os.path.isfile(NODE_BIN_PATH):
            with self.lock:
                self.add_log(f"Sandbox binary missing at {NODE_BIN_PATH}.")
            return
        with self.lock:
            existing = self.sandbox_procs.get(slug)
            if existing is not None and existing.poll() is None:
                return
            validate = self.validate_db
            inbound = self.inbound_p2p
        net_dir = os.path.join(SANDBOX_ROOT, slug)
        cfg_dir = os.path.join(net_dir, "cfg")
        db_dir = os.path.join(net_dir, "db")
        os.makedirs(cfg_dir, exist_ok=True)
        os.makedirs(db_dir, exist_ok=True)
        src_cfg = os.path.join(spec["local_dir"], "cfg")
        if os.path.isdir(src_cfg):
            for name in os.listdir(src_cfg):
                src_file = os.path.join(src_cfg, name)
                dst_file = os.path.join(cfg_dir, name)
                if os.path.isfile(src_file) and not os.path.exists(dst_file):
                    shutil.copy2(src_file, dst_file)
        cmd = [
            NODE_BIN_PATH,
            "run",
            "--config", os.path.join(cfg_dir, "config.json"),
            "--topology", os.path.join(cfg_dir, "topology.json"),
            "--database-path", db_dir,
            "--socket-path", os.path.join(net_dir, "node.socket"),
            "--host-addr", "0.0.0.0" if inbound else "127.0.0.1",
            "--port", "3001" if inbound else "0",
            "--metrics-addr", f"127.0.0.1:{spec['sandbox_port']}",
            "--log-level", "info",
            "--log-format", "json",
        ]
        if validate:
            cmd.append("--validate-db")
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        with self.lock:
            self.sandbox_procs[slug] = proc
            self.add_log(f"Started isolated sandbox for {slug} on 127.0.0.1:{spec['sandbox_port']}.")

    def stop_sandbox(self, slug):
        with self.lock:
            proc = self.sandbox_procs.pop(slug, None)
        if proc is None:
            return
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
        with self.lock:
            self.add_log(f"Stopped isolated sandbox for {slug}.")

    def shutdown_sandboxes(self):
        with self.lock:
            slugs = list(self.sandbox_procs.keys())
        for slug in slugs:
            self.stop_sandbox(slug)

    def snapshot(self):
        self.refresh_disk_cache()
        self.refresh_apk_cache()
        nets = {}
        for slug, spec in NETWORKS.items():
            with self.lock:
                proc = self.sandbox_procs.get(slug)
            if port_open(spec["host_port"]):
                mode = "host"
                port = spec["host_port"]
            elif proc is not None and proc.poll() is None:
                mode = "sandbox"
                port = spec["sandbox_port"]
            else:
                mode = "offline"
                port = spec["host_port"]
            status = fetch_status_json(port) if mode != "offline" else None
            if status is not None:
                bno = status.get("block_num", 0)
                with self.lock:
                    prev_bno = self.last_tips.get(slug)
                    if prev_bno != bno:
                        self.last_tips[slug] = bno
                        self.add_log(
                            f"{spec['label']} tip #{bno} epoch={status.get('epoch_num', 0)} peers={status.get('connected_peers', 0)}"
                        )
            nets[slug] = {
                "slug": slug,
                "label": spec["label"],
                "magic": spec["magic"],
                "port": port,
                "mode": mode,
                "reachable": status is not None,
                "status": status,
                "disk_bytes": self.disk_cache.get(slug, 0),
                "approx_disk": spec["approx_disk"],
            }
        with self.lock:
            return {
                "active_network": self.active_network,
                "networks": nets,
                "logs": list(self.logs),
                "maintenance": {
                    "validate_db": self.validate_db,
                    "inbound_p2p": self.inbound_p2p,
                    "power_mode": self.power_mode,
                    "unmetered_only": self.unmetered_only,
                    "auto_stop_low_battery": self.auto_stop_low_battery,
                },
                "apk": dict(self.apk_cache),
            }


STATE = PreviewState()


class ThreadingHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


class PreviewHandler(http.server.BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        return

    def send_bytes(self, code, content_type, data, extra_headers=None):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def send_json(self, code, obj):
        self.send_bytes(code, "application/json; charset=utf-8", json.dumps(obj).encode("utf-8"))

    def read_json_body(self):
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0 or length > 65536:
            return {}
        raw = self.rfile.read(length)
        return json.loads(raw.decode("utf-8"))

    def proxy_to_node(self, target_path, slug_override=None):
        if slug_override and slug_override in NETWORKS:
            spec = NETWORKS[slug_override]
            port = spec["host_port"] if port_open(spec["host_port"]) else spec["sandbox_port"]
            slug = slug_override
            mode = "host" if port_open(spec["host_port"]) else "sandbox"
        else:
            slug, port, mode = STATE.active_port()
        if mode == "offline" and not port_open(port):
            msg = (
                "<!doctype html><html><body style='margin:0;padding:16px;background:#0a0a0a;"
                "color:#f2f2f2;font-family:sans-serif'><h3>"
                + NETWORKS[slug]["label"]
                + " node is offline</h3><p style='color:#9a9a9a'>No listener on 127.0.0.1:"
                + str(port)
                + ". Open the Maintenance tab to launch an isolated sandbox.</p></body></html>"
            )
            self.send_bytes(503, "text/html; charset=utf-8", msg.encode("utf-8"))
            return
        url = f"http://127.0.0.1:{port}{target_path}"
        try:
            with urllib.request.urlopen(url, timeout=4.0) as resp:
                body = resp.read()
                ctype = resp.headers.get("Content-Type", "application/octet-stream")
                self.send_bytes(resp.status, ctype, body)
        except urllib.error.HTTPError as e:
            body = e.read()
            ctype = e.headers.get("Content-Type", "text/plain; charset=utf-8")
            self.send_bytes(e.code, ctype, body)
        except Exception as e:
            self.send_bytes(502, "text/plain; charset=utf-8", f"proxy error: {e}".encode("utf-8"))

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        if path == "/":
            self.send_bytes(200, "text/html; charset=utf-8", INDEX_HTML.encode("utf-8"))
            return
        if path == "/preview/api/state":
            self.send_json(200, STATE.snapshot())
            return
        if path == "/node-dashboard":
            qs = urllib.parse.parse_qs(parsed.query)
            net_override = qs.get("net", [None])[0]
            self.proxy_to_node("/", slug_override=net_override)
            return
        if path.startswith("/node/"):
            parts = path.split("/", 3)
            if len(parts) >= 3 and parts[2] in NETWORKS:
                rest = "/" + (parts[3] if len(parts) == 4 else "")
                if parsed.query:
                    rest = f"{rest}?{parsed.query}"
                self.proxy_to_node(rest, slug_override=parts[2])
                return
        if path in PROXY_EXACT or any(path.startswith(pfx) for pfx in PROXY_PREFIXES):
            target = path if not parsed.query else f"{path}?{parsed.query}"
            self.proxy_to_node(target)
            return
        if path == "/download/AortaNode.apk":
            if not os.path.isfile(APK_PATH):
                self.send_bytes(404, "text/plain; charset=utf-8", b"AortaNode.apk not built")
                return
            with open(APK_PATH, "rb") as f:
                data = f.read()
            self.send_bytes(
                200,
                "application/vnd.android.package-archive",
                data,
                {"Content-Disposition": 'attachment; filename="AortaNode.apk"'},
            )
            return
        self.send_bytes(404, "text/plain; charset=utf-8", b"not found")

    def do_POST(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/preview/api/select":
            payload = self.read_json_body()
            ok = STATE.select_network(str(payload.get("network", "")))
            if not ok:
                self.send_json(400, {"error": "unknown network"})
                return
            self.send_json(200, {"ok": True, "state": STATE.snapshot()})
            return
        if parsed.path == "/preview/api/maintenance":
            payload = self.read_json_body()
            STATE.update_maintenance(payload)
            self.send_json(200, {"ok": True, "state": STATE.snapshot()})
            return
        self.send_bytes(404, "text/plain; charset=utf-8", b"not found")


def main():
    parser = argparse.ArgumentParser(description="Local phone preview for the Aorta Android app")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=19180)
    args = parser.parse_args()
    server = ThreadingHTTPServer((args.host, args.port), PreviewHandler)
    print(f"Aorta Android preview serving on http://{args.host}:{args.port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        STATE.shutdown_sandboxes()
        server.server_close()


if __name__ == "__main__":
    main()
