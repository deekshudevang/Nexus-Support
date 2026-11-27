import React, { useEffect, useMemo, useRef, useState } from 'react';
import { MapContainer, Marker, Popup, TileLayer, useMap } from 'react-leaflet';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import 'leaflet.markercluster';
import 'leaflet.markercluster/dist/MarkerCluster.css';
import 'leaflet.markercluster/dist/MarkerCluster.Default.css';
import '@geoman-io/leaflet-geoman-free';
import '@geoman-io/leaflet-geoman-free/dist/leaflet-geoman.css';
import {
  AlertTriangle,
  Crosshair,
  Layers,
  List,
  Map as MapIcon,
  Pentagon,
  Radio,
  Send,
  Shield,
  Trash2,
  X,
} from 'lucide-react';
import { createV1Sector, deleteV1Sector } from '../api';

// Explicit feature flag: Command Sectors remain local to web dispatch & PostgreSQL.
// Protocol broadcast to LoRa/BLE field mesh devices is intentionally deferred.
export const ENABLE_SECTOR_DRAW =
  import.meta.env?.VITE_ENABLE_SECTOR_DRAW !== 'false';

const DEFAULT_CENTER = [28.6139, 77.209];

const ONLINE_TILE_PROVIDERS = {
  RF_MESH: {
    label: 'RF MESH',
    url: 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
    attribution: '&copy; OpenStreetMap contributors',
  },
  TERRAIN: {
    label: 'TERRAIN / TOPO',
    url: 'https://{s}.tile.opentopomap.org/{z}/{x}/{y}.png',
    attribution: '&copy; OpenTopoMap',
  },
  SATELLITE: {
    label: 'SATELLITE',
    url: 'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
    attribution: '&copy; Esri',
  },
};

export function hasValidGps(lat, lng) {
  if (lat === null || lat === undefined || lng === null || lng === undefined) {
    return false;
  }
  const nLat = Number(lat);
  const nLng = Number(lng);
  if (!Number.isFinite(nLat) || !Number.isFinite(nLng)) return false;
  if (nLat === 0 && nLng === 0) return false;
  return nLat >= -90 && nLat <= 90 && nLng >= -180 && nLng <= 180;
}

export function getClusterMaxSeverity(childMarkers) {
  let maxSev = 0;
  for (const m of childMarkers) {
    const sev = Number(m?.options?.severity ?? 0);
    if (sev > maxSev) maxSev = sev;
  }
  return maxSev;
}

function buildClusterColor(maxSev) {
  if (maxSev >= 9) return { bg: '#b91c1c', border: '#fca5a5', text: '#ffffff' };
  if (maxSev >= 6) return { bg: '#b45309', border: '#fde68a', text: '#ffffff' };
  return { bg: '#0369a1', border: '#7dd3fc', text: '#ffffff' };
}

function createSosDivIcon(severity, isSelected) {
  const sev = Number(severity ?? 5);
  const fill = sev >= 9 ? '#dc2626' : sev >= 6 ? '#d97706' : '#0284c7';
  const ring = isSelected ? '#f8fafc' : '#0f172a';
  const pulseClass = sev >= 9 ? 'animate-pulse' : '';
  return L.divIcon({
    className: 'mesh-sos-marker',
    html: `<div class="${pulseClass}" style="width:24px;height:24px;border-radius:9999px;background:${fill};border:2px solid ${ring};display:flex;align-items:center;justify-content:center;color:#fff;font-size:10px;font-weight:700;font-family:monospace;">P${sev}</div>`,
    iconSize: [24, 24],
    iconAnchor: [12, 12],
  });
}

function createNodeDivIcon(isOnline) {
  const fill = isOnline ? '#059669' : '#475569';
  return L.divIcon({
    className: 'mesh-node-marker',
    html: `<div style="width:18px;height:18px;border-radius:4px;background:${fill};border:2px solid #e2e8f0;display:flex;align-items:center;justify-content:center;color:#fff;font-size:9px;font-weight:700;">N</div>`,
    iconSize: [18, 18],
    iconAnchor: [9, 9],
  });
}

function createResponderDivIcon(avail) {
  const fill = avail === 'AVAILABLE' ? '#059669' : '#d97706';
  return L.divIcon({
    className: 'mesh-responder-marker',
    html: `<div style="width:22px;height:22px;border-radius:9999px;background:${fill};border:2px solid #f8fafc;display:flex;align-items:center;justify-content:center;color:#fff;font-size:10px;font-weight:700;">R</div>`,
    iconSize: [22, 22],
    iconAnchor: [11, 11],
  });
}

