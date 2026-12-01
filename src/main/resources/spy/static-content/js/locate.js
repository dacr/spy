// spy /locate page : what a web page can learn about where its visitor is.
// Everything learnt is reported to the server (POST api/mylocation), and its answer is displayed.
(() => {
  "use strict";

  const body = document.getElementById("locate");
  const base = body.dataset.base;
  const $ = (id) => document.getElementById(id);
  const show = (id, text) => { $(id).textContent = text; };

  const report = {
    secureContext: window.isSecureContext,
    timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    utcOffsetMinutes: -new Date().getTimezoneOffset(),
    languages: Array.from(navigator.languages || [navigator.language]).filter(Boolean),
    webrtcAddresses: [],
  };

  // Chromium only : is geolocation allowed by the page's Permissions-Policy ?
  const policy = document.permissionsPolicy || document.featurePolicy;
  if (policy && typeof policy.allowsFeature === "function") {
    report.policyAllows = policy.allowsFeature("geolocation");
  }

  async function send(extra) {
    Object.assign(report, extra);
    try {
      const response = await fetch(`${base}/api/mylocation`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(report),
      });
      const receipt = await response.json();
      show("client-ip", receipt.clientIP || "unknown");
      show("receipt", JSON.stringify(receipt, null, 2));
    } catch (e) {
      show("receipt", `Report failed : ${e}`);
    }
  }

  // The permission is remembered for the site, the page policy can still forbid it to this page
  const blockedByPolicy = report.policyAllows === false || body.dataset.policyDenied === "true";

  function showPermission(state) {
    report.permission = state;
    show("permission", blockedByPolicy && state === "granted" ? "granted to the site, but forbidden to this page by its policy" : state);
    $("granted-warning").classList.toggle("d-none", state !== "granted" || blockedByPolicy);
  }

  async function passive() {
    show("secure-context", report.secureContext ? "yes" : "no, the Geolocation API is not available");
    show("policy-allows", report.policyAllows === undefined ? "unknown (only Chromium tells)" : report.policyAllows ? "yes" : "no");
    show("time-zone", `${report.timeZone} (UTC${report.utcOffsetMinutes >= 0 ? "+" : "-"}${Math.abs(report.utcOffsetMinutes) / 60})`);
    show("languages", report.languages.join(", ") || "none");
    if (!("geolocation" in navigator)) {
      showPermission("unsupported");
    } else if (navigator.permissions && navigator.permissions.query) {
      try {
        const status = await navigator.permissions.query({ name: "geolocation" });
        showPermission(status.state);
        status.onchange = () => showPermission(status.state);
      } catch (e) {
        showPermission("unknown");
      }
    } else {
      showPermission("unknown");
    }
    await send({ outcome: "passive" });
  }

  const errors = { 1: "denied", 2: "unavailable", 3: "timeout" };

  function locate() {
    if (!("geolocation" in navigator)) {
      show("locate-status", "The Geolocation API is not available here");
      send({ outcome: "unsupported" });
      return;
    }
    show("locate-status", "Waiting for the browser...");
    navigator.geolocation.getCurrentPosition(
      (position) => {
        const c = position.coords;
        const fixed = (v, digits) => (v === null || v === undefined ? "-" : v.toFixed(digits));
        show("locate-status", "Located");
        show("lat-lon", `${c.latitude.toFixed(6)}, ${c.longitude.toFixed(6)}`);
        show("accuracy", `${Math.round(c.accuracy)} m`);
        show("altitude", c.altitude === null ? "-" : `${fixed(c.altitude, 1)} m (± ${fixed(c.altitudeAccuracy, 0)} m)`);
        show("speed-heading", `${fixed(c.speed, 1)} m/s, ${fixed(c.heading, 0)}°`);
        $("map-link").href = `https://www.openstreetmap.org/?mlat=${c.latitude}&mlon=${c.longitude}#map=15/${c.latitude}/${c.longitude}`;
        $("position").classList.remove("d-none");
        const opt = (v) => (v === null ? undefined : v);
        send({
          outcome: "position",
          latitude: c.latitude,
          longitude: c.longitude,
          accuracyMeters: c.accuracy,
          altitude: opt(c.altitude),
          altitudeAccuracyMeters: opt(c.altitudeAccuracy),
          heading: opt(c.heading),
          speed: opt(c.speed),
          positionTimestamp: Math.round(position.timestamp),
          errorMessage: undefined,
        });
      },
      (error) => {
        const outcome = errors[error.code] || "error";
        show("locate-status", `Refused : ${outcome} (${error.message})`);
        send({ outcome, errorMessage: error.message });
      },
      { enableHighAccuracy: true, timeout: 20000, maximumAge: 0 }
    );
  }

  async function webrtc() {
    const list = $("webrtc-addresses");
    list.replaceChildren();
    if (!window.RTCPeerConnection) {
      list.append(Object.assign(document.createElement("li"), { textContent: "WebRTC is not available" }));
      return;
    }
    const found = new Map();
    const pc = new RTCPeerConnection({ iceServers: [{ urls: "stun:stun.l.google.com:19302" }] });
    pc.createDataChannel("spy");
    pc.onicecandidate = (event) => {
      const c = event.candidate;
      if (!c || !c.address || found.has(c.address)) return;
      const kind = c.type === "srflx" ? "public, as seen by the STUN server" : c.address.endsWith(".local") ? "mDNS name hiding a local address" : c.type;
      found.set(c.address, kind);
      list.append(Object.assign(document.createElement("li"), { textContent: `${c.address} (${kind})` }));
    };
    await pc.setLocalDescription(await pc.createOffer());
    await new Promise((resolve) => {
      const timer = setTimeout(resolve, 5000);
      pc.onicegatheringstatechange = () => {
        if (pc.iceGatheringState === "complete") { clearTimeout(timer); resolve(); }
      };
    });
    pc.close();
    if (found.size === 0) {
      list.append(Object.assign(document.createElement("li"), { textContent: "No address revealed" }));
    }
    send({ webrtcAddresses: Array.from(found, ([address, kind]) => `${address} ${kind}`) });
  }

  $("locate-me").addEventListener("click", locate);
  $("webrtc").addEventListener("click", webrtc);
  passive();
})();
