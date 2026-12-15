const OBD_UNAVAILABLE = { rpm: null, engineTemp: null, fuelLevel: null, load: null,
  throttle: null, brake: null, vehicleSpeed: null, maf: null, fuelRate: null,
  mil: null, dtcCount: null, dtcs: null, readiness: null, connected: false, customValues: {} };

// Average consumption in L/100 km from the ECU's fuel rate (PID 5E) and vehicle speed (PID 0D).
export function fuelAverage(state, detail, now) {
  const next = {...state};
  if (detail.fuelRate == null || detail.vehicleSpeed == null) { next.at = 0; return next; }
  if (state.at) {
    const hours = Math.min(now - state.at, 5000) / 3600000;
    next.fuel = state.fuel + detail.fuelRate * hours;
    next.distance = state.distance + detail.vehicleSpeed * hours;
  }
  next.at = now;
  return next;
}

// OBD-II has no brake signal, so braking is estimated from how fast the speed drops:
// 0 % below ~0.05 g (rolling / engine braking), 100 % at ~0.65 g (hard stop).
export function brakeEstimate(state, kmh, now) {
  const samples = [...state.samples.filter(s => now - s.t < 1500), {t: now, v: kmh}];
  const old = samples[0];
  let brake = state.brake * 0.6;                           // eases back to 0 when braking stops
  if (now - old.t >= 400) {
    const g = (old.v - kmh) / 3.6 / ((now - old.t) / 1000) / 9.81;
    const raw = Math.max(0, Math.min(100, (g - 0.05) / 0.6 * 100));
    brake = raw > state.brake ? state.brake * 0.4 + raw * 0.6 : Math.max(raw, brake);
  }
  return {samples, brake: brake < 1 ? 0 : brake};
}

export function obdHook(React) {
  const unavailable = OBD_UNAVAILABLE;
  const [obdData, setData] = React.useState(unavailable);
  const [connectionStatus, setStatus] = React.useState("idle");
  const [connectionError, setMessage] = React.useState("");
  const [consumption, setConsumption] = React.useState({fuel: 0, distance: 0, at: 0});
  const brakeRef = React.useRef({samples: [], brake: 0, phoneSpeed: null, phoneAt: 0});
  React.useEffect(() => {
    const phone = ({detail: d}) => {
      if (d && Number.isFinite(d.speed)) { brakeRef.current.phoneSpeed = d.speed; brakeRef.current.phoneAt = Date.now(); }
    };
    const receive = ({detail}) => {
      setStatus(detail.state);
      setMessage(detail.message || "");
      const connected = detail.state === "connected";
      if (detail.state === "connecting") setConsumption({fuel: 0, distance: 0, at: 0});
      if (connected) setConsumption(old => fuelAverage(old, detail, Date.now()));
      let brake = null;
      if (connected) {
        const b = brakeRef.current, now = Date.now();
        const kmh = detail.vehicleSpeed != null ? detail.vehicleSpeed : now - b.phoneAt < 3000 ? b.phoneSpeed : null;
        if (kmh != null) {
          const next = brakeEstimate(b, kmh, now);
          b.samples = next.samples; b.brake = next.brake;
          brake = next.brake;
        }
      }
      setData(connected ? {...unavailable, ...detail, brake, brakeEstimated: brake != null, connected} : unavailable);
    };
    window.addEventListener("kiriko-obd", receive);
    window.addEventListener("kiriko-phone", phone);
    return () => { window.removeEventListener("kiriko-obd", receive); window.removeEventListener("kiriko-phone", phone); };
  }, []);
  const temperature = obdData.engineTemp;
  const avgFuel = consumption.distance >= 0.2 ? (consumption.fuel / consumption.distance * 100).toFixed(1) : "—";
  return {obdData, connectionStatus, connectionError,
    analytics: {avgFuel, efficiencyScore: "—",
      // Mass air flow → shaft power: MAF / AFR(14.7) × 44 kJ/g × ~30% efficiency ≈ 1.2 hp per g/s.
      estimatedPower: obdData.maf == null ? null : obdData.maf * 1.2,
      tempStatus: temperature === null ? "" : temperature < 75 ? "cold" : temperature > 100 ? "hot" : "optimal"},
    isConnectingObd: connectionStatus === "connecting",
    connectObd: () => {
      if (window.KirikoNative) window.KirikoNative.connectObd("pick");
      else setMessage("OBD bağlantısı için Android uygulamasını kullan.");
    },
    disconnectObd: () => window.KirikoNative?.disconnectObd()};
}

export function phoneHook(React) {
  const [data, setData] = React.useState({speed:0, leanAngle:0, acceleration:{x:0,y:0,z:0},
    gForce:0, maxLeanLeft:0, maxLeanRight:0, maxSpeed:0, maxGForce:0, lat:null, lng:null,
    accuracy:null, alt:0, accel:0, gyro:0});
  const [error, setError] = React.useState(null);
  const [permissionStatus, setPermission] = React.useState("pending");
  const defaults = {lean:0,accX:0,accY:0,accZ:0,mountingOffset:0};
  const [offsets, setOffsets] = React.useState(() => {
    try { return {...defaults, ...JSON.parse(localStorage.getItem("motosense_offsets"))}; }
    catch { return defaults; }
  });
  const offsetRef = React.useRef(offsets);
  offsetRef.current = offsets;
  const orientation = React.useRef(null);
  const motion = React.useRef(null);
  const save = values => {
    offsetRef.current = values;
    setOffsets(values);
    localStorage.setItem("motosense_offsets", JSON.stringify(values));
  };
  const native = typeof window.KirikoNative?.nativeSensors === "function";
  const requestPermissions = async () => {
    if (native) {
      // Sensors need no permission; location is requested natively for the ride engine.
      window.KirikoNative.requestLocation();
      setError(null);
      setPermission("granted");
      return;
    }
    try {
      if (typeof DeviceOrientationEvent !== "undefined" &&
          typeof DeviceOrientationEvent.requestPermission === "function" &&
          await DeviceOrientationEvent.requestPermission() !== "granted") {
        setPermission("denied"); setError("Telefon sensörleri için izin gerekli."); return;
      }
      if (typeof DeviceMotionEvent !== "undefined" &&
          typeof DeviceMotionEvent.requestPermission === "function") await DeviceMotionEvent.requestPermission();
      setError(null);
      setPermission("granted");
    } catch { setPermission("denied"); setError("Telefon sensörleri için izin gerekli."); }
  };
  // Android app: gyroscope + GPS fused lean, GPS, barometer and compass from RideEngine.
  React.useEffect(() => {
    if (permissionStatus !== "granted" || !native) return;
    let shownLean = null;
    const receive = ({detail: d}) => {
      if (!d) return;
      orientation.current = d.lean;
      // No clamp: the full rotation is shown, wrapped to ±180°.
      const wrapped = ((d.lean - offsetRef.current.mountingOffset + 180) % 360 + 360) % 360 - 180;
      const lean = Math.round(wrapped * 2) / 2;
      const leanChanged = shownLean === null || Math.abs(lean - shownLean) >= 0.5;
      if (leanChanged) shownLean = lean;
      const speed = Math.max(0, d.speed || 0);
      setData(old => ({...old,
        leanAngle: leanChanged ? lean : old.leanAngle,
        maxLeanLeft: Math.min(old.maxLeanLeft, lean), maxLeanRight: Math.max(old.maxLeanRight, lean),
        speed: Math.round(speed), maxSpeed: Math.max(old.maxSpeed, speed),
        lat: d.lat, lng: d.lng, accuracy: d.accuracy, alt: d.alt ?? 0, heading: d.bearing,
        gForce: d.gForce, maxGForce: Math.max(old.maxGForce, d.gForce), accel: d.accel, gyro: d.gyro,
        acceleration: {x: d.ax, y: d.ay, z: d.az},
        pressure: d.pressure, baroAltitude: d.baroAltitude, compass: d.compass, leanCalibrated: d.calibrated,
        horizonReady: d.horizonReady, horizonRoll: d.horizonRoll, horizonPitch: d.horizonPitch}));
    };
    window.addEventListener("kiriko-phone", receive);
    return () => window.removeEventListener("kiriko-phone", receive);
  }, [permissionStatus]);
  React.useEffect(() => {
    if (permissionStatus !== "granted" || native) return;
    let fixAt = 0;
    const id = navigator.geolocation?.watchPosition(({coords, timestamp}) => {
      const {speed, latitude, longitude, accuracy, altitude} = coords;
      const kmh = Number.isFinite(speed) ? Math.max(0, speed * 3.6) : 0;
      fixAt = timestamp;
      setError(null);
      setData(old => ({...old, speed:Math.round(kmh), maxSpeed:Math.max(old.maxSpeed, kmh),
        lat:latitude, lng:longitude, accuracy, alt:altitude ?? 0}));
    }, ({code}) => setError(code === 1 ? "GPS için kesin konuma izin ver." : "GPS konumu bekleniyor."),
    {enableHighAccuracy:true, maximumAge:1000, timeout:15000});
    const stale = setInterval(() => {
      if (fixAt && Date.now() - fixAt > 8000) {
        fixAt = 0;
        setData(old => ({...old, speed:0, accuracy:null}));
      }
    }, 1000);
    // Raw orientation arrives ~60 times a second and jitters by a few degrees, which made
    // the lean needle shake. Low-pass it (time constant ~0.3 s) and publish at most 20×/s,
    // only when it moved by half a degree or more. Maxima come from the filtered value.
    let smooth = null, smoothAt = 0, shownLean = null, leanAt = 0, motionAt = 0;
    const tilt = event => {
      const angle = screen.orientation?.angle ?? window.orientation ?? 0;
      const value = angle % 180 ? event.beta * (angle === 270 || angle === -90 ? -1 : 1) : event.gamma;
      if (!Number.isFinite(value)) return;
      orientation.current = value;
      const now = performance.now();
      const dt = smoothAt ? Math.min(now - smoothAt, 1000) / 1000 : 1;
      smoothAt = now;
      smooth = smooth === null ? value : smooth + (value - smooth) * (1 - Math.exp(-dt / 0.3));
      if (now - leanAt < 50) return;
      const {lean, mountingOffset} = offsetRef.current;
      const corrected = Math.round(Math.max(-90, Math.min(90, smooth - lean - mountingOffset)) * 2) / 2;
      if (shownLean !== null && Math.abs(corrected - shownLean) < 0.5) return;
      leanAt = now;
      shownLean = corrected;
      setData(old => ({...old, leanAngle:corrected, maxLeanLeft:Math.min(old.maxLeanLeft, corrected),
        maxLeanRight:Math.max(old.maxLeanRight, corrected)}));
    };
    let gSmooth = null;
    const acceleration = event => {
      const raw = event.accelerationIncludingGravity;
      if (!raw || ![raw.x,raw.y,raw.z].every(Number.isFinite)) return;
      motion.current = raw;
      const {accX,accY,accZ} = offsetRef.current;
      const x = raw.x - accX, y = raw.y - accY, z = raw.z - accZ;
      const magnitude = Math.hypot(x,y,z);
      gSmooth = gSmooth === null ? magnitude : gSmooth + (magnitude - gSmooth) * 0.2;
      const now = performance.now();
      if (now - motionAt < 50) return;
      motionAt = now;
      const g = gSmooth / 9.80665;
      const rotation = event.rotationRate;
      const gyro = rotation ? Math.hypot(rotation.alpha || 0, rotation.beta || 0, rotation.gamma || 0) : 0;
      setData(old => ({...old, acceleration:{x,y,z}, gForce:Number(g.toFixed(2)),
        maxGForce:Math.max(old.maxGForce,g), accel:gSmooth, gyro}));
    };
    window.addEventListener("deviceorientation", tilt);
    window.addEventListener("devicemotion", acceleration);
    return () => {
      if (id !== undefined) navigator.geolocation.clearWatch(id);
      clearInterval(stale);
      window.removeEventListener("deviceorientation", tilt);
      window.removeEventListener("devicemotion", acceleration);
    };
  }, [permissionStatus]);
  return {data,error,permissionStatus,requestPermissions,offsets,
    calibrate: () => {
      if (native) {
        // Bike upright and still: the ride engine stores the mount's up/right directions.
        window.KirikoNative.calibrateLean();
        window.KirikoNative.resetHorizon?.();   // one action levels both the lean dial and the horizon
        save({...defaults, mountingOffset: offsetRef.current.mountingOffset});
        setData(old => ({...old, maxLeanLeft: 0, maxLeanRight: 0}));
        return;
      }
      if (orientation.current === null) { setError("Kalibrasyon için sensör ölçümü bekleniyor."); return; }
      const raw = motion.current;
      const scale = raw ? Math.hypot(raw.x, raw.y, raw.z) / 9.80665 : 0;
      const factor = scale > 0 ? 1 - 1 / scale : 0;
      save({lean:orientation.current, accX:(raw?.x ?? 0)*factor,
        accY:(raw?.y ?? 0)*factor, accZ:(raw?.z ?? 0)*factor,
        mountingOffset:offsetRef.current.mountingOffset});
    },
    resetCalibration: () => { if (native) window.KirikoNative.resetLean(); save(defaults); },
    setMountingOffset: value => save({...offsetRef.current, mountingOffset:Number(value) || 0})};
}

export function wakeHook(React) {
  const [isActive, setActive] = React.useState(false);
  const lock = React.useRef(null);
  const request = React.useCallback(async () => {
    if (window.KirikoNative) window.KirikoNative.keepAwake(true);
    else if (navigator.wakeLock) {
      try { lock.current = await navigator.wakeLock.request("screen"); }
      catch { return; }
    } else return;
    window.__kirikoWake = true;
    setActive(true);
  }, []);
  const release = React.useCallback(async () => {
    window.__kirikoWake = false;
    window.KirikoNative?.keepAwake(false);
    if (lock.current) await lock.current.release();
    lock.current = null;
    setActive(false);
  }, []);
  return {isActive,request,release};
}

const WEATHER_TEXT = {0:"Açık",1:"Az bulutlu",2:"Parçalı bulutlu",3:"Kapalı",45:"Sisli",48:"Kırağı sisi",
  51:"Çisenti",53:"Çisenti",55:"Yoğun çisenti",56:"Dondurucu çisenti",57:"Dondurucu çisenti",
  61:"Hafif yağmur",63:"Yağmurlu",65:"Şiddetli yağmur",66:"Dondurucu yağmur",67:"Dondurucu yağmur",
  71:"Hafif kar",73:"Karlı",75:"Yoğun kar",77:"Kar taneleri",80:"Sağanak",81:"Sağanak",82:"Şiddetli sağanak",
  85:"Kar sağanağı",86:"Kar sağanağı",95:"Gök gürültülü",96:"Dolu",99:"Dolu"};

async function getJson(url) {
  const abort = new AbortController();
  const timer = setTimeout(() => abort.abort(), 10000);
  try {
    const response = await fetch(url, {signal: abort.signal, credentials: "omit", referrerPolicy: "no-referrer"});
    if (!response.ok) throw new Error(String(response.status));
    return await response.json();
  } finally { clearTimeout(timer); }
}

// Current weather for the GPS position (Open-Meteo, no key). The position is rounded to
// ~1 km before it leaves the phone and is refreshed at most every 10 minutes.
export function weatherHook(React, lat, lng) {
  const [weather, setWeather] = React.useState({temp: null, code: null, text: "", place: "", error: false, loading: false});
  const key = Number.isFinite(lat) && Number.isFinite(lng) ? `${lat.toFixed(2)},${lng.toFixed(2)}` : null;
  const keyRef = React.useRef(key);
  keyRef.current = key;
  const last = React.useRef({key: null, at: 0});
  React.useEffect(() => {
    let alive = true;
    const load = async () => {
      const current = keyRef.current;
      const now = Date.now();
      if (!current) return;
      const due = !last.current.at || now - last.current.at > 600000
        || (current !== last.current.key && now - last.current.at > 300000);
      if (!due) return;
      last.current = {key: current, at: now};
      const [la, lo] = current.split(",");
      setWeather(old => ({...old, loading: true}));
      try {
        const data = await getJson(`https://api.open-meteo.com/v1/forecast?latitude=${la}&longitude=${lo}&current=temperature_2m,weather_code&timezone=auto`);
        let place = "";
        try {
          const geo = await getJson(`https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=${la}&longitude=${lo}&localityLanguage=tr`);
          const city = geo.city || geo.locality || geo.principalSubdivision || "";
          place = [city, geo.countryCode].filter(Boolean).join(", ");
        } catch {}
        const temp = data?.current?.temperature_2m, code = data?.current?.weather_code;
        if (!Number.isFinite(temp)) throw new Error("no data");
        if (alive) setWeather({temp, code, text: WEATHER_TEXT[code] || "", place, error: false, loading: false});
      } catch {
        last.current = {key: current, at: now - 540000}; // retry in about a minute
        if (alive) setWeather(old => ({...old, error: true, loading: false}));
      }
    };
    load();
    const timer = setInterval(load, 60000);
    return () => { alive = false; clearInterval(timer); };
  }, [key !== null]);
  return weather;
}