function MapViewportSync({ selectedIncident, recenterTick, fallbackCenter }) {
  const map = useMap();
  useEffect(() => {
    if (!map || typeof map.setView !== 'function') return;
    if (
      selectedIncident &&
      hasValidGps(
        selectedIncident.latitude ?? selectedIncident.lat,
        selectedIncident.longitude ?? selectedIncident.lng
      )
    ) {
      map.setView(
        [
          Number(selectedIncident.latitude ?? selectedIncident.lat),
          Number(selectedIncident.longitude ?? selectedIncident.lng),
        ],
        Math.max(map.getZoom?.() || 14, 14)
      );
    }
  }, [map, selectedIncident]);

  useEffect(() => {
    if (!map || typeof map.setView !== 'function' || recenterTick === 0) return;
    map.setView(fallbackCenter, 13);
  }, [map, recenterTick, fallbackCenter]);

  return null;
}

function ImperativeClusterLayer({
  incidents,
  nodes,
  selectedIncident,
  onSelectIncident,
}) {
  const map = useMap();

  useEffect(() => {
    if (
      !map ||
      typeof map.addLayer !== 'function' ||
      typeof L.markerClusterGroup !== 'function'
    ) {
      return undefined;
    }

    const clusterGroup = L.markerClusterGroup({
      maxClusterRadius: 44,
      spiderfyOnMaxZoom: true,
      showCoverageOnHover: false,
      iconCreateFunction: (cluster) => {
        const children = cluster.getAllChildMarkers();
        const maxSev = getClusterMaxSeverity(children);
        const palette = buildClusterColor(maxSev);
        return L.divIcon({
          html: `<div style="background:${palette.bg};border:2px solid ${palette.border};color:${palette.text};width:34px;height:34px;border-radius:9999px;display:flex;align-items:center;justify-content:center;font-weight:700;font-size:12px;font-family:monospace;">${cluster.getChildCount()}</div>`,
          className: 'mesh-severity-cluster',
          iconSize: L.point(34, 34),
        });
      },
    });

    incidents.forEach((inc) => {
      const lat = Number(inc.latitude ?? inc.lat);
      const lng = Number(inc.longitude ?? inc.lng);
      const sev = Number(inc.severity ?? inc.priority_score ?? 5);
      const isSelected =
        selectedIncident &&
        (selectedIncident.id === inc.id ||
          (selectedIncident.uuid && selectedIncident.uuid === inc.uuid));
      const marker = L.marker([lat, lng], {
        icon: createSosDivIcon(sev, isSelected),
        severity: sev,
      });
      marker.bindPopup(
        `<strong>${inc.title || inc.incident_type || 'SOS'}</strong><br/>Severity P${sev} · ${inc.status || 'OPEN'}`
      );
      marker.on('click', () => onSelectIncident?.(inc));
      clusterGroup.addLayer(marker);
    });

    nodes.forEach((node) => {
      const lat = Number(node.latitude ?? node.lat);
      const lng = Number(node.longitude ?? node.lng);
      const battText =
        node.batteryLevel !== null && node.batteryLevel !== undefined
          ? `${node.batteryLevel}%`
          : node.battery_level !== null && node.battery_level !== undefined
          ? `${node.battery_level}%`
          : 'Unknown';
      const marker = L.marker([lat, lng], {
        icon: createNodeDivIcon(node.status === 'ONLINE' || node.isOnline),
        severity: 1,
      });
      marker.bindPopup(
        `<strong>${node.name || node.nodeId || 'Mesh Node'}</strong><br/>Battery: ${battText}`
      );
      clusterGroup.addLayer(marker);
    });

    map.addLayer(clusterGroup);
    return () => {
      if (typeof map.removeLayer === 'function') {
        map.removeLayer(clusterGroup);
      }
    };
  }, [map, incidents, nodes, selectedIncident, onSelectIncident]);

  return null;
}

