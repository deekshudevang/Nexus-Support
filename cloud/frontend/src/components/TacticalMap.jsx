import React, { useEffect, useState, useMemo, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { MapContainer, TileLayer, Marker, Popup, Polyline, useMap } from 'react-leaflet';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import '../i18n';
import {
  Crosshair,
  AlertTriangle,
  WifiOff,
  MapPinOff,
  Navigation,
  Layers,
  X,
} from 'lucide-react';
import { formatPayload } from '../utils/payloadFormatter';

function MapAutoFocus({ targetLatLon }) {
  const map = useMap();
  const targetLat = targetLatLon?.[0];
  const targetLon = targetLatLon?.[1];

  useEffect(() => {
    const container = map?.getContainer?.();
    if (!container || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(() => {
      if (container.clientWidth > 0 && container.clientHeight > 0) {
        map.invalidateSize({ animate: false });
      }
    });
    ro.observe(container);
    return () => ro.disconnect();
  }, [map]);

  useEffect(() => {
    if (!Number.isFinite(targetLat) || !Number.isFinite(targetLon)) return;
    const container = map?.getContainer?.();
    if (!container || container.clientWidth === 0 || container.clientHeight === 0) return;
    try {
      map.invalidateSize({ animate: false });
      map.flyTo([targetLat, targetLon], 14, { animate: true, duration: 0.75 });
    } catch {
      // Guard Leaflet projection during container unmount/resize
    }
  }, [targetLat, targetLon, map]);
  return null;
}

const createSosIcon = (severity) => {
  const s = Number(severity) || 0;
  const bg = s >= 8 ? '#dc2626' : s >= 5 ? '#d97706' : '#0284c7';
  return L.divIcon({
    className: 'custom-sos-pin',
    html: `<div style="background:${bg}; width:30px; height:30px; border-radius:50%; border:2px solid #fff; display:flex; align-items:center; justify-content:center; color:#fff; font-weight:800; font-size:12px; box-shadow: 0 0 10px ${bg};">${s}</div>`,
    iconSize: [30, 30],
    iconAnchor: [15, 15],
  });
};

const createNodeIcon = (needsHelp) => {
  const bg = needsHelp ? '#ef4444' : '#16a34a';
  return L.divIcon({
    className: 'custom-node-pin',
    html: `<div style="background:${bg}; width:20px; height:20px; border-radius:4px; border:2px solid #fff; display:flex; align-items:center; justify-content:center; color:#fff; font-weight:bold; font-size:10px; box-shadow: 0 2px 5px rgba(0,0,0,0.5);">N</div>`,
    iconSize: [20, 20],
    iconAnchor: [10, 10],
  });
};

const createResponderIcon = (availability) => {
  const avail = String(availability || '').toUpperCase();
  const bg = avail === 'AVAILABLE' ? '#059669' : avail === 'ASSIGNED' ? '#2563eb' : '#9333ea';
  return L.divIcon({
    className: 'custom-responder-pin',
    html: `<div style="background:${bg}; width:24px; height:24px; border-radius:6px; border:2px solid #fff; display:flex; align-items:center; justify-content:center; color:#fff; font-weight:900; font-size:11px; box-shadow: 0 2px 8px rgba(0,0,0,0.6);">R</div>`,
    iconSize: [24, 24],
    iconAnchor: [12, 12],
  });
};

const hasValidGps = (lat, lon) => {
  if (lat === null || lat === undefined || lon === null || lon === undefined || lat === '' || lon === '') {
    return false;
  }
  const nLat = Number(lat);
  const nLon = Number(lon);
  return (
    Number.isFinite(nLat) &&
    Number.isFinite(nLon) &&
    nLat >= -90 &&
    nLat <= 90 &&
    nLon >= -180 &&
    nLon <= 180 &&
    (nLat !== 0 || nLon !== 0)
  );
};

function haversineKm(lat1, lon1, lat2, lon2) {
  const toRad = (deg) => (deg * Math.PI) / 180;
  const r = 6371.0;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

const TILE_PRESETS = {
  RF_MESH: {
    id: 'RF_MESH',
    label: 'RF MESH',
    url: 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
    attribution: '&copy; OpenStreetMap',
  },
  TERRAIN: {
    id: 'TERRAIN',
    label: 'TERRAIN / TOPO',
    url: 'https://{s}.tile.opentopomap.org/{z}/{x}/{y}.png',
    attribution: '&copy; OpenTopoMap',
  },
  SATELLITE: {
    id: 'SATELLITE',
    label: 'SATELLITE',
    url: 'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
    attribution: '&copy; Esri',
  },
};

/** @param {Record<string, any>} props */
export default function TacticalMap({
  incidents = [],
  nodes = [],
  responders = [],
  selectedIncident,
  onSelectIncident,
  onClearSelection,
  onDispatchClick,
  localTileUrl = null,
}) {
  const { t } = useTranslation();
  const [mapCenter, setMapCenter] = useState([20.5937, 78.9629]);
  const [flyTarget, setFlyTarget] = useState(null);
  const hasInitialCenteredRef = useRef(false);
  const [tileMode, setTileMode] = useState('RF_MESH');
  const [isOnline, setIsOnline] = useState(typeof navigator !== 'undefined' ? navigator.onLine : true);
  const [tileLoadError, setTileLoadError] = useState(false);
  const [showUnmappedDrawer, setShowUnmappedDrawer] = useState(false);

  const validIncidents = useMemo(() => incidents.filter((i) => hasValidGps(i.latitude, i.longitude)), [incidents]);
  const unmappedIncidents = useMemo(() => incidents.filter((i) => !hasValidGps(i.latitude, i.longitude)), [incidents]);
  const validNodes = useMemo(() => nodes.filter((n) => hasValidGps(n.latitude, n.longitude)), [nodes]);
  const validResponders = useMemo(
    () =>
      responders
        .map((r) => ({ ...r, lat: r.last_latitude ?? r.latitude, lon: r.last_longitude ?? r.longitude }))
        .filter((r) => hasValidGps(r.lat, r.lon)),
    [responders]
  );

  useEffect(() => {
    const handleOnline = () => {
      setIsOnline(true);
      setTileLoadError(false);
    };
    const handleOffline = () => setIsOnline(false);
    window.addEventListener('online', handleOnline);
    window.addEventListener('offline', handleOffline);
    return () => {
      window.removeEventListener('online', handleOnline);
      window.removeEventListener('offline', handleOffline);
    };
  }, []);

  const selectedLat = selectedIncident?.latitude;
  const selectedLon = selectedIncident?.longitude;
  const firstIncLat = validIncidents[0]?.latitude;
  const firstIncLon = validIncidents[0]?.longitude;

  useEffect(() => {
    if (hasValidGps(selectedLat, selectedLon)) {
      const nextLat = Number(selectedLat);
      const nextLon = Number(selectedLon);
      setFlyTarget((prev) =>
        prev && prev[0] === nextLat && prev[1] === nextLon ? prev : [nextLat, nextLon]
      );
    } else if (hasValidGps(firstIncLat, firstIncLon)) {
      const cLat = Number(firstIncLat);
      const cLon = Number(firstIncLon);
      setMapCenter((prev) => (prev[0] === cLat && prev[1] === cLon ? prev : [cLat, cLon]));
      if (!hasInitialCenteredRef.current) {
        hasInitialCenteredRef.current = true;
        setFlyTarget([cLat, cLon]);
      }
    }
  }, [selectedLat, selectedLon, firstIncLat, firstIncLon]);

  const activePreset = useMemo(() => {
    if (tileMode === 'LOCAL' && localTileUrl) {
      return { id: 'LOCAL', label: 'LOCAL OFFLINE', url: localTileUrl, attribution: 'Local Offline Tiles' };
    }
    return TILE_PRESETS[tileMode] || TILE_PRESETS.RF_MESH;
  }, [tileMode, localTileUrl]);

  const tileSourceStatus = useMemo(() => {
    if (tileMode === 'LOCAL' && localTileUrl) return 'OFFLINE TILES';
    if (!isOnline || tileLoadError) return 'NO MAP TILES';
    return 'ONLINE TILES';
  }, [tileMode, localTileUrl, isOnline, tileLoadError]);

  const meshEdges = useMemo(() => {
    const edges = [];
    const points = [
      ...validNodes.map((n) => [n.latitude, n.longitude]),
      ...validIncidents.map((i) => [i.latitude, i.longitude]),
    ];
    if (points.length >= 2) {
      for (let i = 0; i < points.length - 1; i++) {
        edges.push([points[i], points[i + 1]]);
      }
    }
    return edges;
  }, [validNodes, validIncidents]);

  const routePlan = useMemo(() => {
    if (!selectedIncident || !hasValidGps(selectedIncident.latitude, selectedIncident.longitude)) {
      return null;
    }
    const iLat = Number(selectedIncident.latitude);
    const iLon = Number(selectedIncident.longitude);
    const candidates = validResponders.filter((r) => String(r.availability || '').toUpperCase() !== 'OFFLINE');
    if (candidates.length === 0) return null;

    let chosen = null;
    let bestDistKm = Infinity;
    for (const r of candidates) {
      if (selectedIncident.assignedResponderId && r.id === selectedIncident.assignedResponderId) {
        chosen = r;
        bestDistKm = haversineKm(Number(r.lat), Number(r.lon), iLat, iLon);
        break;
      }
      const d = haversineKm(Number(r.lat), Number(r.lon), iLat, iLon);
      if (d < bestDistKm) {
        bestDistKm = d;
        chosen = r;
      }
    }
    if (!chosen || !Number.isFinite(bestDistKm)) return null;
    // Assume 35 km/h average disaster terrain transit speed for straight-line ETA estimation
    const etaMinutes = Math.max(1, Math.round((bestDistKm / 35) * 60));
    return {
      callsign: chosen.callsign || chosen.name || chosen.id,
      distKm: bestDistKm,
      etaMinutes,
      from: [Number(chosen.lat), Number(chosen.lon)],
      to: [iLat, iLon],
    };
  }, [selectedIncident, validResponders]);

  return (
    <main className="relative flex-1 h-full tactical-map-container overflow-hidden">
      {/* Top Wrapping Map Control Bar (Zero mobile overflow at 390px) */}
      <div className="absolute top-2.5 left-2.5 right-2.5 z-30 flex items-center justify-between gap-2 flex-wrap pointer-events-none">
        <div className="pointer-events-auto flex items-center gap-1 flex-wrap bg-[var(--bg-surface)]/95 border border-[var(--border-tactical)] p-1 rounded shadow-lg">
          <span className="px-2 text-[11px] font-mono text-[var(--text-muted)] font-bold hidden md:flex items-center gap-1">
            <Layers className="w-3.5 h-3.5 text-[var(--accent-cyan)]" aria-hidden="true" />
            <span>{t('map.layer')}</span>
          </span>
          {Object.values(TILE_PRESETS).map((preset) => (
            <button
              key={preset.id}
              type="button"
              onClick={() => setTileMode(preset.id)}
              className={`min-h-[44px] px-2.5 py-1 rounded text-[11px] font-bold ${tileMode === preset.id
                  ? 'bg-[var(--accent-blue)] text-white'
                  : 'text-[var(--text-muted)] hover:bg-[var(--bg-panel)]'
                }`}
            >
              {preset.label}
            </button>
          ))}
          {localTileUrl && (
            <button
              type="button"
              onClick={() => setTileMode('LOCAL')}
              className={`min-h-[44px] px-2.5 py-1 rounded text-[11px] font-bold ${tileMode === 'LOCAL'
                  ? 'bg-emerald-700 text-white'
                  : 'text-[var(--text-muted)] hover:bg-[var(--bg-panel)]'
                }`}
            >
              {t('map.local_offline')}
            </button>
          )}
        </div>

        <div className="pointer-events-auto flex items-center gap-1.5 flex-wrap">
          <div
            data-testid="tile-source-badge"
            className={`min-h-[44px] px-2.5 py-1 rounded border text-[11px] font-mono font-bold flex items-center gap-1.5 shadow ${tileSourceStatus === 'ONLINE TILES'
                ? 'bg-[var(--bg-surface)]/95 text-[var(--accent-healthy)] border-[var(--border-tactical)]'
                : tileSourceStatus === 'OFFLINE TILES'
                  ? 'bg-[var(--bg-surface)]/95 text-[var(--accent-cyan)] border-[var(--accent-cyan)]'
                  : 'bg-red-950/95 text-red-100 border-red-500'
              }`}
          >
            {tileSourceStatus === 'NO MAP TILES' && <WifiOff className="w-3.5 h-3.5" aria-hidden="true" />}
            <span>
              {tileSourceStatus === 'ONLINE TILES'
                ? t('map.status_online')
                : tileSourceStatus === 'OFFLINE TILES'
                  ? t('map.status_offline')
                  : t('map.status_no_tiles')}
            </span>
          </div>

          <div className="min-h-[44px] bg-[var(--bg-surface)]/95 border border-[var(--border-tactical)] px-2.5 py-1 rounded text-[11px] font-mono text-[var(--text-main)] flex items-center gap-1.5 shadow">
            <Navigation className="w-3.5 h-3.5 text-[var(--accent-healthy)]" aria-hidden="true" />
            <span>{t('map.field_units', { count: validResponders.length })}</span>
          </div>

          {unmappedIncidents.length > 0 && (
            <button
              type="button"
              onClick={() => setShowUnmappedDrawer(!showUnmappedDrawer)}
              className="min-h-[44px] px-2.5 py-1 bg-amber-950/95 hover:bg-amber-900 border border-amber-500 text-amber-100 rounded text-[11px] font-bold flex items-center gap-1.5 shadow"
            >
              <MapPinOff className="w-3.5 h-3.5" aria-hidden="true" />
              <span>{t('map.awaiting_gps', { count: unmappedIncidents.length })}</span>
            </button>
          )}
        </div>
      </div>

      {/* Offline / Missing Tiles Warning Banner */}
      {tileSourceStatus === 'NO MAP TILES' && (
        <div
          data-testid="no-tiles-warning"
          role="status"
          className="absolute top-16 left-1/2 -translate-x-1/2 z-30 w-[92%] max-w-lg px-4 py-2 bg-red-950/95 border border-red-500 text-red-100 rounded text-xs font-mono flex items-center gap-2 shadow-xl"
        >
          <AlertTriangle className="w-4 h-4 text-red-300 shrink-0" aria-hidden="true" />
          <span>{t('map.no_tiles_warning')}</span>
        </div>
      )}

      {/* Unmapped Drawer */}
      {showUnmappedDrawer && unmappedIncidents.length > 0 && (
        <div className="absolute top-16 right-3 z-40 w-[calc(100%-1.5rem)] sm:w-80 max-h-64 overflow-y-auto bg-[var(--bg-surface)]/95 border border-amber-500 rounded-lg shadow-2xl p-3 space-y-2">
          <div className="flex items-center justify-between border-b border-[var(--border-tactical)] pb-1.5">
            <span className="text-xs font-bold text-amber-300">{t('map.unmapped_title')}</span>
            <button
              type="button"
              onClick={() => setShowUnmappedDrawer(false)}
              aria-label={t('map.close_unmapped_aria')}
              className="min-h-[44px] min-w-[44px] flex items-center justify-center rounded hover:bg-[var(--bg-panel)]"
            >
              <X className="w-4 h-4" aria-hidden="true" />
            </button>
          </div>
          {unmappedIncidents.map((u) => (
            <button
              key={u.uuid}
              type="button"
              onClick={() => onSelectIncident && onSelectIncident(u)}
              className="w-full text-left p-2.5 rounded bg-[var(--bg-void)] border border-[var(--border-tactical)] text-xs space-y-1 hover:border-amber-400"
            >
              <div className="flex justify-between font-mono text-[var(--accent-sos)] font-bold">
                <span>{u.emergencyType} (SEV {u.severity})</span>
                <span>{u.senderName || u.senderId}</span>
              </div>
              <p className="text-[var(--text-main)] truncate">{formatPayload(u.message || u, 'SOS').summary}</p>
            </button>
          ))}
        </div>
      )}

      {/* Leaflet Canvas */}
      <MapContainer center={mapCenter} zoom={13} className="w-full h-full z-10" zoomControl={false}>
        <TileLayer
          url={activePreset.url}
          attribution={activePreset.attribution}
          eventHandlers={{
            tileerror: () => {
              if (tileMode !== 'LOCAL') setTileLoadError(true);
            },
            load: () => setTileLoadError(false),
          }}
        />
        <MapAutoFocus targetLatLon={flyTarget} />

        {meshEdges.map((edge, idx) => (
          <Polyline key={`edge-${idx}`} positions={edge} color="#0ea5e9" weight={1.5} dashArray="4 4" opacity={0.65} />
        ))}

        {routePlan && (
          <Polyline
            key="responder-eta-route"
            positions={[routePlan.from, routePlan.to]}
            color="#f59e0b"
            weight={3}
            dashArray="8 6"
            opacity={0.95}
          />
        )}

        {validNodes.map((node) => (
          <Marker key={node.deviceId} position={[Number(node.latitude), Number(node.longitude)]} icon={createNodeIcon(node.needsHelp)}>
            <Popup>
              <div className="text-xs space-y-1 min-w-[160px]">
                <div className="font-bold border-b border-[var(--border-tactical)] pb-1">{node.displayName || node.deviceId}</div>
                <div className="text-[11px]">Role: {node.role || 'NODE'} | Bat: {node.batteryLevel ?? '—'}%</div>
              </div>
            </Popup>
          </Marker>
        ))}

        {validResponders.map((resp) => (
          <Marker key={resp.id} position={[Number(resp.lat), Number(resp.lon)]} icon={createResponderIcon(resp.availability)}>
            <Popup>
              <div className="text-xs space-y-1 min-w-[170px]">
                <div className="font-bold border-b border-[var(--border-tactical)] pb-1">{resp.callsign || resp.name}</div>
                <div className="text-[11px] font-mono">Status: {resp.availability || 'AVAILABLE'}</div>
              </div>
            </Popup>
          </Marker>
        ))}

        {validIncidents.map((inc) => (
          <Marker
            key={inc.uuid}
            position={[Number(inc.latitude), Number(inc.longitude)]}
            icon={createSosIcon(inc.severity)}
            eventHandlers={{ click: () => onSelectIncident && onSelectIncident(inc) }}
          >
            <Popup>
              <div className="text-xs space-y-1.5 min-w-[200px]">
                <div className="font-bold text-red-500 border-b border-[var(--border-tactical)] pb-1">
                  {inc.emergencyType} (SEV {inc.severity})
                </div>
                <p className="text-[11px] leading-snug">{formatPayload(inc.message || inc, 'SOS').summary}</p>
                {onDispatchClick && (
                  <button
                    type="button"
                    onClick={() => onDispatchClick(inc, 'assign')}
                    className="w-full min-h-[44px] bg-[var(--accent-blue)] text-white font-bold rounded text-xs"
                  >
                    {t('map.dispatch_asset')}
                  </button>
                )}
              </div>
            </Popup>
          </Marker>
        ))}
      </MapContainer>

      {/* Selected Incident Floating Inspector with explicit Close button & mobile safe width */}
      {selectedIncident && (
        <div
          data-testid="map-selected-flyout"
          className="absolute bottom-3 left-3 right-3 sm:left-auto sm:w-88 bg-[var(--bg-surface)]/95 border border-[var(--border-tactical)] rounded-lg shadow-2xl p-3 z-30 space-y-2 text-xs"
        >
          <div className="flex items-start justify-between gap-2 border-b border-[var(--border-tactical)] pb-2">
            <div>
              <span className="font-bold text-[var(--accent-sos)] uppercase block">
                {selectedIncident.emergencyType} // SEV {selectedIncident.severity}
              </span>
              <span className="text-[11px] font-mono text-[var(--text-muted)]">
                {t('map.from_sender', { sender: selectedIncident.senderName || selectedIncident.senderId })}
              </span>
            </div>
            <button
              type="button"
              onClick={onClearSelection}
              aria-label={t('map.close_selected_aria')}
              className="min-h-[44px] min-w-[44px] -mt-1 -mr-1 flex items-center justify-center rounded hover:bg-[var(--bg-panel)]"
            >
              <X className="w-4 h-4" aria-hidden="true" />
            </button>
          </div>
          <p className="text-xs text-[var(--text-main)]">{formatPayload(selectedIncident.message || selectedIncident, 'SOS').summary}</p>
          {routePlan && (
            <div
              data-testid="map-eta-badge"
              className="p-2 rounded border border-amber-500/60 bg-amber-950/40 text-amber-100 text-[11px] font-mono flex items-center justify-between gap-2"
            >
              <span>{t('map.eta_badge', { callsign: routePlan.callsign, minutes: routePlan.etaMinutes })}</span>
              <span>{t('map.dist_est', { km: routePlan.distKm.toFixed(1) })}</span>
            </div>
          )}
          <div className="flex items-center justify-between gap-2 pt-1">
            <span className="text-[11px] font-mono text-[var(--text-muted)] flex items-center gap-1">
              <Crosshair className="w-3.5 h-3.5" aria-hidden="true" />
              {hasValidGps(selectedIncident.latitude, selectedIncident.longitude)
                ? `${Number(selectedIncident.latitude).toFixed(4)}, ${Number(selectedIncident.longitude).toFixed(4)}`
                : t('map.no_gps_fix')}
            </span>
            {onDispatchClick && (
              <button
                type="button"
                onClick={() => onDispatchClick(selectedIncident, 'assign')}
                className="min-h-[44px] px-3 rounded bg-[var(--accent-blue)] text-white text-xs font-bold"
              >
                {t('queue.dispatch_btn')}
              </button>
            )}
          </div>
        </div>
      )}
    </main>
  );
}