// Message and call notifications forwarded by the Android notification listener.
export function notificationHook(React, setList) {
  const read = () => { try { return !!window.KirikoNative?.notificationAccess?.(); } catch { return false; } };
  const [access, setAccess] = React.useState(read);
  React.useEffect(() => {
    const refresh = () => setAccess(read());
    const receive = ({detail}) => {
      if (!detail) return;
      const id = `${Date.now()}-${Math.random().toString(36).slice(2)}`;
      const item = {type: detail.type === "call" ? "call" : "msg", sender: String(detail.sender || ""),
        content: String(detail.content || ""), id, time: Date.now()};
      setList(list => [item, ...list].slice(0, 3));
      setTimeout(() => setList(list => list.filter(entry => entry.id !== id)), 8000);
    };
    window.addEventListener("kiriko-notification", receive);
    window.addEventListener("focus", refresh);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      window.removeEventListener("kiriko-notification", receive);
      window.removeEventListener("focus", refresh);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, []);
  return {access, native: !!window.KirikoNative,
    open: () => window.KirikoNative?.openNotificationAccess?.()};
}

// Free layouts are positioned for an ~860 px canvas. When that does not fit the screen,
// re-flow the same cards in reading order into rows that fill the width, keeping each
// card's size proportions. Edit mode keeps the stored positions so dragging still works.
export function flowLayout(layout, scale, minHeights = {}, offset = 0, viewport = window.innerWidth, fitHeight = 0) {
  const ids = Object.keys(layout || {}).filter(id => layout[id]);
  if (!ids.length || !(scale > 0)) return layout;
  // Always fill the available width so cards spread out in landscape as well as portrait.
  const width = Math.max(160, (viewport - 48) / scale);
  const gap = 16;
  ids.sort((a, b) => (layout[a].y || 0) - (layout[b].y || 0) || (layout[a].x || 0) - (layout[b].x || 0));
  const rows = [];
  let row = [], used = 0;
  for (const id of ids) {
    const w = Math.min(layout[id].w || 200, width);
    if (row.length && used + gap + w > width) { rows.push(row); row = []; used = 0; }
    used += (row.length ? gap : 0) + w;
    row.push({id, w});
  }
  if (row.length) rows.push(row);
  // Optionally shrink every row so the page fits the screen height without scrolling
  // (used for Metre in landscape, where it should read at a glance).
  const heights = rows.map(items => Math.max(...items.map(({id}) => Math.max(layout[id].h || 120, minHeights[id] || 0))));
  const total = heights.reduce((sum, value) => sum + value, 0) + gap * (rows.length - 1);
  const shrink = fitHeight > 0 && total > fitHeight ? Math.max(0.4, (fitHeight - gap * (rows.length - 1)) / (total - gap * (rows.length - 1))) : 1;
  const result = {};
  let y = offset;
  rows.forEach((items, index) => {
    const factor = (width - gap * (items.length - 1)) / items.reduce((sum, item) => sum + item.w, 0);
    const height = Math.round(heights[index] * shrink);
    let x = offset;
    for (const {id, w} of items) {
      // Cards in one row share the row height so the page reads as a tidy grid.
      result[id] = {...layout[id], x: Math.round(x), y, w: Math.round(w * factor), h: height};
      x += w * factor + gap;
    }
    y += height + gap;
  });
  return result;
}

export const isWide = () => window.innerWidth > window.innerHeight && window.innerWidth >= 600;

// Re-renders the dashboard when the phone is rotated or the window is resized.
export function viewportHook(React) {
  const read = () => ({width: window.innerWidth, height: window.innerHeight, wide: isWide()});
  const [size, setSize] = React.useState(read);
  React.useEffect(() => {
    let frame = 0;
    const update = () => { cancelAnimationFrame(frame); frame = requestAnimationFrame(() => setSize(read())); };
    window.addEventListener("resize", update);
    window.addEventListener("orientationchange", update);
    return () => { cancelAnimationFrame(frame); window.removeEventListener("resize", update); window.removeEventListener("orientationchange", update); };
  }, []);
  return size;
}

// Landscape: the status bar (top) and tab bar (bottom) hide to give the gauges the whole
// screen. A swipe that starts near an edge and moves inwards brings that bar back, as
// does tapping the small handle; both hide again after a few seconds without touches.
export function edgeBarsHook(React, wide) {
  const [shown, setShown] = React.useState({top: false, bottom: false});
  const timer = React.useRef(0);
  const schedule = React.useCallback(() => {
    clearTimeout(timer.current);
    timer.current = setTimeout(() => setShown({top: false, bottom: false}), 5000);
  }, []);
  const reveal = React.useCallback(which => { setShown(old => ({...old, [which]: true})); schedule(); }, [schedule]);
  React.useEffect(() => {
    if (!wide) { clearTimeout(timer.current); setShown({top: false, bottom: false}); return; }
    let start = null;
    const point = e => e.touches ? e.touches[0] : e;
    const down = e => { const p = point(e); start = {y: p.clientY, h: window.innerHeight}; };
    const move = e => {
      if (!start) return;
      const dy = point(e).clientY - start.y;
      // Android owns the very bottom edge (home gesture), so the zone starts inside the app.
      if (start.y > start.h - 110 && dy < -35) { reveal("bottom"); start = null; }
      else if (start.y < 110 && dy > 35) { reveal("top"); start = null; }
    };
    const end = () => { start = null; };
    const keep = () => { if (timer.current) schedule(); };
    window.addEventListener("touchstart", down, {passive: true});
    window.addEventListener("touchmove", move, {passive: true});
    window.addEventListener("touchend", end, {passive: true});
    window.addEventListener("pointerdown", keep, {passive: true});
    return () => {
      clearTimeout(timer.current);
      window.removeEventListener("touchstart", down);
      window.removeEventListener("touchmove", move);
      window.removeEventListener("touchend", end);
      window.removeEventListener("pointerdown", keep);
    };
  }, [wide]);
  return {top: !wide || shown.top, bottom: !wide || shown.bottom, wide, reveal};
}

const handle = (h, bars, which) => h("div", {key: which, onClick: () => bars.reveal(which),
  style: {position: "absolute", left: "50%", transform: "translateX(-50%)", [which]: 0, zIndex: 70,
    padding: which === "bottom" ? "14px 40px 6px" : "6px 40px 14px", cursor: "pointer"}},
  h("div", {style: {width: 64, height: 5, borderRadius: 3, background: "rgba(255,255,255,.28)"}}));

/** The two small pull handles shown while the bars are hidden. */
export function edgeHandles(React, bars) {
  if (!bars.wide) return null;
  const h = React.createElement;
  return h(React.Fragment, null, !bars.top && handle(h, bars, "top"), !bars.bottom && handle(h, bars, "bottom"));
}

/** Inline style for the header/footer in landscape: overlay and slide out of view. */
export function barStyle(bars, which) {
  if (!bars.wide) return undefined;
  const hidden = !bars[which];
  return {position: "absolute", left: 0, right: 0, [which]: 0, zIndex: 60, transition: "transform .25s ease",
    transform: hidden ? `translateY(${which === "top" ? "-110%" : "110%"})` : "none",
    ...(which === "top" ? {zoom: 1.2} : {})};
}

// Fixed Panel layout: [card, columns, rows]. Portrait uses 2 columns, landscape 4 with
// dense packing, so the same order reads well both ways:
//   riding (lean, speed/altitude, heading, RPM) → engine (temperature, fuel, throttle,
//   load) → motion (G-force, sensors, barometer) → status (OBD, battery) → camera.
export const PANEL_LAYOUT = [
  ["lean-dial", 2, 2], ["horizon", 2, 3], ["gps-stats", 1, 1], ["compass", 1, 1], ["obd-rpm", 2, 1],
  ["obd-temp", 1, 1], ["obd-fuel", 1, 1], ["throttle-brake", 1, 1], ["obd-analytics", 1, 1],
  ["gforce-analysis", 2, 2], ["session-data", 1, 1], ["baro-alt", 1, 1],
  ["obd-status", 1, 1], ["battery-status", 1, 1],
];

/**
 * Gauge scale for the vehicle's redline: the dial ends a little above the red line
 * (1 000 rpm for small engines, 2 000 rpm from 9 000 rpm), rounded to whole thousands.
 */
let lastRedline = 0;
export function rpmScale(redline) {
  const red = Math.max(3000, Math.min(20000, Number(redline) || 10000));
  if (red !== lastRedline) {        // the Android Auto dial uses the same red line
    lastRedline = red;
    try { window.KirikoNative?.setRedline?.(red); } catch {}
  }
  const end = Math.max(4000, Math.ceil(red / 1000) * 1000 + (red >= 9000 ? 2000 : 1000));
  // Above 16 000 the dial is labelled every 2 000 rpm, so keep the end on an even thousand.
  return end > 16000 ? Math.ceil(end / 2000) * 2000 : end;
}

// Artificial horizon (same data as KIRIKO SENSOR PRO: roll/pitch from the rotation-vector
// sensor, "sıfırla" stores the current attitude as level), drawn in Kiriko Panel colours.
export function horizonCard(React) {
  const h = React.createElement;
  const R = 92, cx = 130, cy = 120, ppd = R / 45;       // pixels per pitch degree, as in Sensor Pro
  const polar = (deg, r) => [cx + Math.sin(deg * Math.PI / 180) * r, cy - Math.cos(deg * Math.PI / 180) * r];
  const arc = (from, to, r) => {
    const [x1, y1] = polar(from, r), [x2, y2] = polar(to, r);
    return `M ${x1} ${y1} A ${r} ${r} 0 0 1 ${x2} ${y2}`;
  };
  const bankLabels = [0, 30, 60, 90, 120, 150, 180, -150, -120, -90, -60, -30];
  return function HorizonCard({roll, pitch, ready, onReset}) {
    const r = Number.isFinite(roll) ? roll : 0, p = Number.isFinite(pitch) ? pitch : 0;
    const shift = p * ppd;
    const ladder = [];
    for (let d = -90; d <= 90; d += 5) {
      if (!d) continue;
      const y = cy + shift - d * ppd, major = d % 10 === 0, half = major ? 22 : 10;
      ladder.push(h("line", {key: "l" + d, x1: cx - half, x2: cx + half, y1: y, y2: y, stroke: "#fff",
        strokeWidth: major ? 1.6 : 0.9, opacity: major ? .95 : .7}));
      if (major) ladder.push(h("text", {key: "t" + d, x: cx - half - 5, y: y + 3.5, fill: "#fff", fontSize: 9,
        fontWeight: 700, textAnchor: "end"}, d));
    }
    const ticks = [];
    for (let d = -180; d < 180; d += 10) {
      const major = d % 30 === 0;
      const [x1, y1] = polar(d, R + 8), [x2, y2] = polar(d, R + (major ? 17 : 13));
      ticks.push(h("line", {key: "k" + d, x1, y1, x2, y2, stroke: "#fff", strokeWidth: major ? 1.6 : 1, opacity: major ? .8 : .4}));
    }
    const labels = bankLabels.map(d => {
      const [x, y] = polar(d, R + 27);
      return h("text", {key: "b" + d, x, y: y + 3.5, fill: d === 0 ? "var(--color-accent-orange)" : "#cfd3da", fontSize: 9.5,
        fontWeight: 800, textAnchor: "middle"}, d === 0 ? "0°" : d === 180 ? "180°" : `${d > 0 ? "+" : ""}${d}°`);
    });
    const value = (label, v, color) => h("div", {className: "card-elegant", style: {flex: 1, padding: "8px 10px", borderRadius: 14,
      textAlign: "center"}}, h("div", {className: "font-bold uppercase tracking-widest", style: {fontSize: 11, color: "var(--color-text-secondary)"}}, label),
      h("div", {className: "font-black font-mono", style: {fontSize: 26, color, lineHeight: 1.1}},
        ready && Number.isFinite(v) ? `${v > 0 ? "+" : ""}${v.toFixed(1).replace(".", ",")}°` : "—"));
    return h("div", {style: {height: "100%", display: "flex", flexDirection: "column", padding: 12, gap: 8}},
      h("div", {className: "font-bold uppercase tracking-widest", style: {fontSize: 11, color: "var(--color-text-secondary)"}}, "Yapay Ufuk"),
      h("svg", {viewBox: "0 -12 260 266", style: {flex: 1, minHeight: 0, width: "100%"}},
        h("defs", null,
          h("clipPath", {id: "kh-clip"}, h("circle", {cx, cy, r: R - 2})),
          h("linearGradient", {id: "kh-sky", x1: 0, y1: 0, x2: 0, y2: 1},
            h("stop", {offset: 0, stopColor: "#062b45"}), h("stop", {offset: 1, stopColor: "#0a7fb3"})),
          h("linearGradient", {id: "kh-ground", x1: 0, y1: 0, x2: 0, y2: 1},
            h("stop", {offset: 0, stopColor: "#b8501a"}), h("stop", {offset: 1, stopColor: "#3a1606"}))),
        // bank scale (fixed)
        ...ticks, ...labels,
        h("path", {d: arc(45, 75, R + 10), fill: "none", stroke: "var(--color-accent-blue)", strokeWidth: 4, strokeLinecap: "round", opacity: .8}),
        h("path", {d: arc(105, 135, R + 10), fill: "none", stroke: "var(--color-accent-blue)", strokeWidth: 4, strokeLinecap: "round", opacity: .8}),
        h("path", {d: arc(-75, -45, R + 10), fill: "none", stroke: "var(--color-accent-blue)", strokeWidth: 4, strokeLinecap: "round", opacity: .8}),
        h("path", {d: arc(-135, -105, R + 10), fill: "none", stroke: "var(--color-accent-blue)", strokeWidth: 4, strokeLinecap: "round", opacity: .8}),
        // sky, ground and pitch ladder rotate with roll and move with pitch
        h("g", {clipPath: "url(#kh-clip)"},
          h("g", {transform: `rotate(${-r} ${cx} ${cy})`},
            h("rect", {x: cx - 400, y: cy + shift - 800, width: 800, height: 800, fill: "url(#kh-sky)"}),
            h("rect", {x: cx - 400, y: cy + shift, width: 800, height: 800, fill: "url(#kh-ground)"}),
            h("line", {x1: cx - 400, x2: cx + 400, y1: cy + shift, y2: cy + shift, stroke: "#fff", strokeWidth: 2}),
            ...ladder)),
        h("circle", {cx, cy, r: R - 1, fill: "none", stroke: "var(--color-accent-blue)", strokeWidth: 4}),
        h("circle", {cx, cy, r: R + 3, fill: "none", stroke: "#fff", strokeWidth: .8, opacity: .5}),
        // roll pointer and the fixed aircraft symbol
        // Bank pointer: travels round the fixed scale to the current roll (shows which way and how far).
        h("g", {transform: `rotate(${Math.max(-180, Math.min(180, r))} ${cx} ${cy})`, style: {transition: "transform .15s linear"}},
          h("path", {d: `M ${cx} ${cy - R - 1} l -7 -12 l 14 0 z`, fill: "var(--color-accent-orange)"})),
        h("line", {x1: cx - 42, x2: cx - 10, y1: cy, y2: cy, stroke: "var(--color-accent-orange)", strokeWidth: 4, strokeLinecap: "round"}),
        h("line", {x1: cx + 10, x2: cx + 42, y1: cy, y2: cy, stroke: "var(--color-accent-orange)", strokeWidth: 4, strokeLinecap: "round"}),
        h("circle", {cx, cy, r: 4, fill: "var(--color-accent-orange)"})),
      h("div", {style: {display: "flex", gap: 8}},
        value("Roll", roll, "var(--color-accent-orange)"), value("Pitch", pitch, "var(--color-accent-blue)")));
  };
}

// Map page: "Nereye?" — hands the destination to the Google Maps app for turn-by-turn
// navigation (voice, traffic, rerouting). Kiriko keeps recording in the background.
const RECENT_KEY = "kiriko-nav-recent";
export function navigationCard(React) {
  const h = React.createElement;
  const go = target => {
    const q = String(target || "").trim();
    if (!q) return;
    try {
      const list = [q, ...JSON.parse(localStorage.getItem(RECENT_KEY) || "[]").filter(x => x !== q)].slice(0, 3);
      localStorage.setItem(RECENT_KEY, JSON.stringify(list));
    } catch {}
    if (window.KirikoNative?.navigate) window.KirikoNative.navigate(q);
    else window.open(`https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=${encodeURIComponent(q)}`, "_blank");
  };
  return function NavigationCard({lat, lng}) {
    const [text, setText] = React.useState("");
    const [recent, setRecent] = React.useState(() => { try { return JSON.parse(localStorage.getItem(RECENT_KEY) || "[]"); } catch { return []; } });
    const start = target => { go(target); setText(""); try { setRecent(JSON.parse(localStorage.getItem(RECENT_KEY) || "[]")); } catch {} };
    const here = lat != null && lng != null ? `${lat.toFixed(6)},${lng.toFixed(6)}` : "";
    return h("div", {className: "card-elegant", style: {padding: 14, borderRadius: 18, width: 300, background: "rgba(10,10,12,.85)",
      backdropFilter: "blur(8px)"}},
      h("div", {className: "font-bold uppercase tracking-widest", style: {fontSize: 10, color: "var(--color-accent-blue)", marginBottom: 8}},
        "Google Haritalar ile navİgasyon"),
      h("form", {onSubmit: e => { e.preventDefault(); start(text); }, style: {display: "flex", gap: 8}},
        h("input", {value: text, onChange: e => setText(e.target.value), placeholder: "Nereye? (adres veya yer)", enterKeyHint: "go",
          style: {flex: 1, minWidth: 0, background: "#111114", border: "1px solid #2a2a30", borderRadius: 12, color: "#fff",
            padding: "10px 12px", fontSize: 14, outline: "none"}}),
        h("button", {type: "submit", disabled: !text.trim(), className: "font-black uppercase",
          style: {borderRadius: 12, padding: "0 14px", fontSize: 12, color: "#fff", background: "var(--color-accent-orange)",
            opacity: text.trim() ? 1 : .45}}, "Git")),
      recent.length > 0 && h("div", {style: {display: "flex", flexDirection: "column", gap: 4, marginTop: 8}},
        ...recent.map(item => h("button", {key: item, onClick: () => start(item), style: {textAlign: "left", fontSize: 12,
          color: "#cfd3da", padding: "6px 8px", borderRadius: 8, background: "rgba(255,255,255,.04)", overflow: "hidden",
          textOverflow: "ellipsis", whiteSpace: "nowrap"}}, "↻  " + item))),
      here && h("button", {onClick: () => window.KirikoNative?.openMap ? window.KirikoNative.openMap(here)
          : window.open(`https://www.google.com/maps/search/?api=1&query=${here}`, "_blank"),
        className: "font-bold uppercase tracking-widest",
        style: {marginTop: 8, width: "100%", padding: "8px 0", borderRadius: 10, fontSize: 10, color: "var(--color-accent-blue)",
          border: "1px solid rgba(0,209,255,.3)", background: "rgba(0,209,255,.08)"}}, "Konumumu Google Haritalar'da aç"));
  };
}

// Which embedded map to use ("google" | "yandex"), shared by the map page and Settings.
const PROVIDER_KEY = "kiriko-map-provider";
export function mapProviderHook(React) {
  const read = () => (localStorage.getItem(PROVIDER_KEY) === "yandex" ? "yandex" : "google");
  const [provider, setState] = React.useState(read);
  React.useEffect(() => {
    const sync = () => setState(read());
    window.addEventListener("kiriko-map-provider", sync);
    return () => window.removeEventListener("kiriko-map-provider", sync);
  }, []);
  const set = value => {
    localStorage.setItem(PROVIDER_KEY, value === "yandex" ? "yandex" : "google");
    window.dispatchEvent(new Event("kiriko-map-provider"));
  };
  return [provider, set];
}

/**
 * Finds a destination near the rider (Photon / OpenStreetMap, no key). The position is
 * rounded to ~1 km. Returns {lat, lng, label} or null.
 */
export async function findPlace(query, center) {
  let near = "";
  if (center) {
    const [la, lo] = center.split(",").map(Number);
    near = `&lat=${la.toFixed(2)}&lon=${lo.toFixed(2)}&location_bias_scale=0.4`;
  }
  try {
    const abort = new AbortController();
    const timer = setTimeout(() => abort.abort(), 8000);
    const res = await fetch(`https://photon.komoot.io/api/?q=${encodeURIComponent(query)}&limit=1${near}`,
      {signal: abort.signal, credentials: "omit", referrerPolicy: "no-referrer"});
    clearTimeout(timer);
    if (!res.ok) return null;
    const hit = (await res.json())?.features?.[0];
    if (!hit) return null;
    const [lng, lat] = hit.geometry.coordinates;
    const p = hit.properties || {};
    const label = [p.name, p.district || p.locality, p.city || p.county, p.state].filter(Boolean)
      .filter((v, i, a) => a.indexOf(v) === i).slice(0, 3).join(", ");
    return {lat, lng, label: label || query};
  } catch { return null; }
}

/** Embed URL for the chosen provider: current position, or a car route to a destination. */
export function mapEmbedUrl(provider, center, dest, mapStyle, point) {
  const satellite = mapStyle === "Satellite";
  if (provider === "yandex") {
    const base = "https://yandex.com.tr/map-widget/v1/?lang=tr_TR&l=" + (satellite ? "sat%2Cskl%2Ctrf" : "map%2Ctrf");
    if (dest) {
      // Bias the destination search to the rider's area (map centre + zoom), otherwise
      // "Taksim" could resolve to a village 1 000 km away.
      const near = center ? (() => { const [la, lo] = center.split(","); return `&ll=${lo}%2C${la}&z=11`; })() : "";
      const to = point ? `${point.lat.toFixed(6)}%2C${point.lng.toFixed(6)}` : encodeURIComponent(dest);
      return `${base}${near}&rtt=auto&rtext=${center ? center.replace(",", "%2C") : ""}~${to}`;
    }
    if (center) {
      const [la, lo] = center.split(",");
      return `${base}&ll=${lo}%2C${la}&z=16&pt=${lo}%2C${la}%2Cpm2rdm`;
    }
    return `${base}&ll=35.2433%2C38.9637&z=6`;
  }
  const base = "https://maps.google.com/maps?hl=tr&output=embed&t=" + (satellite ? "k" : "m");
  if (dest) return `${base}&saddr=${center || ""}&daddr=${encodeURIComponent(dest)}`;
  return center ? `${base}&q=${center}&z=16` : `${base}&q=T%C3%BCrkiye&z=6`;
}

// Map page: Google Maps embedded inside the app (keyless official embed), no other app.
// The embed cannot be steered from outside, so it is re-centred on demand ("Konumuma dön")
// and a destination shows Google's route from the current position inside the page.
export function googleMapPage(React) {
  const h = React.createElement;
  const recentList = () => { try { return JSON.parse(localStorage.getItem(RECENT_KEY) || "[]"); } catch { return []; } };
  const remember = q => {
    try { localStorage.setItem(RECENT_KEY, JSON.stringify([q, ...recentList().filter(x => x !== q)].slice(0, 3))); } catch {}
  };
  const Navigation = navigationView(React);
  return function GoogleMapPage({lat, lng, accuracy, speed, heading, mapStyle, scale, provider = "google", setProvider}) {
    const [navigating, setNavigating] = React.useState(false);
    const has = Number.isFinite(lat) && Number.isFinite(lng);
    const [center, setCenter] = React.useState(has ? `${lat.toFixed(6)},${lng.toFixed(6)}` : null);
    const [dest, setDest] = React.useState("");
    const [text, setText] = React.useState("");
    const [recent, setRecent] = React.useState(recentList);
    const [loading, setLoading] = React.useState(true);
    React.useEffect(() => { if (!center && has) setCenter(`${lat.toFixed(6)},${lng.toFixed(6)}`); }, [has]);
    const recenter = () => { if (has) { setCenter(`${lat.toFixed(6)},${lng.toFixed(6)}`); setLoading(true); } };
    const [point, setPoint] = React.useState(null);     // resolved destination near the rider
    const [searching, setSearching] = React.useState(false);
    const inputRef = React.useRef(null);
    const route = async q => {
      const target = String(q || "").trim();
      if (!target) return;
      remember(target);
      setRecent(recentList());
      setText("");
      document.activeElement?.blur?.();
      const here = has ? `${lat.toFixed(6)},${lng.toFixed(6)}` : center;
      setSearching(true);
      const found = await findPlace(target, here);
      setSearching(false);
      setPoint(found);
      setDest(target);
      recenter();
    };
    const pointFor = provider === "yandex" ? point : null;
    const src = mapEmbedUrl(provider, center, dest, mapStyle, pointFor)
      .replace(/daddr=[^&]*/, m => (point && provider !== "yandex" ? `daddr=${point.lat.toFixed(6)},${point.lng.toFixed(6)}` : m));
    const dark = mapStyle !== "Light" && mapStyle !== "Satellite";
    const name = provider === "yandex" ? "Yandex Haritalar" : "Google Haritalar";
    const btn = (label, onClick, color, extra = {}) => h("button", {onClick, className: "font-black uppercase tracking-widest",
      style: {borderRadius: 12, padding: "9px 12px", fontSize: 11, color, border: `1px solid ${color}55`, background: `${color}1a`, ...extra}}, label);
    if (navigating && point) return h(Navigation, {lat, lng, speed, heading, accuracy, target: point, mapStyle,
      onExit: () => { setNavigating(false); recenter(); }});
    return h("div", {style: {position: "absolute", inset: 0, background: "#0b0b0d"}},
      h("iframe", {key: src, src, title: name, loading: "eager", referrerPolicy: "no-referrer-when-downgrade",
        onLoad: () => setLoading(false), allowFullScreen: true,
        style: {position: "absolute", inset: 0, width: "100%", height: "100%", border: 0,
          filter: dark ? "invert(.92) hue-rotate(180deg) brightness(.95) contrast(.9)" : "none"}}),
      loading && h("div", {style: {position: "absolute", inset: 0, display: "flex", alignItems: "center", justifyContent: "center",
        color: "var(--color-text-secondary)", fontSize: 13, pointerEvents: "none"}}, name + " yükleniyor…"),
      // controls (same reading scale as the other pages)
      h("div", {style: {position: "absolute", top: 12, left: 12, right: 12, transform: `scale(${scale || 1})`, transformOrigin: "top left",
        width: `calc(${100 / (scale || 1)}% - ${24 / (scale || 1)}px)`, maxWidth: 420, pointerEvents: "none"}},
        h("div", {className: "card-elegant", style: {padding: 12, borderRadius: 18, background: "rgba(10,10,12,.88)", backdropFilter: "blur(8px)",
          pointerEvents: "auto"}},
          setProvider && h("div", {style: {display: "flex", gap: 4, marginBottom: 8, padding: 3, borderRadius: 12, background: "#111114",
            border: "1px solid #2a2a30"}},
            ...[["google", "Google"], ["yandex", "Yandex"]].map(([id, label]) => h("button", {key: id,
              onClick: () => { if (id !== provider) { setProvider(id); setLoading(true); } },
              className: "font-black uppercase tracking-widest",
              style: {flex: 1, padding: "7px 0", borderRadius: 9, fontSize: 11,
                color: id === provider ? "#fff" : "#8a8a8e",
                background: id === provider ? (id === "yandex" ? "#d4241c" : "var(--color-accent-blue)") : "transparent"}}, label))),
          h("form", {onSubmit: e => {
              e.preventDefault();
              // Always usable: with an empty box the button opens the keyboard instead of doing nothing.
              if (text.trim()) route(text); else inputRef.current?.focus();
            }, style: {display: "flex", gap: 8}},
            h("input", {ref: inputRef, value: text, onChange: e => setText(e.target.value), placeholder: "Nereye? (adres veya yer)", enterKeyHint: "go",
              style: {flex: 1, minWidth: 0, background: "#111114", border: "1px solid #2a2a30", borderRadius: 12, color: "#fff",
                padding: "10px 12px", fontSize: 15, outline: "none"}}),
            h("button", {type: "submit", disabled: searching, className: "font-black uppercase",
              style: {borderRadius: 12, padding: "0 16px", fontSize: 12, color: "#fff", background: "var(--color-accent-orange)",
                opacity: searching ? .6 : 1}}, searching ? "…" : "Rota")),
          dest && h("div", {style: {display: "flex", alignItems: "center", gap: 8, marginTop: 8}},
            h("div", {style: {flex: 1, minWidth: 0, fontSize: 12, color: "#fff", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap"}},
              h("span", {style: {color: "var(--color-accent-orange)", fontWeight: 800}}, "Hedef: "), point ? point.label : dest),
            btn("Temizle", () => { setDest(""); setPoint(null); setLoading(true); }, "#a1a1aa", {padding: "6px 10px"})),
          dest && !searching && (point
            ? h("button", {onClick: () => has && setNavigating(true), className: "font-black uppercase tracking-widest",
                style: {width: "100%", marginTop: 10, padding: "13px 0", borderRadius: 14, fontSize: 14, color: "#fff",
                  background: has ? "#16a34a" : "#3a3a40", boxShadow: has ? "0 4px 18px rgba(22,163,74,.35)" : "none"}},
                has ? "▶  Navigasyonu başlat" : "GPS bekleniyor…")
            : h("div", {style: {marginTop: 8, fontSize: 12, color: "#fca5a5"}},
                "Bu yer bulunamadı, navigasyon için daha açık bir adres yaz.")),
          searching && h("div", {style: {marginTop: 8, fontSize: 12, color: "var(--color-text-secondary)"}}, "Hedef aranıyor…"),
          !dest && recent.length > 0 && h("div", {style: {display: "flex", flexWrap: "wrap", gap: 6, marginTop: 8}},
            ...recent.map(item => h("button", {key: item, onClick: () => route(item), style: {fontSize: 12, color: "#cfd3da",
              padding: "5px 9px", borderRadius: 999, background: "rgba(255,255,255,.06)", maxWidth: "100%", overflow: "hidden",
              textOverflow: "ellipsis", whiteSpace: "nowrap"}}, "↻ " + item))))),
      // bottom-right: back to my position + GPS accuracy
      h("div", {style: {position: "absolute", right: 12, bottom: 16, display: "flex", flexDirection: "column", alignItems: "flex-end", gap: 8,
        transform: `scale(${scale || 1})`, transformOrigin: "bottom right"}},
        has && Number.isFinite(accuracy) && h("div", {className: "font-mono font-bold", style: {fontSize: 11, color: "#fff",
          background: "rgba(10,10,12,.85)", borderRadius: 999, padding: "4px 10px"}}, `GPS ±${Math.round(accuracy)} m`),
        btn(has ? "◎ Konumuma dön" : "GPS bekleniyor", recenter, "#00d1ff", {background: "rgba(10,10,12,.9)", opacity: has ? 1 : .5})));
  };
}

// ---------------------------------------------------------------------------------------
// Fault codes: Turkish meaning of common generic codes, otherwise the code family.
const DTC_TEXT = {
  P0100: "Hava akış (MAF) sensörü devresi", P0101: "Hava akış (MAF) sensörü değer dışı", P0102: "Hava akış sensörü sinyali düşük",
  P0103: "Hava akış sensörü sinyali yüksek", P0105: "Emme manifold basınç (MAP) sensörü devresi", P0106: "MAP sensörü değer dışı",
  P0107: "MAP sensörü sinyali düşük", P0108: "MAP sensörü sinyali yüksek", P0110: "Emme havası sıcaklık sensörü devresi",
  P0112: "Emme havası sıcaklık sensörü sinyali düşük", P0113: "Emme havası sıcaklık sensörü sinyali yüksek",
  P0115: "Motor sıcaklık sensörü devresi", P0116: "Motor sıcaklık sensörü değer dışı", P0117: "Motor sıcaklık sensörü sinyali düşük",
  P0118: "Motor sıcaklık sensörü sinyali yüksek", P0120: "Gaz kelebeği konum sensörü devresi", P0121: "Gaz kelebeği konum sensörü değer dışı",
  P0122: "Gaz kelebeği konum sensörü sinyali düşük", P0123: "Gaz kelebeği konum sensörü sinyali yüksek",
  P0125: "Motor kapalı devreye geçecek sıcaklığa ulaşmıyor", P0128: "Termostat: motor geç ısınıyor",
  P0130: "Oksijen sensörü (1) devresi", P0131: "Oksijen sensörü (1) voltajı düşük", P0132: "Oksijen sensörü (1) voltajı yüksek",
  P0133: "Oksijen sensörü (1) yavaş tepki veriyor", P0134: "Oksijen sensörü (1) sinyal yok", P0135: "Oksijen sensörü (1) ısıtıcı devresi",
  P0136: "Oksijen sensörü (2) devresi", P0141: "Oksijen sensörü (2) ısıtıcı devresi",
  P0171: "Karışım fakir (az yakıt / hava kaçağı)", P0172: "Karışım zengin (fazla yakıt)",
  P0230: "Yakıt pompası devresi", P0261: "1. silindir enjektörü sinyali düşük", P0262: "1. silindir enjektörü sinyali yüksek",
  P0300: "Rastgele / çoklu silindir teklemesi", P0325: "Vuruntu sensörü devresi", P0335: "Krank mili konum sensörü devresi",
  P0336: "Krank mili konum sensörü değer dışı", P0340: "Eksantrik mili konum sensörü devresi",
  P0400: "EGR sistemi", P0420: "Katalitik konvertör verimi düşük", P0430: "Katalitik konvertör (2) verimi düşük",
  P0440: "Buharlaşma (EVAP) sistemi", P0442: "EVAP sisteminde küçük kaçak", P0443: "EVAP boşaltma valfi devresi",
  P0455: "EVAP sisteminde büyük kaçak", P0456: "EVAP sisteminde çok küçük kaçak",
  P0500: "Araç hız sensörü", P0501: "Araç hız sensörü değer dışı", P0505: "Rölanti kontrol sistemi",
  P0506: "Rölanti devri düşük", P0507: "Rölanti devri yüksek", P0560: "Sistem (akü) voltajı",
  P0562: "Sistem voltajı düşük (akü / şarj)", P0563: "Sistem voltajı yüksek (şarj regülatörü)", P0600: "Motor beyni iç haberleşme hatası",
  P0601: "Motor beyni hafıza hatası", P0605: "Motor beyni ROM hatası", P0700: "Şanzıman kontrol sistemi",
  P0705: "Vites konum sensörü devresi", U0100: "Motor beyni ile iletişim kesildi", U0121: "ABS beyni ile iletişim kesildi",
  C0035: "Sol ön tekerlek hız sensörü", C0040: "Sağ ön tekerlek hız sensörü"};
export function dtcText(code) {
  if (!code) return "";
  if (DTC_TEXT[code]) return DTC_TEXT[code];
  const m = /^P030([1-9])$/.exec(code);
  if (m) return `${m[1]}. silindirde tekleme`;
  const inj = /^P020([1-9])$/.exec(code);
  if (inj) return `${inj[1]}. silindir enjektör devresi`;
  const coil = /^P035([1-9])$/.exec(code);
  if (coil) return `${coil[1]}. ateşleme bobini devresi`;
  const kind = code[0], maker = code[1] === "1" || code[1] === "3";
  if (kind === "C") return maker ? "Üreticiye özel şasi kodu (ABS vb.)" : "Şasi (ABS / fren / süspansiyon)";
  if (kind === "B") return "Gövde / elektrik donanımı";
  if (kind === "U") return "Beyinler arası haberleşme ağı";
  if (maker) return "Üreticiye özel motor kodu (servis kataloğuna bak)";
  const group = code[2];
  return {"0": "Yakıt / hava ölçümü", "1": "Yakıt / hava ölçümü", "2": "Yakıt enjeksiyon devresi", "3": "Ateşleme / tekleme",
    "4": "Emisyon kontrolü", "5": "Hız / rölanti kontrolü", "6": "Motor beyni ve çıkış devreleri",
    "7": "Şanzıman", "8": "Şanzıman", "9": "Şanzıman"}[group] || "Motor / şanzıman";
}

// Arıza page: scan on demand, stored + pending codes with meaning, clear with confirmation.
export function dtcPanel(React) {
  const h = React.createElement;
  return function DtcPanel({obd}) {
    const [pressed, setPressed] = React.useState(0);       // time of the last "Arıza tara"
    const [seen, setSeen] = React.useState(false);         // scanner reported "scanning" since then
    const [confirm, setConfirm] = React.useState(false);
    const [cleared, setCleared] = React.useState(0);
    const connected = !!obd.connected;
    React.useEffect(() => { if (pressed && obd.scanState === "scanning") setSeen(true); }, [obd.scanState, pressed]);
    const scanning = connected && (obd.scanState === "scanning" || (pressed && !seen && Date.now() - pressed < 15000));
    const scan = () => {
      if (!connected || scanning) return;
      if (window.KirikoNative?.scanDtc?.()) { setPressed(Date.now()); setSeen(false); }
    };
    const clear = () => {
      setConfirm(false);
      if (window.KirikoNative?.clearDtc?.()) { setCleared(Date.now()); setPressed(Date.now()); setSeen(false); }
    };
    const stored = Array.isArray(obd.dtcs) ? obd.dtcs : null;
    const pending = Array.isArray(obd.pendingDtcs) ? obd.pendingDtcs : [];
    const at = obd.scanAt ? new Date(obd.scanAt).toLocaleTimeString("tr-TR", {hour: "2-digit", minute: "2-digit", second: "2-digit"}) : null;
    const row = (code, color) => h("div", {key: code, style: {display: "flex", gap: 12, alignItems: "center", padding: "10px 12px",
      borderRadius: 12, background: "rgba(0,0,0,.45)", border: "1px solid #222"}},
      h("span", {className: "font-mono font-black", style: {fontSize: 17, color, flex: "none"}}, code),
      h("span", {style: {fontSize: 13, color: "#cfd3da", lineHeight: 1.3}}, dtcText(code)));
    const label = (text, color) => h("div", {className: "font-bold uppercase tracking-widest", style: {fontSize: 11, color, margin: "14px 0 8px"}}, text);
    const button = {width: "100%", padding: "14px 0", borderRadius: 14, fontSize: 14, color: "#fff"};
    let body;
    if (!connected) body = h("div", {style: {fontSize: 14, color: "#8a8a8e", textAlign: "center", padding: "18px 0"}}, "Tarama için önce OBD-II cihazına bağlan.");
    else if (scanning) body = h("div", {style: {fontSize: 15, color: "#00d1ff", textAlign: "center", padding: "18px 0"}}, "Motor beyni taranıyor…");
    else if (stored == null) body = h("div", {style: {fontSize: 14, color: "#fca5a5", textAlign: "center", padding: "18px 0"}},
      obd.scanState === "error" ? "Motor beyni arıza sorgusuna yanıt vermedi. Kontağı açıp tekrar tara." : "Henüz tarama yapılmadı.");
    else body = h("div", null,
      stored.length
        ? h("div", null, label(`Kayıtlı arızalar (${stored.length})`, "#ef4444"),
            h("div", {style: {display: "flex", flexDirection: "column", gap: 8}}, ...stored.map(c => row(c, "#ef4444"))))
        : h("div", {className: "font-black", style: {fontSize: 18, color: "#22c55e", textAlign: "center", padding: "14px 0 4px"}}, "✓ Kayıtlı arıza yok"),
      pending.length
        ? h("div", null, label(`Bekleyen arızalar (${pending.length}) — henüz lamba yakmadı`, "#f59e0b"),
            h("div", {style: {display: "flex", flexDirection: "column", gap: 8}}, ...pending.map(c => row(c, "#f59e0b"))))
        : h("div", {style: {fontSize: 13, color: "#8a8a8e", textAlign: "center", marginTop: 6}}, "Bekleyen arıza yok"),
      cleared > 0 && !!obd.clearState && Date.now() - cleared < 120000 && h("div", {style: {fontSize: 13, marginTop: 12, textAlign: "center",
        color: obd.clearState === "ok" ? "#22c55e" : "#fca5a5"}},
        obd.clearState === "ok" ? "Arıza kayıtları silindi. Sorun sürüyorsa kod tekrar gelir."
          : "Silinemedi. Kontak açık, motor kapalıyken tekrar dene."));
    const canClear = connected && !scanning && !!((stored && stored.length) || pending.length || obd.mil);
    return h("div", null,
      h("button", {onClick: scan, disabled: !connected || scanning, className: "font-black uppercase tracking-widest",
        style: {...button, background: !connected ? "#2a2a30" : scanning ? "#0b5d73" : "var(--color-accent-blue)"}},
        scanning ? "Taranıyor…" : "⟳  Arıza tara"),
      at && h("div", {style: {fontSize: 12, color: "#8a8a8e", textAlign: "center", marginTop: 6}}, `Son tarama: ${at}`),
      body,
      canClear && !confirm && h("button", {onClick: () => setConfirm(true), className: "font-black uppercase tracking-widest",
        style: {...button, marginTop: 16, background: "rgba(239,68,68,.12)", color: "#ef4444", border: "1px solid rgba(239,68,68,.35)"}},
        "Arızaları sil"),
      confirm && h("div", {style: {marginTop: 16, padding: 14, borderRadius: 14, background: "rgba(239,68,68,.1)", border: "1px solid rgba(239,68,68,.4)"}},
        h("div", {style: {fontSize: 14, color: "#fff", lineHeight: 1.4}},
          "Arıza kodları ve arıza lambası silinecek. Bu arızayı tamir etmez; sorun sürüyorsa kod tekrar gelir. Hazırlık (readiness) testleri de sıfırlanır. Kontak açık, motor kapalı olmalı."),
        h("div", {style: {display: "flex", gap: 10, marginTop: 12}},
          h("button", {onClick: clear, className: "font-black uppercase", style: {flex: 1, padding: "12px 0", borderRadius: 12, fontSize: 13, color: "#fff", background: "#dc2626"}}, "Evet, sil"),
          h("button", {onClick: () => setConfirm(false), className: "font-black uppercase", style: {flex: 1, padding: "12px 0", borderRadius: 12, fontSize: 13, color: "#fff", background: "#3a3a40"}}, "Vazgeç"))));
  };
}

// OBD page: which values this motorcycle's ECU actually provides.
const PID_NAMES = [["0C", "Devir"], ["0D", "Hız"], ["05", "Motor sıcaklığı"], ["04", "Motor yükü"],
  ["11", "Gaz kelebeği"], ["45", "Bağıl gaz"], ["47", "Gaz kelebeği B"], ["49", "Gaz pedalı D"], ["4C", "Gaz komutu"],
  ["10", "Hava akışı (MAF)"], ["0B", "Manifold basıncı"], ["0F", "Emme havası sıcaklığı"], ["2F", "Yakıt seviyesi"],
  ["5E", "Yakıt tüketimi"], ["42", "Akü voltajı"], ["01", "Arıza durumu"]];
export function obdSupportCard(React) {
  const h = React.createElement;
  return function ObdSupport({obd}) {
    const list = Array.isArray(obd.supportedPids) ? obd.supportedPids : null;
    const silent = Array.isArray(obd.silentPids) ? obd.silentPids : [];
    const chip = ([pid, name]) => {
      const has = list.includes(pid) && !silent.includes(pid);
      const used = pid === obd.throttleSource;
      return h("span", {key: pid, style: {fontSize: 12, padding: "4px 9px", borderRadius: 999, whiteSpace: "nowrap",
        color: has ? "#fff" : "#6b6b70", background: has ? (used ? "rgba(0,209,255,.22)" : "rgba(34,197,94,.16)") : "rgba(255,255,255,.04)",
        border: `1px solid ${has ? (used ? "rgba(0,209,255,.5)" : "rgba(34,197,94,.35)") : "#222"}`}}, `${has ? "✓" : "✕"} ${name}`);
    };
    return h("div", {style: {padding: 14, height: "100%", overflow: "auto", background: "#050505"}},
      h("div", {className: "font-bold uppercase tracking-widest", style: {fontSize: 11, color: "#8a8a8e", marginBottom: 8}},
        "Motorunun verdiği veriler"),
      !obd.connected || !list
        ? h("div", {style: {fontSize: 13, color: "#8a8a8e"}}, "Bağlanınca motor beyninin hangi verileri desteklediği burada görünür.")
        : h("div", null,
            h("div", {style: {display: "flex", flexWrap: "wrap", gap: 6}}, ...PID_NAMES.map(chip)),
            h("div", {style: {fontSize: 11, color: "#8a8a8e", marginTop: 8, lineHeight: 1.4}},
              `Toplam ${list.length} standart veri. Fren OBD-II'de yoktur; fren göstergesi hızdaki düşüşten tahmin edilir.`)));
  };
}

// ---------------------------------------------------------------------------------------
// In-app turn-by-turn navigation. Route from OSRM on OpenStreetMap data (no key), progress
// from the phone's own GPS, Turkish instructions read by the system voice, automatic
// rerouting when the rider leaves the route, heading-up moving map (Carto/Esri tiles).
const ROUTERS = ["https://routing.openstreetmap.de/routed-car/route/v1/driving/",
  "https://router.project-osrm.org/route/v1/driving/"];
const VOICE_KEY = "kiriko-nav-voice";
const M_LAT = 111320;

function buildRoute(r, dest) {
  const pts = r.geometry.coordinates.map(([lng, lat]) => ({lat, lng}));
  const lat0 = pts[0].lat, lng0 = pts[0].lng, mLng = M_LAT * Math.cos(lat0 * Math.PI / 180);
  const toXY = p => [(p.lng - lng0) * mLng, -(p.lat - lat0) * M_LAT];
  const xy = pts.map(toXY);
  const cum = [0];
  for (let i = 1; i < xy.length; i++) cum.push(cum[i - 1] + Math.hypot(xy[i][0] - xy[i - 1][0], xy[i][1] - xy[i - 1][1]));
  let from = 0;
  const steps = (r.legs?.[0]?.steps || []).map(s => {
    const [mx, my] = toXY({lng: s.maneuver.location[0], lat: s.maneuver.location[1]});
    let best = from, bestD = Infinity;
    for (let i = from; i < xy.length; i++) {
      const d = Math.hypot(xy[i][0] - mx, xy[i][1] - my);
      if (d < bestD) { bestD = d; best = i; }
      if (d < 2) break;
    }
    from = best;
    return {type: s.maneuver.type, modifier: s.maneuver.modifier, exit: s.maneuver.exit,
      name: s.name || s.ref || "", at: cum[best], x: mx, y: my};
  });
  return {pts, xy, cum, total: cum[cum.length - 1], duration: r.duration, steps, lat0, lng0, mLng, toXY, dest};
}

async function fetchRoute(from, to) {
  for (const base of ROUTERS) {
    const abort = new AbortController();
    const timer = setTimeout(() => abort.abort(), 12000);
    try {
      const url = `${base}${from.lng.toFixed(6)},${from.lat.toFixed(6)};${to.lng.toFixed(6)},${to.lat.toFixed(6)}` +
        "?overview=full&geometries=geojson&steps=true&alternatives=false";
      const res = await fetch(url, {signal: abort.signal, credentials: "omit", referrerPolicy: "no-referrer"});
      clearTimeout(timer);
      if (!res.ok) continue;
      const data = await res.json();
      if (data?.code !== "Ok" || !data.routes?.[0]) continue;
      return buildRoute(data.routes[0], to);
    } catch { clearTimeout(timer); }
  }
  return null;
}

// Nearest point of the route: segment index, distance along the route, distance off it.
function locateOnRoute(route, x, y, hint) {
  const scan = (a, b) => {
    let best = null;
    for (let i = a; i < b; i++) {
      const [x1, y1] = route.xy[i], [x2, y2] = route.xy[i + 1];
      const dx = x2 - x1, dy = y2 - y1, len2 = dx * dx + dy * dy;
      const t = len2 ? Math.max(0, Math.min(1, ((x - x1) * dx + (y - y1) * dy) / len2)) : 0;
      const px = x1 + t * dx, py = y1 + t * dy, off = Math.hypot(x - px, y - py);
      if (!best || off < best.off) best = {idx: i, off, along: route.cum[i] + t * Math.sqrt(len2), x: px, y: py,
        dir: Math.atan2(dx, -dy) * 180 / Math.PI};
    }
    return best;
  };
  const n = route.xy.length - 1;
  if (n < 1) return {idx: 0, off: Math.hypot(x - route.xy[0][0], y - route.xy[0][1]), along: 0, x, y, dir: 0};
  const near = scan(Math.max(0, hint - 5), Math.min(n, hint + 400));
  return near && near.off < 40 ? near : scan(0, n);
}

const SIDE = m => m?.includes("left") ? "sol" : m?.includes("right") ? "sağ" : "";
const TURN = {left: "Sola dönün", right: "Sağa dönün", "slight left": "Hafif sola dönün", "slight right": "Hafif sağa dönün",
  "sharp left": "Keskin sola dönün", "sharp right": "Keskin sağa dönün", straight: "Düz devam edin", uturn: "U dönüşü yapın"};
export function navInstruction(s) {
  if (!s) return "";
  const turn = TURN[s.modifier] || "Devam edin", side = SIDE(s.modifier);
  switch (s.type) {
    case "depart": return "Yola çıkın";
    case "arrive": return "Hedefe varacaksınız";
    case "roundabout": case "rotary": return s.exit ? `Dönel kavşakta ${s.exit}. çıkıştan çıkın` : "Dönel kavşağa girin";
    case "roundabout turn": return `Kavşakta ${turn.toLocaleLowerCase("tr")}`;
    case "exit roundabout": case "exit rotary": return "Dönel kavşaktan çıkın";
    case "merge": return side ? `${side === "sol" ? "Soldan" : "Sağdan"} yola katılın` : "Yola katılın";
    case "on ramp": return side ? `${side === "sol" ? "Soldaki" : "Sağdaki"} bağlantı yoluna girin` : "Bağlantı yoluna girin";
    case "off ramp": return side ? `${side === "sol" ? "Soldaki" : "Sağdaki"} çıkıştan çıkın` : "Çıkıştan çıkın";
    case "fork": return side ? `Yol ayrımında ${side === "sol" ? "soldan" : "sağdan"} devam edin` : "Yol ayrımında devam edin";
    case "end of road": return `Yolun sonunda ${turn.toLocaleLowerCase("tr")}`;
    case "new name": case "continue": case "notification": case "use lane":
      return !s.modifier || s.modifier === "straight" ? "Düz devam edin" : turn;
    default: return turn;
  }
}
export function navDistance(m) {
  if (m >= 950) return `${(m / 1000).toFixed(m >= 9500 ? 0 : 1).replace(".", ",")} km`;
  return `${Math.max(10, Math.round(m / (m >= 200 ? 50 : 10)) * (m >= 200 ? 50 : 10))} m`;
}
const sayDistance = m => navDistance(m).replace(" km", " kilometre").replace(" m", " metre");

function maneuverIcon(h, s, size = 64) {
  const stroke = {fill: "none", stroke: "#fff", strokeWidth: 9, strokeLinecap: "round", strokeLinejoin: "round"};
  const head = (x, y, a) => {
    const r = a * Math.PI / 180, p = (dx, dy) => `${x + dx * Math.cos(r) - dy * Math.sin(r)},${y + dx * Math.sin(r) + dy * Math.cos(r)}`;
    return h("polygon", {points: `${p(0, -16)} ${p(-13, 4)} ${p(13, 4)}`, fill: "#fff"});
  };
  let body;
  if (s?.type === "arrive") {
    body = [h("path", {key: 1, d: "M34 88 V16", ...stroke}), h("path", {key: 2, d: "M38 18 H72 L64 30 L72 42 H38 Z", fill: "#ff6a1a"})];
  } else if (s?.modifier === "uturn") {
    body = [h("path", {key: 1, d: "M64 88 V44 A16 16 0 0 0 32 44 V62", ...stroke}), h("g", {key: 2}, head(32, 70, 180))];
  } else {
    const a = {left: -90, right: 90, "slight left": -40, "slight right": 40, "sharp left": -135, "sharp right": 135}[s?.modifier] || 0;
    const round = s?.type === "roundabout" || s?.type === "rotary";
    const r = a * Math.PI / 180, bx = 50, by = round ? 50 : 54, len = 30;
    const ex = bx + len * Math.sin(r), ey = by - len * Math.cos(r);
    body = [round && h("circle", {key: 0, cx: 50, cy: 50, r: 15, ...stroke, strokeWidth: 6, opacity: .6}),
      h("path", {key: 1, d: `M50 90 V${by} L${ex.toFixed(1)} ${ey.toFixed(1)}`, ...stroke}),
      h("g", {key: 2}, head(ex + 4 * Math.sin(r), ey - 4 * Math.cos(r), a))];
  }
  return h("svg", {viewBox: "0 0 100 100", width: size, height: size}, ...body);
}

// Keyless Esri tile services (base layer, optional label layer, deepest zoom).
const ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services/";
function tileLayers(style) {
  if (style === "Satellite") return {max: 18, layers: ["World_Imagery"]};
  if (style === "Light") return {max: 18, layers: ["World_Street_Map"]};
  return {max: 16, layers: ["Canvas/World_Dark_Gray_Base", "Canvas/World_Dark_Gray_Reference"]};
}
const tileUrl = (layer, z, x, y) => `${ESRI}${layer}/MapServer/tile/${z}/${y}/${x}`;

function navMap(React) {
  const h = React.createElement;
  return function NavMap({route, pos, rot, kmh, mapStyle, progress}) {
    const box = React.useRef(null);
    const [size, setSize] = React.useState({w: 400, h: 600});
    React.useEffect(() => {
      const el = box.current;
      if (!el) return;
      const fit = () => setSize({w: el.clientWidth || 400, h: el.clientHeight || 600});
      fit();
      const ro = new ResizeObserver(fit);
      ro.observe(el);
      return () => ro.disconnect();
    }, []);
    const {w, h: H} = size;
    const range = Math.max(180, Math.min(800, 150 + kmh * 6));          // metres ahead shown
    const kTarget = (H * 0.62) / range;                                  // px per metre
    // Glide between GPS fixes (about 1 s apart) instead of jumping.
    const [cam, setCam] = React.useState({x: pos[0], y: pos[1], r: rot, k: kTarget});
    const camRef = React.useRef(cam);
    React.useEffect(() => {
      const from = {...camRef.current}, to = {x: pos[0], y: pos[1], r: rot, k: kTarget};
      const jump = Math.hypot(to.x - from.x, to.y - from.y) > 300;
      const start = performance.now(), span = jump ? 0 : 950;
      let id;
      const tick = now => {
        const t = span ? Math.min(1, (now - start) / span) : 1;
        const c = {x: from.x + (to.x - from.x) * t, y: from.y + (to.y - from.y) * t,
          r: from.r + (to.r - from.r) * t, k: from.k + (to.k - from.k) * t};
        camRef.current = c;
        setCam(c);
        if (t < 1) id = requestAnimationFrame(tick);
      };
      id = requestAnimationFrame(tick);
      return () => cancelAnimationFrame(id);
    }, [pos[0], pos[1], rot, kTarget]);
    const k = cam.k;
    const cx = w / 2, cy = H * 0.7;
    // tiles around the rider, in route-local metres
    const lat = route.lat0 - cam.y / M_LAT, lng = route.lng0 + cam.x / route.mLng;
    const cos = Math.cos(lat * Math.PI / 180);
    const {max, layers} = tileLayers(mapStyle);
    const z = Math.max(12, Math.min(max, Math.round(Math.log2(40075016 * cos * k / 320))));
    const n = 2 ** z;
    const tx = Math.floor((lng + 180) / 360 * n);
    const latR = lat * Math.PI / 180;
    const ty = Math.floor((1 - Math.log(Math.tan(latR) + 1 / Math.cos(latR)) / Math.PI) / 2 * n);
    const tileM = 40075016 * cos / n;
    const reach = Math.ceil(Math.hypot(w, H) / (tileM * k) / 2) + 1;
    const tLng = x => x / n * 360 - 180, tLat = y => Math.atan(Math.sinh(Math.PI * (1 - 2 * y / n))) * 180 / Math.PI;
    const tiles = [];
    layers.forEach(layer => {
      for (let dy = -reach; dy <= reach; dy++) for (let dx = -reach; dx <= reach; dx++) {
        const x = tx + dx, y = ty + dy;
        if (y < 0 || y >= n) continue;
        const xw = ((x % n) + n) % n;
        const X1 = (tLng(x) - route.lng0) * route.mLng, X2 = (tLng(x + 1) - route.lng0) * route.mLng;
        const Y1 = -(tLat(y) - route.lat0) * M_LAT, Y2 = -(tLat(y + 1) - route.lat0) * M_LAT;
        tiles.push(h("image", {key: `${layer}/${z}/${x}/${y}`, href: tileUrl(layer, z, xw, y), x: X1, y: Y1,
          width: X2 - X1 + 0.5 / k, height: Y2 - Y1 + 0.5 / k, preserveAspectRatio: "none"}));
      }
    });
    const ahead = [[progress.x, progress.y], ...route.xy.slice(progress.idx + 1)].map(p => p.join(",")).join(" ");
    const behind = [...route.xy.slice(0, progress.idx + 1), [progress.x, progress.y]].map(p => p.join(",")).join(" ");
    const end = route.xy[route.xy.length - 1];
    const line = {fill: "none", strokeLinecap: "round", strokeLinejoin: "round"};
    const dark = mapStyle !== "Light";
    return h("div", {ref: box, style: {position: "absolute", inset: 0, overflow: "hidden", background: dark ? "#0e0e11" : "#e8e8e8"}},
      h("svg", {width: w, height: H, viewBox: `0 0 ${w} ${H}`, style: {display: "block"}},
        h("g", {transform: `translate(${cx} ${cy}) rotate(${-cam.r}) scale(${k}) translate(${-cam.x} ${-cam.y})`},
          ...tiles,
          h("polyline", {points: behind, ...line, stroke: dark ? "#666" : "#999", strokeWidth: 7 / k}),
          // not on the route yet (e.g. parked off the road): dashed link to where it starts
          progress.off > 15 && h("line", {x1: pos[0], y1: pos[1], x2: progress.x, y2: progress.y, stroke: "#00d1ff",
            strokeWidth: 5 / k, strokeDasharray: `${10 / k} ${9 / k}`, strokeLinecap: "round"}),
          h("polyline", {points: ahead, ...line, stroke: "#04121f", strokeWidth: 15 / k, opacity: .55}),
          h("polyline", {points: ahead, ...line, stroke: "#ff6a1a", strokeWidth: 10 / k}),
          h("circle", {cx: end[0], cy: end[1], r: 9 / k, fill: "#fff", stroke: "#ff6a1a", strokeWidth: 4 / k})),
        h("g", {transform: `translate(${cx},${cy})`},
          h("circle", {r: 24, fill: "rgba(0,209,255,.18)"}),
          h("polygon", {points: "0,-17 13,13 0,6 -13,13", fill: "#00d1ff", stroke: "#fff", strokeWidth: 3, strokeLinejoin: "round"}))));
  };
}

export function navigationView(React) {
  const h = React.createElement;
  const NavMap = navMap(React);
  return function NavigationView({lat, lng, speed, heading, accuracy, target, mapStyle, onExit}) {
    const [route, setRoute] = React.useState(null);
    const [status, setStatus] = React.useState("loading");   // loading | ok | error | rerouting | arrived
    const [voice, setVoice] = React.useState(() => localStorage.getItem(VOICE_KEY) !== "off");
    const [view, setView] = React.useState(null);
    const st = React.useRef({hint: 0, spoken: {}, offCount: 0, lastRoute: 0, rot: 0, last: null, routing: false});
    const voiceRef = React.useRef(voice);
    voiceRef.current = voice;
    const say = text => { if (voiceRef.current) window.KirikoNative?.speak?.(text); };
    const has = Number.isFinite(lat) && Number.isFinite(lng);

    const plan = React.useCallback(async (reroute) => {
      if (!has || st.current.routing) return;
      st.current.routing = true;
      st.current.lastRoute = Date.now();
      setStatus(reroute ? "rerouting" : "loading");
      const r = await fetchRoute({lat, lng}, target);
      st.current.routing = false;
      if (!r) { if (!reroute) setStatus("error"); else setStatus("ok"); return; }
      r.snap = Math.hypot(...r.toXY({lat, lng}));          // rider → start of the drivable route
      Object.assign(st.current, {hint: 0, spoken: {}, offCount: 0, onRoute: false});
      setRoute(r);
      setStatus("ok");
      const first = r.steps[1];
      say(`${reroute ? "Yeni rota. " : "Navigasyon başladı. "}${navDistance(r.total).replace(" km", " kilometre").replace(" m", " metre")}, ` +
        `${Math.max(1, Math.round(r.duration / 60))} dakika. ` +
        (first ? `${sayDistance(first.at)} sonra ${navInstruction(first).toLocaleLowerCase("tr")}` : ""));
    }, [has, lat, lng, target]);

    React.useEffect(() => { plan(false); }, [has]);
    React.useEffect(() => {
      window.KirikoNative?.keepAwake?.(true);
      return () => {
        window.KirikoNative?.stopSpeaking?.();
        if (!window.__kirikoWake) window.KirikoNative?.keepAwake?.(false);
      };
    }, []);

    // progress on every GPS fix
    React.useEffect(() => {
      if (!route || !has || status === "arrived") return;
      const s = st.current;
      const [x, y] = route.toXY({lat, lng});
      const p = locateOnRoute(route, x, y, s.hint);
      s.hint = p.idx;
      const kmh = Math.max(0, speed || 0), ms = kmh / 3.6;
      // heading: GPS course when moving, else movement since last fix, else the road direction
      let dir = p.off > 30 ? Math.atan2(p.x - x, -(p.y - y)) * 180 / Math.PI : p.dir;   // face the route
      if (kmh > 6 && Number.isFinite(heading)) dir = heading;
      else if (s.last && Math.hypot(x - s.last[0], y - s.last[1]) > 8) dir = Math.atan2(x - s.last[0], -(y - s.last[1])) * 180 / Math.PI;
      if (!s.last || Math.hypot(x - s.last[0], y - s.last[1]) > 8) s.last = [x, y];
      const delta = ((dir - s.rot) % 360 + 540) % 360 - 180;
      s.rot += delta;
      const remaining = Math.max(0, route.total - p.along);
      const toEnd = Math.hypot(x - route.xy[route.xy.length - 1][0], y - route.xy[route.xy.length - 1][1]);
      if (remaining < 25 || toEnd < 25) {
        setStatus("arrived");
        say("Hedefe ulaştınız.");
        setView({p, x, y, rot: s.rot, kmh, remaining: 0, next: null, dist: 0});
        return;
      }
      // off route → recalculate (needs a few fixes in a row, at most every 10 s)
      // Until the rider first reaches the route, being as far from it as at the start is normal
      // (the router starts on the nearest drivable road), so it is no reason to recalculate.
      if (p.off < 30) s.onRoute = true;
      const limit = Math.max(45, (accuracy || 0) * 1.5, s.onRoute ? 0 : route.snap + 40);
      s.offCount = p.off > limit ? s.offCount + 1 : 0;
      if (s.offCount >= 3 && Date.now() - s.lastRoute > 10000) { say("Rota yeniden hesaplanıyor."); plan(true); }
      // next real manoeuvre (a street simply changing its name is not one)
      const trivial = m => (m.type === "new name" || m.type === "continue" || m.type === "notification")
        && (!m.modifier || m.modifier === "straight");
      const nextIdx = route.steps.findIndex((m, i) => i > 0 && m.at > p.along + 3 && (!trivial(m) || m.type === "arrive"));
      const next = nextIdx > 0 ? route.steps[nextIdx] : null;
      const dist = next ? next.at - p.along : remaining;
      if (next && s.offCount === 0) {
        const far = Math.max(250, Math.min(1000, ms * 25)), near = Math.max(40, Math.min(200, ms * 7));
        const key = nextIdx, spoken = s.spoken[key] || (s.spoken[key] = {});
        const text = navInstruction(next).toLocaleLowerCase("tr");
        const after = route.steps[nextIdx + 1];
        const chain = after && after.at - next.at < 120 && after.type !== "arrive" ? `, ardından ${navInstruction(after).toLocaleLowerCase("tr")}` : "";
        if (dist <= near && !spoken.near) { spoken.near = spoken.far = true; say(navInstruction(next) + chain); }
        else if (dist <= far && dist > near * 2 && !spoken.far) { spoken.far = true; say(`${sayDistance(dist)} sonra ${text}`); }
      }
      setView({p, x, y, rot: s.rot, kmh, remaining, next, nextIdx, dist});
    }, [route, lat, lng, speed, heading]);

    const toggleVoice = () => {
      const on = !voice;
      setVoice(on);
      localStorage.setItem(VOICE_KEY, on ? "on" : "off");
      if (!on) window.KirikoNative?.stopSpeaking?.();
    };
    const exit = () => { window.KirikoNative?.stopSpeaking?.(); onExit(); };
    const pill = (label, onClick, color) => h("button", {onClick, className: "font-black uppercase tracking-widest",
      style: {borderRadius: 14, padding: "12px 16px", fontSize: 13, color: "#fff", background: color}}, label);
    const panel = {background: "rgba(10,10,12,.92)", border: "1px solid #2a2a30", borderRadius: 20, backdropFilter: "blur(8px)"};

    if (!route || !view) {
      const msg = !has ? "GPS konumu bekleniyor…" : status === "error" ? "Rota alınamadı. İnternet bağlantını kontrol et." : "Rota hesaplanıyor…";
      return h("div", {style: {position: "absolute", inset: 0, background: "#0b0b0d", display: "flex", flexDirection: "column",
        alignItems: "center", justifyContent: "center", gap: 16, color: "#fff", fontSize: 16, padding: 24, textAlign: "center"}},
        h("div", null, msg),
        h("div", {style: {display: "flex", gap: 10}},
          status === "error" && pill("Tekrar dene", () => plan(false), "var(--color-accent-orange)"),
          pill("Çık", exit, "#3a3a40")));
    }
    const {next, dist, remaining, kmh} = view;
    const arrived = status === "arrived";
    const mins = Math.max(0, Math.round(route.duration * (remaining / Math.max(1, route.total)) / 60));
    const eta = new Date(Date.now() + mins * 60000).toLocaleTimeString("tr-TR", {hour: "2-digit", minute: "2-digit"});
    const step = arrived ? {type: "arrive"} : next;
    return h("div", {style: {position: "absolute", inset: 0, background: "#0b0b0d"}},
      h(NavMap, {route, pos: [view.x, view.y], rot: view.rot, kmh, mapStyle, progress: view.p}),
      // maneuver
      h("div", {style: {position: "absolute", top: 10, left: 10, right: 10, display: "flex", alignItems: "center", gap: 14,
        padding: "12px 16px", ...panel, background: arrived ? "rgba(22,120,60,.95)" : "rgba(10,10,12,.92)"}},
        h("div", {style: {flex: "none", width: 70, height: 70, borderRadius: 16, background: "var(--color-accent-orange)",
          display: "flex", alignItems: "center", justifyContent: "center"}}, maneuverIcon(h, step, 58)),
        h("div", {style: {flex: 1, minWidth: 0}},
          h("div", {className: "font-black", style: {fontSize: 34, lineHeight: 1, color: "#fff"}},
            arrived ? "Varıldı" : navDistance(dist)),
          h("div", {className: "font-bold", style: {fontSize: 18, color: "#fff", marginTop: 4}},
            arrived ? "Hedefe ulaştınız" : navInstruction(step)),
          !arrived && step?.name && h("div", {style: {fontSize: 15, color: "#b8bcc4", marginTop: 2, overflow: "hidden",
            textOverflow: "ellipsis", whiteSpace: "nowrap"}}, step.name))),
      status === "rerouting" && h("div", {className: "font-bold", style: {position: "absolute", top: 112, left: "50%",
        transform: "translateX(-50%)", padding: "6px 14px", borderRadius: 999, background: "#d4241c", color: "#fff", fontSize: 13,
        whiteSpace: "nowrap"}}, "Rota yeniden hesaplanıyor…"),
      // speed
      h("div", {style: {position: "absolute", left: 10, bottom: 96, width: 74, height: 74, borderRadius: 999, ...panel,
        display: "flex", flexDirection: "column", alignItems: "center", justifyContent: "center", color: "#fff"}},
        h("div", {className: "font-black", style: {fontSize: 26, lineHeight: 1}}, Math.round(kmh)),
        h("div", {style: {fontSize: 10, color: "#9a9aa0", fontWeight: 700}}, "KM/H")),
      // trip summary + controls
      h("div", {style: {position: "absolute", left: 10, right: 10, bottom: 10, display: "flex", alignItems: "center", gap: 10,
        padding: "10px 12px", ...panel}},
        h("div", {style: {flex: 1, minWidth: 0, display: "flex", gap: 14, alignItems: "baseline", color: "#fff"}},
          h("div", null, h("span", {className: "font-black", style: {fontSize: 24, color: "#39d98a"}}, mins), h("span", {style: {fontSize: 13, color: "#9a9aa0"}}, " dk")),
          h("div", null, h("span", {className: "font-black", style: {fontSize: 20}}, navDistance(remaining))),
          h("div", {style: {fontSize: 14, color: "#9a9aa0"}}, eta)),
        h("button", {onClick: toggleVoice, style: {width: 46, height: 46, borderRadius: 14, background: "#1d1d22", color: "#fff",
          fontSize: 20}}, voice ? "🔊" : "🔇"),
        pill("Bitir", exit, "#d4241c")));
  };
}

// Horizontal dilution of precision from the sky geometry of the satellites used in the fix.
export function horizontalDop(directions) {
  if (directions.length < 4) return NaN;
  const m = Array.from({length: 4}, (_, row) => { const r = new Array(8).fill(0); r[4 + row] = 1; return r; });
  for (const {az, el} of directions) {
    const a = az * Math.PI / 180, e = el * Math.PI / 180;
    const line = [Math.cos(e) * Math.sin(a), Math.cos(e) * Math.cos(a), Math.sin(e), 1];
    for (let i = 0; i < 4; i++) for (let j = 0; j < 4; j++) m[i][j] += line[i] * line[j];
  }
  for (let c = 0; c < 4; c++) {
    let pivot = c;
    for (let r = c + 1; r < 4; r++) if (Math.abs(m[r][c]) > Math.abs(m[pivot][c])) pivot = r;
    const d = m[pivot][c];
    if (!Number.isFinite(d) || Math.abs(d) < 1e-9) return NaN;
    [m[c], m[pivot]] = [m[pivot], m[c]];
    for (let j = 0; j < 8; j++) m[c][j] /= d;
    for (let i = 0; i < 4; i++) {
      if (i === c) continue;
      const f = m[i][c];
      for (let j = 0; j < 8; j++) m[i][j] -= f * m[c][j];
    }
  }
  return Math.sqrt(m[0][4] + m[1][5]);
}

const C = {blue: "var(--color-accent-blue)", orange: "var(--color-accent-orange)", green: "var(--color-safe-green)",
  red: "var(--color-danger)", muted: "var(--color-text-secondary)", border: "var(--color-border-main)"};

export function gpsPage(React) {
  const h = React.createElement;
  const label = (text, color = C.muted) => h("div", {className: "font-bold uppercase tracking-widest",
    style: {fontSize: 9, color, marginBottom: 4}}, text);
  const box = (title, value, color, extra = {}) => h("div", {className: "card-elegant",
    style: {padding: "10px 12px", borderRadius: 16, ...extra}}, label(title),
    h("div", {className: "font-black font-mono", style: {fontSize: 20, color, lineHeight: 1.15, whiteSpace: "pre-line"}}, value));
  const button = (text, onClick) => h("button", {onClick, className: "font-bold uppercase tracking-widest",
    style: {width: "100%", padding: "10px 0", borderRadius: 12, fontSize: 10, color: C.blue,
      border: "1px solid rgba(0,209,255,.3)", background: "rgba(0,209,255,.1)", marginTop: 8}}, text);

  return function GpsPage({phone, unit}) {
    const native = typeof window.KirikoNative?.gnss === "function";
    const [gnss, setGnss] = React.useState(null);
    React.useEffect(() => {
      if (!native) return;
      const receive = ({detail}) => setGnss(detail);
      window.addEventListener("kiriko-gnss", receive);
      window.KirikoNative.gnss(true);
      return () => { window.removeEventListener("kiriko-gnss", receive); window.KirikoNative.gnss(false); };
    }, [native]);

    const sats = (gnss?.satellites || []).filter(s => Number.isFinite(s.az) && s.el >= 0 && s.el <= 90);
    const used = sats.filter(s => s.used);
    const fix = native ? gnss?.fix : (phone.lat != null ? {lat: phone.lat, lng: phone.lng, accuracy: phone.accuracy,
      speed: phone.speed, altitude: phone.alt} : null);
    const hdop = React.useMemo(() => horizontalDop(used), [gnss]);
    const mph = unit === "MPH";

    let status = "GPS sinyali bekleniyor", ok = false;
    if (native && gnss) {
      if (!gnss.supported) status = "GPS donanımı yok";
      else if (!gnss.permitted) status = "Kesin konum izni gerekli";
      else if (!gnss.enabled) status = "Telefonun konum ayarı kapalı";
    }
    if (fix) { ok = true; status = `GPS aktif (${fix.altitude != null ? "3D" : "2D"} Fix)`; }

    const fmt = (v, digits, suffix) => Number.isFinite(v) ? `${v.toFixed(digits)}${suffix}` : "—";
    const coords = fix ? `${Math.abs(fix.lat).toFixed(6)}° ${fix.lat < 0 ? "S" : "N"}\n${Math.abs(fix.lng).toFixed(6)}° ${fix.lng < 0 ? "W" : "E"}` : "—";
    const speed = fix && Number.isFinite(fix.speed) ? (mph ? fix.speed * 0.621371 : fix.speed) : NaN;
    const heading = fix?.bearing;
    const compass = Number.isFinite(heading) ? ["K", "KD", "D", "GD", "G", "GB", "B", "KB"][Math.round(heading / 45) % 8] : "";

    const wide = isWide();
    const R = 82, cx = 100, cy = 100;
    const sky = h("svg", {viewBox: "0 0 200 200", style: {width: "100%", height: "auto", display: "block", maxHeight: wide ? "58vh" : undefined}},
      ...[1, 2, 3, 4].map(i => h("circle", {key: "r" + i, cx, cy, r: R * i / 4, fill: "none", stroke: C.blue, strokeOpacity: .3})),
      ...[0, 45, 90, 135, 180, 225, 270, 315].map(a => {
        const r = a * Math.PI / 180;
        return h("line", {key: "l" + a, x1: cx, y1: cy, x2: cx + Math.sin(r) * R, y2: cy - Math.cos(r) * R, stroke: C.blue, strokeOpacity: .2});
      }),
      ...[["N", 0, -R - 9, C.orange], ["E", R + 9, 0, "#fff"], ["S", 0, R + 10, "#fff"], ["W", -R - 9, 0, "#fff"]].map(([t, x, y, f]) =>
        h("text", {key: t, x: cx + x, y: cy + y, fill: f, fontSize: 11, fontWeight: 900, textAnchor: "middle", dominantBaseline: "middle"}, t)),
      ...sats.map(s => {
        const a = s.az * Math.PI / 180, d = R * (1 - s.el / 90);
        const x = cx + Math.sin(a) * d, y = cy - Math.cos(a) * d, f = s.used ? C.green : C.blue;
        return h("g", {key: s.system + s.id, opacity: s.used ? 1 : .6},
          h("circle", {cx: x, cy: y, r: 4, fill: f}),
          h("text", {x, y: y - 8, fill: f, fontSize: 8, fontWeight: 700, textAnchor: "middle"}, s.id));
      }));

    const bars = [...sats].sort((a, b) => b.cn0 - a.cn0).slice(0, 24);
    const step = 300 / Math.max(bars.length, 1);
    const signal = h("svg", {viewBox: "0 0 300 70", preserveAspectRatio: "none", style: {width: "100%", height: 70, display: "block"}},
      ...[1, 2, 3].map(i => h("line", {key: "g" + i, x1: 0, x2: 300, y1: 70 * i / 4, y2: 70 * i / 4, stroke: C.blue, strokeOpacity: .15})),
      ...bars.map((s, i) => {
        const height = 70 * Math.min(Math.max(s.cn0, 0), 55) / 55;
        return h("rect", {key: s.system + s.id, x: step * i + 1.5, y: 70 - height, width: Math.max(step - 3, 1), height,
          fill: s.used ? C.green : C.blue, opacity: s.used ? 1 : .55, rx: 1.5});
      }));

    const actions = [];
    if (native && gnss?.supported && !gnss.permitted) actions.push(button("Kesin konuma izin ver", () => window.KirikoNative.requestLocation()));
    else if (native && gnss?.supported && !gnss.enabled) actions.push(button("Konum ayarlarını aç", () => window.KirikoNative.openLocationSettings()));

    const systems = Object.entries(sats.reduce((all, s) => ({...all, [s.system]: (all[s.system] || 0) + 1}), {}))
      .map(([name, count]) => `${name} ${count}`).join(" · ");

    const skyColumn = h("div", {key: "sky", style: {flex: 1, minWidth: 0}},
      h("div", {style: {display: "flex", gap: 10}},
        h("div", {className: "card-elegant", style: {flex: 1, padding: 8, borderRadius: 16, minWidth: 0}},
          native ? sky : h("div", {style: {color: C.muted, fontSize: 11, padding: 24, textAlign: "center"}}, "Uydu bilgisi yalnızca Android uygulamasında")),
        h("div", {style: {width: 112, display: "flex", flexDirection: "column", gap: 10}},
          box("Uydu", sats.length ? `${used.length}/${sats.length}` : "—", C.orange),
          box("HDOP", fmt(hdop, 1, ""), C.blue),
          box("Hassasiyet", fix && Number.isFinite(fix.accuracy) ? `±${fix.accuracy.toFixed(1)}m` : "—", C.orange))),
      systems && h("div", {className: "font-bold uppercase tracking-widest", style: {fontSize: 9, color: C.muted, margin: "8px 4px 0"}}, systems));
    const dataColumn = h("div", {key: "data", style: {flex: 1, minWidth: 0, marginTop: wide ? 0 : 10}},
      h("div", {className: "card-elegant", style: {padding: 10, borderRadius: 16}}, label("Sinyal gücü (dB-Hz)"), signal),
      h("div", {style: {marginTop: 10}}, box("Koordinatlar (WGS84)", coords, C.blue)),
      h("div", {style: {display: "flex", gap: 10, marginTop: 10}},
        box("Hız", Number.isFinite(speed) ? `${speed.toFixed(1)} ${mph ? "mph" : "km/h"}` : "—", C.orange, {flex: 1}),
        box("Hareket yönü", Number.isFinite(heading) ? `${heading.toFixed(0)}° ${compass}` : "—", C.blue, {flex: 1})),
      h("div", {style: {marginTop: 10}}, box("Yükseklik (GPS)", fix && Number.isFinite(fix.mslAltitude ?? fix.altitude)
        ? `${(fix.mslAltitude ?? fix.altitude).toFixed(1)} m` : "—", C.blue)));

    return h("div", {className: "custom-scrollbar", style: {height: "100%", overflowY: "auto", padding: wide ? "16px 24px 120px" : "24px 24px 120px"}},
      h("div", {style: {display: "flex", alignItems: "center", gap: 16, marginBottom: 12, flexWrap: "wrap"}},
        h("h2", {className: "text-3xl font-black italic tracking-tighter"}, "GPS"),
        h("div", {className: "px-4 py-1.5 rounded-full text-[10px] font-black uppercase tracking-widest border border-accent-blue/30 bg-accent-blue/10 text-accent-blue"}, "UYDU BİLGİSİ"),
        h("div", {className: "font-bold", style: {display: "flex", alignItems: "center", gap: 8, fontSize: 13, color: ok ? C.green : C.orange}},
          h("span", {style: {width: 8, height: 8, borderRadius: 8, background: ok ? C.green : C.orange}}), status)),
      ...actions,
      h("div", {style: {display: wide ? "flex" : "block", gap: 16, marginTop: 12, alignItems: "flex-start"}}, skyColumn, dataColumn));
  };
}

// ---------------------------------------------------------------------------------
// Ride recording and history
// ---------------------------------------------------------------------------------
const LEGACY_TRIPS = "CapacitorStorage.motosense_trips";

function haversineKm(a, b) {
  const r = Math.PI / 180, dl = (b.lat - a.lat) * r, dg = (b.lng - a.lng) * r;
  const h = Math.sin(dl / 2) ** 2 + Math.cos(a.lat * r) * Math.cos(b.lat * r) * Math.sin(dg / 2) ** 2;
  return 12742 * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** Hard braking / acceleration events derived from 1 Hz samples. */
export function tripEvents(samples) {
  const events = [];
  for (let i = 1; i < samples.length; i++) {
    const p = samples[i - 1], c = samples[i], delta = c.s - p.s;
    if (delta < -15) events.push({type: "hard_braking", timestamp: c.t, value: delta, lat: c.lat, lng: c.lng});
    else if (delta > 15) events.push({type: "high_accel", timestamp: c.t, value: delta, lat: c.lat, lng: c.lng});
    if (c.g > 1.8) events.push({type: "high_accel", timestamp: c.t, value: c.g, lat: c.lat, lng: c.lng});
  }
  return events;
}

/** Turns the engine's recording into the trip shape the history screens use. */
export function tripFromRide(ride) {
  const samples = (ride.samples || []).map(s => ({t: s.t, s: s.s || 0, l: s.l || 0, g: s.g || 1,
    lat: s.lat ?? null, lng: s.lng ?? null, ...(s.alt != null ? {alt: s.alt} : {})}));
  const speeds = samples.map(s => s.s);
  const moving = speeds.filter(s => s > 2);
  return {id: String(ride.startTime), startTime: ride.startTime, endTime: ride.endTime,
    duration: Math.max(0, Math.floor((ride.endTime - ride.startTime) / 1000)),
    distance: ride.distance || 0,
    maxSpeed: Math.round(Math.max(ride.maxSpeed || 0, ...speeds, 0)),
    avgSpeed: moving.length ? Math.round(moving.reduce((a, b) => a + b, 0) / moving.length) : 0,
    maxLeanLeft: Math.min(ride.maxLeanLeft || 0, 0), maxLeanRight: Math.max(ride.maxLeanRight || 0, 0),
    maxGForce: Math.max(ride.maxGForce || 1, ...samples.map(s => s.g), 1),
    samples, events: tripEvents(samples)};
}

function loadTrips() {
  const parse = text => { try { const v = JSON.parse(text); return Array.isArray(v) ? v : null; } catch { return null; } };
  if (window.KirikoNative?.loadTrips) {
    const stored = parse(window.KirikoNative.loadTrips());
    if (stored) return stored;
    // First run with file storage: move the old WebView-storage history over.
    const legacy = parse(localStorage.getItem(LEGACY_TRIPS)) || [];
    if (legacy.length && window.KirikoNative.storeTrips(JSON.stringify(legacy))) localStorage.removeItem(LEGACY_TRIPS);
    return legacy;
  }
  return parse(localStorage.getItem(LEGACY_TRIPS)) || [];
}

function storeTrips(trips) {
  const text = JSON.stringify(trips);
  if (window.KirikoNative?.storeTrips) return window.KirikoNative.storeTrips(text);
  try { localStorage.setItem(LEGACY_TRIPS, text); return true; } catch { return false; }
}

export function rideHook(React, phone, useWake, haptics) {
  const native = typeof window.KirikoNative?.startRide === "function";
  const [trips, setTrips] = React.useState(() => loadTrips().map(t => ({...t, events: t.events || []})));
  const [isRecording, setRecording] = React.useState(false);
  const [currentTrip, setCurrentTrip] = React.useState(null);
  const [storageError, setStorageError] = React.useState(false);
  const {request, release} = useWake();
  const latest = React.useRef(phone);
  latest.current = phone;
  const live = React.useRef(null);
  const ready = React.useRef(false);

  React.useEffect(() => {
    if (!ready.current) { ready.current = true; return; }
    setStorageError(!storeTrips(trips));
  }, [trips]);

  const begin = React.useCallback(start => {
    const trip = {id: String(start), startTime: start, maxSpeed: 0, maxLeanLeft: 0, maxLeanRight: 0, maxGForce: 0,
      avgSpeed: 0, duration: 0, distance: 0, samples: [], events: [], _sum: 0, _n: 0, _last: null};
    live.current = trip;
    setCurrentTrip(trip);
    setRecording(true);
    request();
  }, [request]);

  // Re-attach to a ride the engine is still recording, or rescue one cut short.
  React.useEffect(() => {
    if (!native) return;
    try {
      const state = JSON.parse(window.KirikoNative.rideState() || "{}");
      if (state.riding) { begin(state.start); return; }
      const lost = JSON.parse(window.KirikoNative.recoverRide());
      if (lost && lost.samples?.length) setTrips(list => [tripFromRide(lost), ...list]);
    } catch {}
  }, []);

  const startRecording = React.useCallback(() => {
    if (isRecording) return;
    if (native) window.KirikoNative.startRide();
    begin(Date.now());
    haptics?.success?.();
  }, [isRecording, begin]);

  const stopRecording = React.useCallback(() => {
    const trip = live.current;
    if (!trip) return;
    let finished = null;
    if (native) {
      try { const ride = JSON.parse(window.KirikoNative.stopRide()); if (ride) finished = tripFromRide(ride); } catch {}
    }
    if (!finished) {
      const {_sum, _n, _last, ...rest} = trip;
      finished = {...rest, endTime: Date.now(), duration: Math.floor((Date.now() - trip.startTime) / 1000),
        avgSpeed: _n ? Math.round(_sum / _n) : 0, events: tripEvents(trip.samples)};
    }
    setTrips(list => [finished, ...list]);
    live.current = null;
    setCurrentTrip(null);
    setRecording(false);
    release();
    haptics?.medium?.();
  }, [release]);

  const deleteTrip = React.useCallback(id => setTrips(list => list.filter(t => t.id !== id)), []);

  // Live view while the screen is on (the engine keeps the authoritative copy).
  React.useEffect(() => {
    if (!isRecording) return;
    const timer = setInterval(() => {
      const trip = live.current;
      if (!trip) return;
      const {speed, leanAngle, gForce, lat, lng, accuracy} = latest.current;
      let distance = trip.distance;
      if (lat != null && lng != null && (accuracy == null || accuracy <= 50)) {
        if (trip._last && speed >= 2) {
          const d = haversineKm(trip._last, {lat, lng});
          if (d < 0.15) distance += d;
        }
        trip._last = {lat, lng};
      }
      const next = {...trip, distance, _sum: trip._sum + speed, _n: trip._n + 1,
        maxSpeed: Math.max(trip.maxSpeed, speed), maxLeanLeft: Math.min(trip.maxLeanLeft, leanAngle),
        maxLeanRight: Math.max(trip.maxLeanRight, leanAngle), maxGForce: Math.max(trip.maxGForce, gForce),
        duration: Math.floor((Date.now() - trip.startTime) / 1000),
        samples: [...trip.samples, {t: Date.now(), s: speed, l: leanAngle, g: gForce, lat, lng}].slice(-3600)};
      live.current = next;
      setCurrentTrip(next);
    }, 1000);
    return () => clearInterval(timer);
  }, [isRecording]);

  return {trips, isRecording, currentTrip, startRecording, stopRecording, deleteTrip, storageError};
}

/** GPX 1.1 with one track per ride (opens in Strava, Google Earth, OsmAnd …). */
export function tripsToGpx(trips) {
  const esc = s => String(s).replace(/[<&>"]/g, c => ({"<": "&lt;", "&": "&amp;", ">": "&gt;", '"': "&quot;"}[c]));
  const tracks = trips.map(trip => {
    const points = (trip.samples || []).filter(s => s.lat != null && s.lng != null).map(s =>
      `      <trkpt lat="${s.lat}" lon="${s.lng}">${s.alt != null ? `<ele>${s.alt}</ele>` : ""}<time>${new Date(s.t).toISOString()}</time>` +
      `<extensions><kiriko:speed>${s.s}</kiriko:speed><kiriko:lean>${s.l}</kiriko:lean><kiriko:g>${s.g}</kiriko:g></extensions></trkpt>`).join("\n");
    return `  <trk>\n    <name>${esc(new Date(trip.startTime).toLocaleString("tr-TR"))}</name>\n    <trkseg>\n${points}\n    </trkseg>\n  </trk>`;
  }).join("\n");
  return `<?xml version="1.0" encoding="UTF-8"?>\n<gpx version="1.1" creator="Kiriko Panel" xmlns="http://www.topografix.com/GPX/1/1" xmlns:kiriko="https://kiriko.dash/gpx">\n${tracks}\n</gpx>\n`;
}

export function saveGpx(trips) {
  const data = tripsToGpx(trips);
  const name = `kiriko_surusler_${new Date().toISOString().slice(0, 10)}.gpx`;
  if (window.KirikoNative?.saveFile) { window.KirikoNative.saveFile(name, "application/gpx+xml", data); return; }
  const link = document.createElement("a");
  link.href = URL.createObjectURL(new Blob([data], {type: "application/gpx+xml"}));
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

export function saveHistory(trips) {
  const data = JSON.stringify(trips, null, 2);
  if (window.KirikoNative) { window.KirikoNative.saveHistory(data); return; }
  const link = document.createElement("a");
  link.href = URL.createObjectURL(new Blob([data], {type:"application/json"}));
  link.download = "kiriko_history.json";
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

// ---------------------------------------------------------------------------------
// Satellite messaging (RockBLOCK 9603 / Iridium SBD over USB-OTG or the ESP32 bridge).
// The native SatelliteLink owns the modem, the outbox and SOS; this page only shows it.
// ---------------------------------------------------------------------------------
export function satelliteIcon(React) {
  const h = React.createElement;
  return function SatelliteIcon({size = 18}) {
    return h("svg", {width: size, height: size, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor",
      strokeWidth: 2, strokeLinecap: "round", strokeLinejoin: "round"},
      h("path", {d: "M13 7 9 3 5 7l4 4"}), h("path", {d: "m17 11 4 4-4 4-4-4"}),
      h("path", {d: "m8 12 4 4 6-6-4-4Z"}), h("path", {d: "m16 8 3-3"}),
      h("path", {d: "M9 21a6 6 0 0 0-6-6"}), h("path", {d: "M5 21a2 2 0 0 0-2-2"}));
  };
}

const SAT_KINDS = {sos: "SOS", cancel: "SOS iptal (güvendeyim)", ok: "İyiyim", help: "Yardım lazım (acil değil)",
  breakdown: "Arıza – bekliyorum", track: "Konum", custom: "Mesaj"};
const SAT_STATES = {queued: ["Sırada", C.orange], sending: ["Gönderiliyor", C.blue], sent: ["İletildi ✓", C.green],
  failed: ["Gönderilemedi", C.red], cancelled: ["İptal", C.muted]};

function satAgo(ms) {
  if (!Number.isFinite(ms) || ms < 0) return "";
  if (ms < 60_000) return "az önce";
  if (ms < 3_600_000) return `${Math.round(ms / 60_000)} dk önce`;
  if (ms < 86_400_000) return `${Math.floor(ms / 3_600_000)} sa ${Math.round(ms % 3_600_000 / 60_000)} dk önce`;
  return new Date(Date.now() - ms).toLocaleString("tr-TR", {day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit"});
}

export function satellitePage(React) {
  const h = React.createElement;
  const native = () => typeof window.KirikoNative?.satState === "function";
  const label = (text, color = C.muted) => h("div", {className: "font-bold uppercase tracking-widest",
    style: {fontSize: 9, color, marginBottom: 6}}, text);
  const card = (children, extra = {}) => h("div", {className: "card-elegant", style: {padding: 14, borderRadius: 18, marginTop: 12, ...extra}}, ...children);
  const btn = (text, onClick, color = C.blue, extra = {}) => h("button", {onClick, className: "font-bold uppercase tracking-widest",
    style: {padding: "11px 12px", borderRadius: 12, fontSize: 10, color, border: `1px solid ${color}`,
      background: "rgba(255,255,255,.03)", ...extra}}, text);
  const input = {width: "100%", padding: "10px 12px", borderRadius: 12, fontSize: 13, color: "var(--color-text-primary, #fff)",
    background: "rgba(255,255,255,.05)", border: `1px solid ${C.border}`, outline: "none"};

  function SignalBars({value}) {
    return h("div", {style: {display: "flex", alignItems: "flex-end", gap: 3, height: 22}},
      ...[1, 2, 3, 4, 5].map(i => h("div", {key: i, style: {width: 6, height: 4 + i * 3.6, borderRadius: 2,
        background: value >= i ? (value >= 3 ? C.green : C.orange) : "rgba(255,255,255,.12)"}})));
  }

  /** Press and hold to fire: protects SOS (and its cancellation) from a pocket tap. */
  function HoldButton({onFire, hold = 2000, size = 150, color = "#e11d2e", children}) {
    const [progress, setProgress] = React.useState(0);
    const timer = React.useRef(null);
    const stop = () => { clearInterval(timer.current); timer.current = null; setProgress(0); };
    const start = e => {
      e.preventDefault();
      if (timer.current) return;
      const began = Date.now();
      try { navigator.vibrate?.(30); } catch {}
      timer.current = setInterval(() => {
        const p = Math.min(1, (Date.now() - began) / hold);
        setProgress(p);
        if (p >= 1) { stop(); try { navigator.vibrate?.([80, 60, 80]); } catch {} onFire(); }
      }, 40);
    };
    React.useEffect(() => stop, []);
    const r = size / 2 - 6, len = 2 * Math.PI * r;
    return h("div", {onPointerDown: start, onPointerUp: stop, onPointerLeave: stop, onPointerCancel: stop,
      onContextMenu: e => e.preventDefault(),
      style: {position: "relative", width: size, height: size, touchAction: "none", userSelect: "none", cursor: "pointer"}},
      h("svg", {width: size, height: size, style: {position: "absolute", inset: 0, transform: "rotate(-90deg)"}},
        h("circle", {cx: size / 2, cy: size / 2, r, fill: "none", stroke: "rgba(255,255,255,.1)", strokeWidth: 6}),
        h("circle", {cx: size / 2, cy: size / 2, r, fill: "none", stroke: "#fff", strokeWidth: 6,
          strokeDasharray: len, strokeDashoffset: len * (1 - progress), strokeLinecap: "round"})),
      h("div", {style: {position: "absolute", inset: 12, borderRadius: "50%", background: color,
        boxShadow: `0 0 ${18 + progress * 30}px ${color}`, display: "flex", flexDirection: "column",
        alignItems: "center", justifyContent: "center", color: "#fff", transform: `scale(${1 - progress * 0.05})`}}, children));
  }

  /** First tap arms, second tap within 3 s sends (costs credits, so no accidental sends). */
  function ConfirmButton({text, onSend, color = C.blue}) {
    const [armed, setArmed] = React.useState(false);
    React.useEffect(() => { if (!armed) return; const t = setTimeout(() => setArmed(false), 3000); return () => clearTimeout(t); }, [armed]);
    return btn(armed ? "Göndermek için tekrar dokun" : text, () => { if (armed) { setArmed(false); onSend(); } else setArmed(true); },
      armed ? "#fff" : color, {flex: "1 1 140px", background: armed ? color : "rgba(255,255,255,.03)"});
  }

  return function SatellitePage() {
    const [s, setS] = React.useState(() => { try { return native() ? JSON.parse(window.KirikoNative.satState()) : null; } catch { return null; } });
    const [text, setText] = React.useState("");
    const [form, setForm] = React.useState(null);
    const [open, setOpen] = React.useState({setup: false, info: false});
    const [, tick] = React.useState(0);
    React.useEffect(() => {
      if (!native()) return;
      const receive = ({detail}) => setS(detail);
      window.addEventListener("kiriko-sat", receive);
      const clock = setInterval(() => tick(n => n + 1), 15000);
      return () => { window.removeEventListener("kiriko-sat", receive); clearInterval(clock); };
    }, []);
    React.useEffect(() => { if (s && form == null) setForm({name: "", plate: "", note: "", link: true, ...s.settings}); }, [s]);

    const wide = isWide();
    const page = children => h("div", {className: "custom-scrollbar", style: {height: "100%", overflowY: "auto", padding: wide ? "16px 24px 120px" : "24px 20px 120px"}},
      h("div", {style: {display: "flex", alignItems: "center", gap: 12, flexWrap: "wrap"}},
        h("h2", {className: "text-3xl font-black italic tracking-tighter"}, "UYDU"),
        h("div", {className: "px-4 py-1.5 rounded-full text-[10px] font-black uppercase tracking-widest border border-accent-blue/30 bg-accent-blue/10 text-accent-blue"}, "IRIDIUM · ROCKBLOCK"),
        s && h("div", {className: "font-bold", style: {fontSize: 11, color: s.internet ? C.green : C.orange}},
          s.internet ? "● İnternet var" : "● Şebeke/internet yok · uydu kullan")),
      ...children);
    if (!native()) return page([card([h("div", {style: {color: C.muted, fontSize: 12}}, "Uydu mesajlaşması yalnızca Android uygulamasında çalışır.")])]);
    if (!s) return page([card([h("div", {style: {color: C.muted, fontSize: 12}}, "Yükleniyor…")])]);

    const K = window.KirikoNative;
    const ready = s.link === "ready";
    const connecting = s.link === "connecting";
    const linkText = ready ? `Bağlı · ${s.transport === "usb" ? "USB" : "Bluetooth köprü"}` : connecting ? "Bağlanıyor…" : "Uydu cihazı bağlı değil";
    const linkColor = ready ? C.green : connecting ? C.blue : C.orange;
    const queued = (s.outbox || []).filter(m => m.state === "queued" || m.state === "sending").length;
    const saveForm = next => { setForm(next); K.satSettings(JSON.stringify(next)); };

    const connection = card([
      h("div", {style: {display: "flex", alignItems: "center", justifyContent: "space-between", gap: 10}},
        h("div", null, label("Bağlantı"),
          h("div", {className: "font-black", style: {fontSize: 15, color: linkColor}}, linkText),
          ready && h("div", {style: {fontSize: 10, color: C.muted, marginTop: 3}}, [s.model, s.imei && `IMEI ${s.imei}`].filter(Boolean).join(" · "))),
        ready && h("div", {style: {textAlign: "right"}}, label("Uydu sinyali"), h(SignalBars, {value: s.signal}),
          h("div", {style: {fontSize: 9, color: C.muted, marginTop: 3}}, s.signal < 0 ? "ölçülüyor" : `${s.signal}/5`))),
      (s.busy || s.message) && h("div", {style: {marginTop: 10, fontSize: 12, color: s.busy ? C.blue : "var(--color-text-primary, #ddd)"}},
        s.busy ? `⏳ ${s.busy}` : s.message),
      h("div", {style: {display: "flex", gap: 8, marginTop: 12, flexWrap: "wrap"}},
        ready || connecting ? btn("Bağlantıyı kes", () => K.satDisconnect(), C.muted, {flex: 1})
          : h(React.Fragment, null, btn("USB ile bağlan", () => K.satConnect("usb"), C.blue, {flex: 1}),
              btn("Bluetooth köprü", () => K.satConnect("ble"), C.blue, {flex: 1}))),
      ready && s.signal === 0 && h("div", {style: {marginTop: 10, fontSize: 11, color: C.orange}},
        "Sinyal yok: anteni gökyüzünü görecek şekilde aç (ağaç, bina, tünel dışı).")]);

    const sosSince = s.sos && s.sosSince ? satAgo(Date.now() - s.sosSince) : "";
    const sos = card([
      h("div", {style: {display: "flex", gap: 16, alignItems: "center", flexWrap: wide ? "nowrap" : "wrap", justifyContent: "center"}},
        s.sos
          ? h(HoldButton, {onFire: () => K.satSos(false), color: "#15803d", size: 130},
              h("div", {style: {fontSize: 13, fontWeight: 900, textAlign: "center", lineHeight: 1.2}}, "GÜVENDEYİM"),
              h("div", {style: {fontSize: 9, opacity: .85, marginTop: 4}}, "SOS'u iptal et · basılı tut"))
          : h(HoldButton, {onFire: () => K.satSos(true)},
              h("div", {style: {fontSize: 38, fontWeight: 900, letterSpacing: 2}}, "SOS"),
              h("div", {style: {fontSize: 9, opacity: .85}}, "2 saniye basılı tut")),
        h("div", {style: {flex: "1 1 200px", minWidth: 0}},
          s.sos
            ? h("div", {style: {padding: 12, borderRadius: 14, background: "rgba(225,29,46,.15)", border: "1px solid #e11d2e"}},
                h("div", {className: "font-black", style: {color: "#ff4d5e", fontSize: 15}}, "SOS AKTİF"),
                h("div", {style: {fontSize: 11, color: "#fbb", marginTop: 4}},
                  `${sosSince} başladı · konum her 10 dakikada bir uyduya gönderiliyor.`),
                !ready && h("div", {style: {fontSize: 11, color: "#fff", marginTop: 6, fontWeight: 700}}, "⚠ Uydu cihazı bağlı değil! Bağlanınca gönderilecek."))
            : h("div", {style: {fontSize: 11, color: C.muted, lineHeight: 1.5}},
                "SOS konumunu, adını ve notunu uydu üzerinden RockBLOCK hesabında tanımlı alıcılara (e-posta / web) gönderir ve iptal edene kadar 10 dakikada bir yineler."),
          h("div", {style: {display: "flex", gap: 8, marginTop: 10}},
            btn("112'yi ara", () => K.dialEmergency(), "#ff4d5e", {flex: 1})),
          h("details", {style: {marginTop: 10}},
            h("summary", {style: {fontSize: 10, color: C.muted, cursor: "pointer"}},
              `Gönderilecek SOS metni · ${s.sosBytes} bayt ≈ ${Math.max(1, Math.ceil(s.sosBytes / 50))} kredi`),
            h("pre", {style: {fontSize: 10, color: C.muted, whiteSpace: "pre-wrap", marginTop: 6}}, s.sosPreview))))],
      s.sos ? {border: "1px solid #e11d2e"} : {});

    const bytes = new TextEncoder().encode(text).length;
    const quick = card([
      label("Hızlı mesaj (konumla birlikte)"),
      h("div", {style: {display: "flex", gap: 8, flexWrap: "wrap"}},
        h(ConfirmButton, {text: "İyiyim", color: C.green, onSend: () => K.satSend("ok", "")}),
        h(ConfirmButton, {text: "Yardım lazım (acil değil)", color: C.orange, onSend: () => K.satSend("help", "")}),
        h(ConfirmButton, {text: "Arıza – bekliyorum", color: C.orange, onSend: () => K.satSend("breakdown", "")}),
        h(ConfirmButton, {text: "Sadece konum", color: C.blue, onSend: () => K.satSend("track", "")})),
      h("div", {style: {marginTop: 12}}, label("Kendi mesajın")),
      h("textarea", {value: text, maxLength: 200, rows: 2, placeholder: "ör. Benzin bitti, köy yolundayım",
        onChange: e => setText(e.target.value), style: {...input, resize: "none"}}),
      h("div", {style: {display: "flex", alignItems: "center", gap: 10, marginTop: 8}},
        h("div", {style: {flex: 1, fontSize: 10, color: C.muted}}, `${text.length}/200 · konumla ≈ ${Math.max(1, Math.ceil((bytes + 90) / 50))} kredi`),
        h(ConfirmButton, {text: "Gönder", onSend: () => { if (text.trim()) { K.satSend("custom", text.trim()); setText(""); } }}))]);

    const tracking = card([
      label("Otomatik konum takibi"),
      h("div", {style: {display: "flex", gap: 6, flexWrap: "wrap"}},
        ...[[0, "Kapalı"], [10, "10 dk"], [15, "15 dk"], [30, "30 dk"], [60, "1 saat"]].map(([m, t]) =>
          h("button", {key: m, onClick: () => K.satTrack(m), className: "font-bold",
            style: {flex: "1 1 60px", padding: "9px 0", borderRadius: 10, fontSize: 11,
              color: s.track === m ? "#000" : C.muted, background: s.track === m ? "var(--color-accent-blue)" : "rgba(255,255,255,.04)",
              border: `1px solid ${s.track === m ? "transparent" : C.border}`}}, t))),
      h("div", {style: {fontSize: 10, color: C.muted, marginTop: 8}},
        s.track ? `Konum ${s.track} dakikada bir gönderiliyor (ekran kapalıyken de). Her gönderim ≈ 2 kredi.`
          : "Açınca yakınların seni RockBLOCK haritasından/e-postadan takip edebilir.")]);

    const outbox = (s.outbox || []).slice(0, 15);
    const sent = card([
      h("div", {style: {display: "flex", justifyContent: "space-between", alignItems: "center"}},
        label(`Giden mesajlar${queued ? ` · ${queued} sırada` : ""}`),
        outbox.length > 0 && h("button", {onClick: () => K.satClearHistory(), style: {fontSize: 9, color: C.muted}}, "Geçmişi temizle")),
      outbox.length === 0 ? h("div", {style: {fontSize: 11, color: C.muted}}, "Henüz mesaj yok.")
        : outbox.map(m => {
            const [stateText, stateColor] = SAT_STATES[m.state] || [m.state, C.muted];
            return h("div", {key: m.id, style: {padding: "9px 0", borderTop: `1px solid ${C.border}`}},
              h("div", {style: {display: "flex", justifyContent: "space-between", gap: 8, alignItems: "center"}},
                h("div", {className: "font-bold", style: {fontSize: 12}}, SAT_KINDS[m.kind] || m.kind),
                h("div", {style: {display: "flex", gap: 8, alignItems: "center"}},
                  h("span", {className: "font-bold", style: {fontSize: 10, color: stateColor}}, stateText),
                  m.state === "queued" && m.kind !== "sos" && h("button", {onClick: () => K.satCancel(String(m.id)),
                    style: {fontSize: 10, color: C.muted}}, "✕"))),
              m.text && h("div", {style: {fontSize: 11, color: C.muted, marginTop: 2}}, m.text),
              h("div", {style: {fontSize: 9, color: C.muted, marginTop: 2}},
                [satAgo(Date.now() - (m.sentAt || m.created)), m.credits && `${m.credits} kredi`,
                 m.state !== "sent" && m.attempts ? `${m.attempts} deneme` : "", m.state !== "sent" && m.error].filter(Boolean).join(" · ")));
          })]);

    const inbox = card([
      h("div", {style: {display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8}},
        label("Gelen mesajlar"),
        ready && h("button", {onClick: () => K.satCheck(), className: "font-bold", style: {fontSize: 10, color: C.blue}}, "Kontrol et")),
      (s.inbox || []).length === 0
        ? h("div", {style: {fontSize: 11, color: C.muted}}, "Gelen mesaj yok. Yakınların RockBLOCK portalından cihazına mesaj yazabilir; her gönderimde ve \"Kontrol et\" ile alınır.")
        : s.inbox.slice(0, 10).map((m, i) => h("div", {key: i, style: {padding: "9px 0", borderTop: `1px solid ${C.border}`}},
            h("div", {style: {fontSize: 13, whiteSpace: "pre-wrap"}}, m.text),
            h("div", {style: {fontSize: 9, color: C.muted, marginTop: 3}}, satAgo(Date.now() - m.at))))]);

    const f = form || {};
    const field = (key, title, placeholder) => h("div", {style: {marginTop: 8}}, label(title),
      h("input", {value: f[key] || "", placeholder, maxLength: key === "note" ? 80 : 30,
        onChange: e => setForm({...f, [key]: e.target.value}), onBlur: () => saveForm(f), style: input}));
    const info = card([
      h("button", {onClick: () => setOpen({...open, info: !open.info}), style: {width: "100%", textAlign: "left"}},
        label(`Mesajlarda görünecek bilgiler ${open.info ? "▲" : "▼"}`)),
      open.info && h("div", null,
        field("name", "Ad soyad", "ör. Ali Yılmaz"),
        field("plate", "Plaka / motor", "ör. 34 ABC 12"),
        field("note", "SOS notu (sağlık vb.)", "ör. Kan grubu A Rh+, alerji yok"),
        h("label", {style: {display: "flex", alignItems: "center", gap: 8, marginTop: 10, fontSize: 11, color: C.muted}},
          h("input", {type: "checkbox", checked: f.link !== false, onChange: e => saveForm({...f, link: e.target.checked})}),
          "Konum mesajlarına Google Maps bağlantısı ekle (SOS'ta hep var; ≈1 kredi fazla)"))]);

    const setup = card([
      h("button", {onClick: () => setOpen({...open, setup: !open.setup}), style: {width: "100%", textAlign: "left"}},
        label(`Kurulum ve kullanım ${open.setup ? "▲" : "▼"}`)),
      open.setup && h("div", {style: {fontSize: 11, color: C.muted, lineHeight: 1.6}},
        h("p", null, "1. RockBLOCK 9603 al ve Ground Control (Rock7) hesabında hat kirası + kredi tanımla. Teslim yerine (Delivery) yakınlarının e-posta adreslerini ekle."),
        h("p", null, "2a. USB: RockBLOCK'u FTDI USB kablosu ve OTG adaptörüyle telefona tak, \"USB ile bağlan\"."),
        h("p", null, "2b. Bluetooth: ESP32 köprüsünü (firmware/kiriko-uydu-kopru) RockBLOCK'a bağla, motordan 5V ile besle, \"Bluetooth köprü\"."),
        h("p", null, "3. Anten gökyüzünü görmeli. Gönderim 10 sn – 1 dk sürer; sinyal yoksa mesaj sırada bekler ve otomatik yeniden denenir."),
        h("p", null, "Mesajlar 50 baytlık kredilerle ücretlendirilir; Türkçe harfler sadeleştirilerek (ş→s) gönderilir."))]);

    const left = [connection, sos, quick], right = [tracking, sent, inbox, info, setup];
    return page(wide
      ? [h("div", {key: "cols", style: {display: "flex", gap: 16, alignItems: "flex-start"}},
          h("div", {style: {flex: 1, minWidth: 0}}, ...left), h("div", {style: {flex: 1, minWidth: 0}}, ...right))]
      : [...left, ...right]);
  };
}

// ---------------------------------------------------------------------------------
// Voice commands: Turkish speech (recognised on the phone, offline when the model is
// installed) → simple keyword rules → spoken answer. No network, no AI model.
// ---------------------------------------------------------------------------------
const VOICE_PAGES = [[/\b(metre|gösterge|kadran)/, "tacho", "Metre"], [/\bpanel/, "dash", "Panel"], [/\bobd/, "obd", "OBD"],
  [/\barıza/, "faults", "Arıza"], [/\bgps\b|\bci pi es/, "gps", "GPS"], [/\buydu/, "sat", "Uydu"],
  [/\b(harita|navigasyon)/, "nav", "Harita"], [/\b(kayıtlar|geçmiş|istatistik)/, "stats", "Kayıtlar"], [/\bayar/, "settings", "Ayarlar"]];

// JavaScript's word boundary only knows ASCII letters ("aç", "şarj" would never match): use a
// Unicode-aware word boundary instead.
const WORD_EDGE = String.raw`(?:(?<![\p{L}\d])(?=[\p{L}\d])|(?<=[\p{L}\d])(?![\p{L}\d]))`;
const voiceRe = re => new RegExp(re.source.split(String.raw`\b`).join(WORD_EDGE), "u");

export function voiceNormalize(text) {
  return String(text || "").toLocaleLowerCase("tr-TR").replace(/[.,!?;:'"’]/g, " ").replace(/\s+/g, " ").trim();
}

/** Recognised text → {intent, page?}. Pure, so it can be tested. */
export function voiceIntent(raw) {
  const t = voiceNormalize(raw);
  if (!t) return null;
  const has = re => voiceRe(re).test(t);
  if (has(/\b(sus|sessiz|kapat sesi|tamam teşekkür)/)) return {intent: "quiet"};
  if (has(/(yardım|neler yapabilirsin|komutlar|ne sorabilirim)/)) return {intent: "help"};
  if (has(/\b(112|yüz on iki|acil (durum|çağrı)|ambulans)/)) return {intent: "emergency"};
  if (has(/kayd?(ı|a)? ?(başlat|başla)|kayıt başlat|sürüş(ü)? başlat|kaydet(meye)? başla/)) return {intent: "rideStart"};
  if (has(/kayd?(ı)? ?(durdur|bitir|kapat|sonlandır)|kayıt durdur|sürüş(ü)? (bitir|durdur)/)) return {intent: "rideStop"};
  if (has(/\b(aç|göster|git|geç|sayfası)\b/)) for (const [re, page, name] of VOICE_PAGES) if (voiceRe(re).test(t)) return {intent: "page", page, name};
  if (has(/(en (yüksek|fazla|çok)|maksimum|rekor).*(hız|sürat)|(hız|sürat).*(rekor|maksimum)/)) return {intent: "maxSpeed"};
  if (has(/(en (yüksek|fazla|çok)|maksimum|rekor).*(yatış|eğim|açı)/)) return {intent: "maxLean"};
  if (has(/\b(yatış|yatıyor|eğim|açı)/)) return {intent: "lean"};
  if (has(/\b(devir|rpm)/)) return {intent: "rpm"};
  if (has(/(hararet|motor sıcaklı|su sıcaklı|soğutma)/)) return {intent: "temp"};
  if (has(/\b(yakıt|benzin|depo)/)) return {intent: "fuel"};
  if (has(/\barıza/)) return {intent: "faults"};
  if (has(/\b(hız|sürat|kaç gidiyorum|kaçla gidiyorum)/)) return {intent: "speed"};
  if (has(/(mesafe|kilometre|kaç km|ne kadar (yol|gittim))/)) return {intent: "distance"};
  if (has(/(ne kadar (zaman|süre|süredir)|kaç dakika|sürüş süresi|\bsüre\b)/)) return {intent: "duration"};
  if (has(/\bsaat\b/)) return {intent: "time"};
  if (has(/\b(pil|şarj|batarya)/)) return {intent: "battery"};
  if (has(/\b(rakım|irtifa|yükseklik)/)) return {intent: "altitude"};
  if (has(/\b(neredeyim|konum|koordinat)/)) return {intent: "location"};
  if (has(/\b(yön|pusula|hangi yöne)/)) return {intent: "heading"};
  if (has(/\bg (kuvveti|kuvvet)|\bivme/)) return {intent: "gforce"};
  return null;
}

const DIRS = ["kuzey", "kuzeydoğu", "doğu", "güneydoğu", "güney", "güneybatı", "batı", "kuzeybatı"];

export function voiceButton(React) {
  const h = React.createElement;
  const K = () => window.KirikoNative;
  return function VoiceButton({phone, obd, unit, recording, trip, start, stop, go, page}) {
    const [state, setState] = React.useState("idle");
    const [bubble, setBubble] = React.useState(null);   // {heard, answer}
    const latest = React.useRef({});
    latest.current = {phone, obd, unit, recording, trip, start, stop, go};
    const hideTimer = React.useRef(null);
    const show = (heard, answer) => {
      setBubble({heard, answer});
      clearTimeout(hideTimer.current);
      hideTimer.current = setTimeout(() => setBubble(null), 6000);
    };
    const say = text => { if (text) K()?.speak?.(text); };

    const answer = async (intent) => {
      const {phone: p = {}, obd: o = {}, unit: u, recording: rec, trip: tr, start: begin, stop: end, go: open} = latest.current;
      const mph = u === "MPH", f = v => Math.round(mph ? v * 0.621371 : v), su = mph ? "mil" : "kilometre";
      const obdOff = "OBD bağlı değil.";
      switch (intent.intent) {
        case "help": return "Hızım kaç, yatış, en yüksek hız, devir, hararet, yakıt, mesafe, saat kaç, pil, rakım, neredeyim, kaydı başlat, kaydı durdur ya da harita aç diyebilirsin.";
        case "quiet": K()?.stopSpeaking?.(); return "";
        case "emergency": K()?.dialEmergency?.(); return "112 ekranı açılıyor. Aramak için yeşil tuşa bas.";
        case "rideStart": if (rec) return "Kayıt zaten devam ediyor."; begin?.(); return "Sürüş kaydı başladı.";
        case "rideStop": if (!rec) return "Şu an kayıt yok."; end?.(); return "Sürüş kaydı durduruldu ve kaydedildi.";
        case "page": open?.(intent.page); return `${intent.name} açıldı.`;
        case "speed": return p.lat == null && !p.speed ? "GPS konumu bekleniyor." : `Saatte ${f(p.speed || 0)} ${su}.`;
        case "maxSpeed": return tr ? `Bu sürüşte en yüksek hız saatte ${f(tr.maxSpeed || 0)} ${su}.` : `En yüksek hız saatte ${f(p.maxSpeed || 0)} ${su}.`;
        case "lean": {
          const a = Math.round(p.leanAngle || 0);
          return Math.abs(a) < 2 ? "Motor dik." : `${a > 0 ? "Sağa" : "Sola"} ${Math.abs(a)} derece.`;
        }
        case "maxLean": {
          const l = Math.round(tr ? tr.maxLeanLeft : p.maxLeanLeft || 0), r = Math.round(tr ? tr.maxLeanRight : p.maxLeanRight || 0);
          return `En fazla sola ${Math.abs(l)}, sağa ${Math.abs(r)} derece.`;
        }
        case "rpm": return o.rpm == null ? obdOff : `Devir ${Math.round(o.rpm)}.`;
        case "temp": return o.engineTemp == null ? obdOff : `Motor sıcaklığı ${Math.round(o.engineTemp)} derece${o.engineTemp > 105 ? ", dikkat, hararet yüksek!" : "."}`;
        case "fuel": return o.fuelLevel == null ? (o.connected ? "Motor yakıt seviyesini bildirmiyor." : obdOff) : `Yakıt yüzde ${Math.round(o.fuelLevel)}.`;
        case "faults": {
          if (!o.connected && o.dtcCount == null) return obdOff;
          const n = Array.isArray(o.dtcs) ? o.dtcs.length : o.dtcCount;
          return !n ? "Kayıtlı arıza kodu yok." : `${n} arıza kodu var. Ayrıntılar arıza sayfasında.`;
        }
        case "distance": return tr ? `Bu sürüşte ${(mph ? tr.distance * 0.621371 : tr.distance || 0).toFixed(1).replace(".", " virgül ")} ${su} gittin.` : "Şu an sürüş kaydı yok.";
        case "duration": {
          if (!tr) return "Şu an sürüş kaydı yok.";
          const m = Math.floor((Date.now() - tr.startTime) / 60000);
          return m < 60 ? `${m} dakikadır sürüyorsun.` : `${Math.floor(m / 60)} saat ${m % 60} dakikadır sürüyorsun.`;
        }
        case "time": {
          const d = new Date();
          return `Saat ${d.getHours()}${d.getMinutes() ? " " + String(d.getMinutes()).padStart(2, "0") : ""}.`;
        }
        case "battery": {
          try {
            const b = await navigator.getBattery();
            return `Telefon şarjı yüzde ${Math.round(b.level * 100)}${b.charging ? ", şarj oluyor." : "."}`;
          } catch { return "Şarj bilgisi alınamadı."; }
        }
        case "altitude": {
          const alt = Number.isFinite(p.baroAltitude) ? p.baroAltitude : p.alt;
          return Number.isFinite(alt) && (alt || p.lat != null) ? `Rakım yaklaşık ${Math.round(alt)} metre.` : "Rakım bilgisi yok.";
        }
        case "location":
          return p.lat == null ? "GPS konumu bekleniyor." : `Enlem ${p.lat.toFixed(4).replace(".", " virgül ")}, boylam ${p.lng.toFixed(4).replace(".", " virgül ")}.`;
        case "heading": {
          const hd = Number.isFinite(p.heading) && p.speed > 5 ? p.heading : p.compass;
          return Number.isFinite(hd) ? `${DIRS[Math.round(hd / 45) % 8]} yönüne gidiyorsun.` : "Yön bilgisi yok.";
        }
        case "gforce": return `${(p.gForce || 0).toFixed(1).replace(".", " virgül ")} G.`;
        default: return "";
      }
    };

    React.useEffect(() => {
      const receive = async ({detail: d}) => {
        if (!d) return;
        if (d.state === "listening" || d.state === "thinking") { setState(d.state); return; }
        if (d.state === "partial") { setState("listening"); setBubble({heard: d.texts[0], answer: ""}); return; }
        setState("idle");
        if (d.state === "error") { if (d.message) show("", d.message); return; }
        if (d.state !== "result") return;
        let intent = null, heard = d.texts[0] || "";
        for (const t of d.texts) { intent = voiceIntent(t); if (intent) { heard = t; break; } }
        if (!intent) { const msg = "Anlayamadım. Yardım diyerek komutları dinleyebilirsin."; show(heard, msg); say(msg); return; }
        const text = await answer(intent);
        show(heard, text);
        say(text);
      };
      window.addEventListener("kiriko-voice", receive);
      return () => { window.removeEventListener("kiriko-voice", receive); clearTimeout(hideTimer.current); };
    }, []);

    if (typeof K()?.listen !== "function") return null;
    const active = state !== "idle";
    // The map keeps its own controls bottom-right: put the microphone on the free left side there.
    const side = page === "nav" ? {left: 16} : {right: 16};
    const lift = page === "nav" ? 190 : 116;
    return h(React.Fragment, null,
      bubble && h("div", {style: {position: "fixed", ...side, bottom: lift + 70, zIndex: 9998, maxWidth: 300,
        background: "rgba(20,22,26,.95)", border: "1px solid rgba(0,209,255,.35)", borderRadius: 16, padding: "10px 14px",
        boxShadow: "0 8px 30px rgba(0,0,0,.5)", pointerEvents: "none"}},
        bubble.heard && h("div", {style: {fontSize: 11, color: "var(--color-text-secondary)", fontStyle: "italic"}}, `“${bubble.heard}”`),
        bubble.answer && h("div", {style: {fontSize: 14, color: "#fff", fontWeight: 700, marginTop: bubble.heard ? 4 : 0}}, bubble.answer)),
      h("button", {onClick: () => { if (active) K().stopListening(); else K().listen(); }, "aria-label": "Sesli komut",
        style: {position: "fixed", ...side, bottom: lift, zIndex: 9998, width: 60, height: 60, borderRadius: 30,
          display: "flex", alignItems: "center", justifyContent: "center",
          background: active ? "var(--color-accent-blue)" : "rgba(20,22,26,.85)", color: active ? "#000" : "var(--color-accent-blue)",
          border: "1px solid rgba(0,209,255,.5)", boxShadow: active ? "0 0 24px rgba(0,209,255,.8)" : "0 4px 16px rgba(0,0,0,.5)",
          animation: state === "listening" ? "pulse 1.2s infinite" : "none"}},
        h("svg", {width: 26, height: 26, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2,
          strokeLinecap: "round", strokeLinejoin: "round"},
          h("rect", {x: 9, y: 2, width: 6, height: 12, rx: 3}), h("path", {d: "M19 10v1a7 7 0 0 1-14 0v-1"}),
          h("line", {x1: 12, y1: 18, x2: 12, y2: 22}))));
  };
}