function SectorGeomanLayer({
  sectors,
  drawActive,
  sectorDraftType,
  sectorDraftLabel,
  onCreateSector,
}) {
  const map = useMap();
  const sectorLayerGroupRef = useRef(null);

  useEffect(() => {
    if (!map || typeof map.addLayer !== 'function') return undefined;

    if (!sectorLayerGroupRef.current) {
      sectorLayerGroupRef.current = L.layerGroup().addTo(map);
    }
    const group = sectorLayerGroupRef.current;
    group.clearLayers();

    sectors.forEach((sec) => {
      try {
        const color =
          sec.sector_type === 'EXCLUSION' || sec.sector_type === 'HAZARD'
            ? '#ef4444'
            : sec.sector_type === 'TRIAGE' || sec.sector_type === 'LZ'
            ? '#059669'
            : '#0284c7';
        if (sec.geometry?.type === 'Point' && sec.geometry?.radius) {
          const [lng, lat] = sec.geometry.coordinates;
          L.circle([lat, lng], {
            radius: Number(sec.geometry.radius),
            color,
            fillOpacity: 0.16,
          })
            .bindPopup(`${sec.label} (${sec.sector_type})`)
            .addTo(group);
        } else if (sec.geometry) {
          L.geoJSON(sec.geometry, {
            style: { color, weight: 2, fillOpacity: 0.16 },
          })
            .bindPopup(`${sec.label} (${sec.sector_type})`)
            .addTo(group);
        }
      } catch {
        // Ignore malformed persisted geometry gracefully
      }
    });

    return () => {
      group.clearLayers();
    };
  }, [map, sectors]);

  useEffect(() => {
    if (!map || !map.pm || typeof map.pm.addControls !== 'function') {
      return undefined;
    }

    if (drawActive) {
      map.pm.addControls({
        position: 'topleft',
        drawMarker: false,
        drawCircleMarker: false,
        drawPolyline: false,
        drawRectangle: true,
        drawPolygon: true,
        drawCircle: true,
        editMode: false,
        dragMode: false,
        cutPolygon: false,
        removalMode: false,
      });
    } else {
      map.pm.removeControls();
    }

    const handlePmCreate = async (e) => {
      const layer = e.layer;
      if (!layer) return;
      let geometry = null;
      if (typeof layer.getRadius === 'function' && typeof layer.getLatLng === 'function') {
        const c = layer.getLatLng();
        geometry = {
          type: 'Point',
          coordinates: [c.lng, c.lat],
          radius: Math.round(layer.getRadius()),
        };
      } else if (typeof layer.toGeoJSON === 'function') {
        geometry = layer.toGeoJSON().geometry;
      }
      if (typeof map.removeLayer === 'function') {
        map.removeLayer(layer);
      }
      if (geometry) {
        await onCreateSector?.({
          label: sectorDraftLabel || `${sectorDraftType} Sector`,
          sector_type: sectorDraftType,
          geometry,
        });
      }
    };

    map.on('pm:create', handlePmCreate);
    return () => {
      map.off('pm:create', handlePmCreate);
      if (map.pm?.removeControls) {
        map.pm.removeControls();
      }
    };
  }, [map, drawActive, sectorDraftType, sectorDraftLabel, onCreateSector]);

  return null;
}

export default function TacticalMap({
  incidents = [],
  nodes = [],
  responders = [],
  sectors = [],
  token,
  selectedIncident,
  onSelectIncident,
  onOpenDispatch,
  onSectorsChanged,
  enableSectorDraw = ENABLE_SECTOR_DRAW,
  localTileUrl = import.meta.env?.VITE_LOCAL_TILE_URL || '',
}) {
  const [viewMode, setViewMode] = useState('MAP'); // 'MAP' | 'LIST'
  const [tileKey, setTileKey] = useState('RF_MESH');
  const [isOnline, setIsOnline] = useState(() =>
    typeof navigator !== 'undefined' ? navigator.onLine !== false : true
  );
  const [showLegend, setShowLegend] = useState(false);
  const [clusteringEnabled, setClusteringEnabled] = useState(true);
  const [drawMode, setDrawMode] = useState(false);
  const [sectorDraftLabel, setSectorDraftLabel] = useState('Alpha Evac Sector');
  const [sectorDraftType, setSectorDraftType] = useState('EVACUATION');
  const [sectorError, setSectorError] = useState('');
  const [recenterTick, setRecenterTick] = useState(0);

  useEffect(() => {
    const onOnline = () => setIsOnline(true);
    const onOffline = () => setIsOnline(false);
    window.addEventListener('online', onOnline);
    window.addEventListener('offline', onOffline);
    return () => {
      window.removeEventListener('online', onOnline);
      window.removeEventListener('offline', onOffline);
    };
  }, []);

  const providers = useMemo(() => {
    if (!localTileUrl) return ONLINE_TILE_PROVIDERS;
    return {
      ...ONLINE_TILE_PROVIDERS,
      OFFLINE_LOCAL: {
        label: 'LOCAL OFFLINE',
        url: localTileUrl,
        attribution: 'Local Offline Tile Server',
      },
    };
  }, [localTileUrl]);

  const activeProvider = providers[tileKey] || providers.RF_MESH;
  const tileBadgeText =
    tileKey === 'OFFLINE_LOCAL' && localTileUrl
      ? 'OFFLINE TILES'
      : isOnline
      ? 'ONLINE TILES'
      : localTileUrl
      ? 'OFFLINE TILES'
      : 'NO MAP TILES';
  const tileBadgeClass =
    tileBadgeText === 'NO MAP TILES'
      ? 'bg-[#450a0a] text-[#fecaca] border-[#dc2626]'
      : tileBadgeText === 'OFFLINE TILES'
      ? 'bg-[#082f49] text-[#bae6fd] border-[#0284c7]'
      : 'bg-[#064e3b] text-[#a7f3d0] border-[#059669]';

  const validIncidents = useMemo(
    () =>
      incidents.filter((inc) =>
        hasValidGps(inc.latitude ?? inc.lat, inc.longitude ?? inc.lng)
      ),
    [incidents]
  );

  const awaitingGpsIncidents = useMemo(
    () =>
      incidents.filter(
        (inc) => !hasValidGps(inc.latitude ?? inc.lat, inc.longitude ?? inc.lng)
      ),
    [incidents]
  );

  const validNodes = useMemo(
    () =>
      nodes.filter((n) =>
        hasValidGps(n.latitude ?? n.lat, n.longitude ?? n.lng)
      ),
    [nodes]
  );

  const validResponders = useMemo(
    () =>
      responders.filter((r) =>
        hasValidGps(
          r.last_latitude ?? r.latitude ?? r.lat,
          r.last_longitude ?? r.longitude ?? r.lng
        )
      ),
    [responders]
  );

  const mapCenter = useMemo(() => {
    if (
      selectedIncident &&
      hasValidGps(
        selectedIncident.latitude ?? selectedIncident.lat,
        selectedIncident.longitude ?? selectedIncident.lng
      )
    ) {
      return [
        Number(selectedIncident.latitude ?? selectedIncident.lat),
        Number(selectedIncident.longitude ?? selectedIncident.lng),
      ];
    }
    if (validIncidents.length > 0) {
      const first = validIncidents[0];
      return [
        Number(first.latitude ?? first.lat),
        Number(first.longitude ?? first.lng),
      ];
    }
    if (validNodes.length > 0) {
      const first = validNodes[0];
      return [
        Number(first.latitude ?? first.lat),
        Number(first.longitude ?? first.lng),
      ];
    }
    return DEFAULT_CENTER;
  }, [selectedIncident, validIncidents, validNodes]);

  const handleSaveSector = async (sectorPayload) => {
    setSectorError('');
    try {
      await createV1Sector(token, sectorPayload);
      setDrawMode(false);
      onSectorsChanged?.();
    } catch (err) {
      setSectorError(err.message || 'Failed to save tactical sector.');
    }
  };

  const handleDeleteSector = async (sectorId) => {
    setSectorError('');
    try {
      await deleteV1Sector(token, sectorId);
      onSectorsChanged?.();
    } catch (err) {
      setSectorError(err.message || 'Failed to remove tactical sector.');
    }
  };

  const canImperativeCluster =
    typeof window !== 'undefined' &&
    typeof L.markerClusterGroup === 'function' &&
    Boolean(window.L || L.Map) &&
    typeof document !== 'undefined' &&
    !navigator.userAgent?.includes('jsdom');

  return (
    <section
      aria-label="Tactical Map Workspace"
      className="h-full w-full flex flex-col bg-[#090d16] relative overflow-hidden"
    >
      {/* Map Top Action Bar */}
      <div className="px-3 py-1.5 bg-[#111827] border-b border-[#334155] flex flex-wrap items-center justify-between gap-2 z-20 shrink-0">
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-xs font-bold uppercase tracking-wider text-[#f8fafc] flex items-center gap-1.5">
            <MapIcon className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
            <span>TACTICAL RADAR</span>
          </span>
          <span className="px-2 py-0.5 bg-[#1e293b] border border-[#475569] rounded text-[11px] font-mono text-[#cbd5e1]">
            {validIncidents.length} MAPPED
          </span>
          <span className="px-2 py-0.5 bg-[#1e293b] border border-[#475569] rounded text-[11px] font-mono text-[#a7f3d0]">
            FIELD UNITS: {validResponders.length}
          </span>
          <span
            data-testid="tile-source-badge"
            className={`px-2 py-0.5 border rounded text-[11px] font-mono font-bold ${tileBadgeClass}`}
          >
            {tileBadgeText}
          </span>
          {awaitingGpsIncidents.length > 0 && (
            <button
              type="button"
              data-testid="awaiting-gps-badge"
              onClick={() => setViewMode((m) => (m === 'LIST' ? 'MAP' : 'LIST'))}
              className="min-h-[44px] px-2.5 py-1 bg-[#451a03] hover:bg-[#78350f] border border-[#d97706] rounded text-[11px] font-mono font-bold text-[#fde68a]"
              title="Click to toggle unmapped incidents list"
            >
              {awaitingGpsIncidents.length} AWAITING GPS FIX
            </button>
          )}
        </div>

        <div className="flex items-center gap-1.5 flex-wrap">
          {viewMode === 'MAP' &&
            Object.entries(providers).map(([key, prov]) => (
              <button
                key={key}
                type="button"
                onClick={() => setTileKey(key)}
                className={`min-h-[44px] px-2.5 py-1.5 border rounded text-[11px] font-bold ${
                  tileKey === key
                    ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                    : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
                }`}
              >
                {prov.label}
              </button>
            ))}
          <button
            type="button"
            data-testid="toggle-map-list-btn"
            onClick={() => setViewMode((m) => (m === 'MAP' ? 'LIST' : 'MAP'))}
            className="min-h-[44px] px-3 py-1.5 bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded text-xs font-semibold flex items-center gap-1.5"
          >
            {viewMode === 'MAP' ? (
              <>
                <List className="w-3.5 h-3.5 text-[#38bdf8]" aria-hidden="true" />
                <span>Accessible List</span>
              </>
            ) : (
              <>
                <MapIcon className="w-3.5 h-3.5 text-[#38bdf8]" aria-hidden="true" />
                <span>Radar Canvas</span>
              </>
            )}
          </button>

          <button
            type="button"
            data-testid="toggle-legend-btn"
            aria-expanded={showLegend}
            onClick={() => setShowLegend((v) => !v)}
            className="min-h-[44px] px-3 py-1.5 bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded text-xs font-semibold flex items-center gap-1.5"
          >
            <Layers className="w-3.5 h-3.5 text-[#38bdf8]" aria-hidden="true" />
            <span>Legend</span>
          </button>

          {viewMode === 'MAP' && (
            <>
              <button
                type="button"
                onClick={() => setClusteringEnabled((v) => !v)}
                className={`min-h-[44px] px-3 py-1.5 border rounded text-xs font-semibold ${
                  clusteringEnabled
                    ? 'bg-[#082f49] text-[#bae6fd] border-[#0284c7]'
                    : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
                }`}
              >
                {clusteringEnabled ? 'Clustered' : 'Unclustered'}
              </button>

              {enableSectorDraw && (
                <button
                  type="button"
                  data-testid="toggle-sector-draw-btn"
                  onClick={() => setDrawMode((v) => !v)}
                  className={`min-h-[44px] px-3 py-1.5 border rounded text-xs font-semibold flex items-center gap-1.5 ${
                    drawMode
                      ? 'bg-[#047857] text-[#f8fafc] border-[#34d399]'
                      : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
                  }`}
                >
                  <Pentagon className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>{drawMode ? 'Exit Sector Draw' : 'Command Sectors'}</span>
                </button>
              )}

              <button
                type="button"
                aria-label="Recenter tactical map"
                onClick={() => setRecenterTick((t) => t + 1)}
                className="min-w-[44px] min-h-[44px] px-2.5 bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded flex items-center justify-center"
              >
                <Crosshair className="w-4 h-4" aria-hidden="true" />
              </button>
            </>
          )}
        </div>
      </div>

      {/* Sector Draw Configuration Bar (Explicit Command-Only Scope) */}
      {drawMode && enableSectorDraw && (
        <div
          data-testid="sector-draw-toolbar"
          className="px-3 py-2 bg-[#0f172a] border-b border-[#334155] flex flex-wrap items-center justify-between gap-2 z-20 text-xs"
        >
          <div className="flex flex-wrap items-center gap-2">
            <span className="px-2 py-0.5 bg-[#451a03] border border-[#d97706] rounded font-mono font-bold text-[10px] text-[#fde68a]">
              COMMAND ONLY — NOT BROADCAST TO MESH
            </span>
            <input
              type="text"
              aria-label="Sector label"
              value={sectorDraftLabel}
              onChange={(e) => setSectorDraftLabel(e.target.value)}
              placeholder="Sector name..."
              className="min-h-[44px] bg-[#111827] border border-[#475569] rounded px-2.5 text-xs text-[#f8fafc]"
            />
            <select
              aria-label="Sector type"
              value={sectorDraftType}
              onChange={(e) => setSectorDraftType(e.target.value)}
              className="min-h-[44px] bg-[#111827] border border-[#475569] rounded px-2.5 text-xs text-[#f8fafc]"
            >
              <option value="EVACUATION">EVACUATION</option>
              <option value="EXCLUSION">EXCLUSION ZONE</option>
              <option value="LZ">LANDING ZONE (LZ)</option>
              <option value="TRIAGE">TRIAGE AREA</option>
            </select>
          </div>
          {sectorError && (
            <span role="alert" className="text-xs text-[#fecaca]">
              {sectorError}
            </span>
          )}
        </div>
      )}

      {/* Map Legend Overlay */}
      {showLegend && (
        <div
          data-testid="map-legend"
          className="absolute top-16 right-3 z-[40] w-64 bg-[#111827] border border-[#475569] rounded-md p-3 shadow-2xl space-y-2 text-xs"
        >
          <div className="flex items-center justify-between border-b border-[#334155] pb-1.5">
            <span className="font-bold uppercase text-[#f8fafc]">Symbology Legend</span>
            <button
              type="button"
              aria-label="Close legend"
              onClick={() => setShowLegend(false)}
              className="min-w-[44px] min-h-[44px] -my-2 -mr-2 flex items-center justify-center text-[#cbd5e1]"
            >
              <X className="w-4 h-4" aria-hidden="true" />
            </button>
          </div>
          <div className="space-y-1.5 text-[11px] text-[#e2e8f0]">
            <div className="flex items-center gap-2">
              <span className="w-3.5 h-3.5 rounded-full bg-[#dc2626] border border-white inline-block" />
              <span>Critical SOS (P9–P10)</span>
            </div>
            <div className="flex items-center gap-2">
              <span className="w-3.5 h-3.5 rounded-full bg-[#d97706] border border-white inline-block" />
              <span>High Priority SOS (P6–P8)</span>
            </div>
            <div className="flex items-center gap-2">
              <span className="w-3.5 h-3.5 rounded-full bg-[#0284c7] border border-white inline-block" />
              <span>Standard Beacon (P1–P5)</span>
            </div>
            <div className="flex items-center gap-2">
              <span className="w-3.5 h-3.5 rounded-sm bg-[#059669] border border-white inline-block" />
              <span>Online Mesh Node / Available Unit</span>
            </div>
            <div className="flex items-center gap-2">
              <span className="w-3.5 h-3.5 border-2 border-[#ef4444] bg-[#ef4444]/20 inline-block" />
              <span>Hazard / Staging Sector (Web Only)</span>
            </div>
          </div>
        </div>
      )}

      {/* Main Content Area: Leaflet Radar Canvas OR Accessible List View */}
      {viewMode === 'LIST' ? (
        <div
          data-testid="map-accessible-list"
          className="flex-1 overflow-y-auto p-4 space-y-4 bg-[#090d16]"
        >
          <div>
            <h3 className="text-xs font-bold uppercase tracking-wider text-[#f8fafc] mb-2">
              Incidents ({incidents.length})
            </h3>
            {incidents.length === 0 ? (
              <p className="text-xs text-[#94a3b8]">No incidents reported.</p>
            ) : (
              <div className="space-y-2">
                {incidents.map((inc, i) => {
                  const gpsOk = hasValidGps(
                    inc.latitude ?? inc.lat,
                    inc.longitude ?? inc.lng
                  );
                  return (
                    <div
                      key={inc.id || inc.uuid || `list-inc-${i}`}
                      className="p-3 bg-[#111827] border border-[#334155] rounded flex items-center justify-between gap-2 text-xs"
                    >
                      <div className="min-w-0">
                        <p className="font-bold text-[#f8fafc] truncate">
                          #{inc.id || inc.uuid} {inc.title || inc.incident_type || 'SOS'} (P
                          {inc.severity ?? inc.priority_score ?? '?'})
                        </p>
                        <p className="font-mono text-[11px] text-[#cbd5e1]">
                          {gpsOk
                            ? `Coords: ${Number(inc.latitude ?? inc.lat).toFixed(4)}, ${Number(
                                inc.longitude ?? inc.lng
                              ).toFixed(4)}`
                            : 'AWAITING GPS FIX'}
                        </p>
                      </div>
                      {onOpenDispatch && (
                        <button
                          type="button"
                          onClick={() => onOpenDispatch(inc)}
                          className="min-h-[44px] px-3 bg-[#0369a1] text-[#f8fafc] rounded font-bold shrink-0"
                        >
                          DISPATCH
                        </button>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </div>

          <div>
            <h3 className="text-xs font-bold uppercase tracking-wider text-[#f8fafc] mb-2">
              Mesh Nodes ({nodes.length})
            </h3>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-2">
              {nodes.map((node, i) => {
                const batt = node.batteryLevel ?? node.battery_level;
                const gpsOk = hasValidGps(
                  node.latitude ?? node.lat,
                  node.longitude ?? node.lng
                );
                return (
                  <div
                    key={node.id || node.nodeId || `list-node-${i}`}
                    className="p-2.5 bg-[#111827] border border-[#334155] rounded text-xs"
                  >
                    <p className="font-bold text-[#f8fafc]">
                      {node.name || node.nodeId || `Node #${i + 1}`}
                    </p>
                    <p className="font-mono text-[11px] text-[#cbd5e1]">
                      Battery: {batt !== null && batt !== undefined ? `${batt}%` : 'Unknown'} ·{' '}
                      {gpsOk
                        ? `${Number(node.latitude ?? node.lat).toFixed(4)}, ${Number(
                            node.longitude ?? node.lng
                          ).toFixed(4)}`
                        : 'AWAITING GPS FIX'}
                    </p>
                  </div>
                );
              })}
            </div>
          </div>

          <div>
            <h3 className="text-xs font-bold uppercase tracking-wider text-[#f8fafc] mb-2">
              Command Sectors ({sectors.length})
            </h3>
            {sectors.length === 0 ? (
              <p className="text-xs text-[#94a3b8]">No command sectors defined.</p>
            ) : (
              <div className="space-y-1.5">
                {sectors.map((sec) => (
                  <div
                    key={sec.id}
                    className="p-2.5 bg-[#111827] border border-[#334155] rounded flex items-center justify-between gap-2 text-xs"
                  >
                    <div>
                      <span className="font-bold text-[#f8fafc]">{sec.label}</span>
                      <span className="ml-2 font-mono text-[11px] text-[#38bdf8]">
                        {sec.sector_type}
                      </span>
                    </div>
                    <button
                      type="button"
                      aria-label={`Delete sector ${sec.label}`}
                      onClick={() => handleDeleteSector(sec.id)}
                      className="min-w-[44px] min-h-[44px] flex items-center justify-center bg-[#450a0a] text-[#fecaca] border border-[#dc2626] rounded"
                    >
                      <Trash2 className="w-4 h-4" aria-hidden="true" />
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      ) : (
        <div
          className={`flex-1 relative tactical-map-container ${
            tileBadgeText === 'NO MAP TILES' ? 'tactical-radar-grid' : 'bg-[#090d16]'
          }`}
        >
          {tileBadgeText === 'NO MAP TILES' && (
            <div
              data-testid="no-tiles-warning"
              role="status"
              className="absolute top-3 left-3 z-[40] max-w-md bg-[#450a0a] border border-[#dc2626] text-[#fecaca] text-xs px-3 py-2 rounded shadow flex flex-wrap items-center justify-between gap-2"
            >
              <div className="flex items-center gap-2">
                <AlertTriangle className="w-4 h-4 text-[#f87171] shrink-0" aria-hidden="true" />
                <span>
                  NO MAP TILES: Offline grid active. Markers remain plotted.
                </span>
              </div>
              <button
                type="button"
                onClick={() => setViewMode('LIST')}
                className="min-h-[44px] px-2.5 bg-[#7f1d1d] hover:bg-[#991b1b] text-[#ffffff] border border-[#fca5a5] rounded text-[11px] font-bold shrink-0"
              >
                View unmapped list
              </button>
            </div>
          )}
          <MapContainer
            center={mapCenter}
            zoom={13}
            style={{ height: '100%', width: '100%', background: '#090d16' }}
            attributionControl={false}
          >
            <TileLayer
              key={activeProvider.url}
              url={activeProvider.url}
              attribution={activeProvider.attribution}
            />
            <MapViewportSync
              selectedIncident={selectedIncident}
              recenterTick={recenterTick}
              fallbackCenter={mapCenter}
            />

            {clusteringEnabled && canImperativeCluster ? (
              <ImperativeClusterLayer
                incidents={validIncidents}
                nodes={validNodes}
                selectedIncident={selectedIncident}
                onSelectIncident={onSelectIncident}
              />
            ) : (
              <>
                {validIncidents.map((inc, idx) => {
                  const lat = Number(inc.latitude ?? inc.lat);
                  const lng = Number(inc.longitude ?? inc.lng);
                  const sev = Number(inc.severity ?? inc.priority_score ?? 5);
                  const isSelected =
                    selectedIncident &&
                    (selectedIncident.id === inc.id ||
                      (selectedIncident.uuid && selectedIncident.uuid === inc.uuid));
                  return (
                    <Marker
                      key={inc.id || inc.uuid || `sos-${idx}`}
                      position={[lat, lng]}
                      icon={createSosDivIcon(sev, isSelected)}
                      eventHandlers={{
                        click: () => onSelectIncident?.(inc),
                      }}
                    >
                      <Popup>
                        <div className="text-xs font-sans space-y-1 min-w-[160px]">
                          <p className="font-bold">
                            {inc.title || inc.incident_type || 'SOS Beacon'}
                          </p>
                          <p>
                            Severity: P{sev} ({inc.status || 'OPEN'})
                          </p>
                          <p className="font-mono text-[11px]">
                            {lat.toFixed(5)}, {lng.toFixed(5)}
                          </p>
                          {onOpenDispatch && (
                            <button
                              type="button"
                              onClick={() => onOpenDispatch(inc)}
                              className="w-full min-h-[44px] mt-1 px-2 py-1 bg-[#0284c7] text-white rounded font-bold flex items-center justify-center gap-1"
                            >
                              <Send className="w-3 h-3" aria-hidden="true" />
                              <span>DISPATCH UNIT</span>
                            </button>
                          )}
                        </div>
                      </Popup>
                    </Marker>
                  );
                })}

                {validNodes.map((node, idx) => {
                  const lat = Number(node.latitude ?? node.lat);
                  const lng = Number(node.longitude ?? node.lng);
                  const batt = node.batteryLevel ?? node.battery_level;
                  return (
                    <Marker
                      key={node.id || node.nodeId || `node-${idx}`}
                      position={[lat, lng]}
                      icon={createNodeDivIcon(node.status === 'ONLINE' || node.isOnline)}
                    >
                      <Popup>
                        <div className="text-xs font-sans space-y-1">
                          <p className="font-bold flex items-center gap-1">
                            <Radio className="w-3 h-3" aria-hidden="true" />
                            <span>{node.name || node.nodeId || `Node #${idx + 1}`}</span>
                          </p>
                          <p>
                            Battery:{' '}
                            {batt !== null && batt !== undefined ? `${batt}%` : 'Unknown'}
                          </p>
                        </div>
                      </Popup>
                    </Marker>
                  );
                })}
              </>
            )}

            {/* Field Responders (rendered directly with live availability badge) */}
            {validResponders.map((resp, idx) => {
              const lat = Number(resp.last_latitude ?? resp.latitude ?? resp.lat);
              const lng = Number(resp.last_longitude ?? resp.longitude ?? resp.lng);
              const avail = (resp.availability || resp.status || 'UNKNOWN').toUpperCase();
              return (
                <Marker
                  key={resp.id || `resp-${idx}`}
                  position={[lat, lng]}
                  icon={createResponderDivIcon(avail)}
                >
                  <Popup>
                    <div className="text-xs font-sans space-y-1">
                      <p className="font-bold flex items-center gap-1">
                        <Shield className="w-3 h-3" aria-hidden="true" />
                        <span>{resp.name || resp.callsign || `Responder #${resp.id}`}</span>
                      </p>
                      <p>Status: {avail}</p>
                      <p className="font-mono text-[11px]">
                        {lat.toFixed(5)}, {lng.toFixed(5)}
                      </p>
                    </div>
                  </Popup>
                </Marker>
              );
            })}

            {enableSectorDraw && (
              <SectorGeomanLayer
                sectors={sectors}
                drawActive={drawMode}
                sectorDraftType={sectorDraftType}
                sectorDraftLabel={sectorDraftLabel}
                onCreateSector={handleSaveSector}
              />
            )}
          </MapContainer>
        </div>
      )}
    </section>
  );
}
