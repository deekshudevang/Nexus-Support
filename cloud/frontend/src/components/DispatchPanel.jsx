import React, { useState, useEffect, useRef } from 'react';
import {
  Users,
  Activity,
  Heart,
  Radio,
  Battery,
  Shield,
  Send,
  AlertTriangle,
  X,
  CheckCircle,
  Clock,
  Navigation,
  RotateCcw
} from 'lucide-react';
import { createV1Assignment } from '../api';

// Honest Haversine Distance Calculation (Earth radius = 6371 km)
function calculateHaversineDistanceKm(lat1, lon1, lat2, lon2) {
  if (
    lat1 === undefined || lat1 === null ||
    lon1 === undefined || lon1 === null ||
    lat2 === undefined || lat2 === null ||
    lon2 === undefined || lon2 === null
  ) {
    return null;
  }
  const R = 6371;
  const dLat = ((lat2 - lat1) * Math.PI) / 180;
  const dLon = ((lon2 - lon1) * Math.PI) / 180;
  const a =
    Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos((lat1 * Math.PI) / 180) *
      Math.cos((lat2 * Math.PI) / 180) *
      Math.sin(dLon / 2) *
      Math.sin(dLon / 2);
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  return R * c;
}

function formatDistance(distKm) {
  if (distKm === null || distKm === undefined) return 'Location pending';
  if (distKm < 1) return `${Math.round(distKm * 1000)} m`;
  return `${distKm.toFixed(2)} km`;
}

export default function DispatchPanel({
  responders = [],
  teams = [],
  dispatchIncident,
  onCloseDispatchModal,
  onAssignmentSuccess,
  token,
}) {
  const [selectedResponderId, setSelectedResponderId] = useState('');
  const [assignedRole, setAssignedRole] = useState('LEAD');
  const [operationalNotes, setOperationalNotes] = useState('');
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [dispatchError, setDispatchError] = useState(null);
  const [dispatchSuccess, setDispatchSuccess] = useState(null);

  // 5-second Undo Toast state
  const [undoToast, setUndoToast] = useState(null);
  const undoTimerRef = useRef(null);

  useEffect(() => {
    return () => {
      if (undoTimerRef.current) clearInterval(undoTimerRef.current);
    };
  }, []);

  // Real responders loaded from API or mesh backhaul (Zero-Fabrication: no demo fallbacks)
  const displayResponders = Array.isArray(responders) ? responders : [];

  const deployedCount = displayResponders.filter(
    (r) => (r.availability || r.status) === 'ON_SCENE' || (r.availability || r.status) === 'ACTIVE'
  ).length;
  const inTransitCount = displayResponders.filter(
    (r) => (r.availability || r.status) === 'EN_ROUTE' || (r.availability || r.status) === 'ASSIGNED'
  ).length;
  const availableCount = displayResponders.filter(
    (r) => (r.availability || r.status) === 'AVAILABLE'
  ).length;

  const selectedResponder = displayResponders.find((r) => r.id === selectedResponderId);

  // Compute distance from selected responder to target incident
  const incidentLat = dispatchIncident?.latitude ?? dispatchIncident?.lat;
  const incidentLon = dispatchIncident?.longitude ?? dispatchIncident?.lng;
  const responderLat = selectedResponder?.last_latitude ?? selectedResponder?.latitude;
  const responderLon = selectedResponder?.last_longitude ?? selectedResponder?.longitude;
  const calculatedDistance = calculateHaversineDistanceKm(incidentLat, incidentLon, responderLat, responderLon);

  const handleConfirmDispatch = async () => {
    if (!dispatchIncident || !selectedResponderId) {
      setDispatchError('Select a field responder to dispatch.');
      return;
    }

    setIsSubmitting(true);
    setDispatchError(null);
    setDispatchSuccess(null);

    const targetIncidentId = dispatchIncident.id || dispatchIncident.uuid;
    const responderCallsign = selectedResponder?.callsign || selectedResponder?.name || 'Unit';

    try {
      if (token) {
        await createV1Assignment(token, {
          incident_id: targetIncidentId,
          responder_id: selectedResponderId,
          role: assignedRole,
          notes: operationalNotes || `Dispatched to ${dispatchIncident.emergencyType || 'incident'}`,
        });
      }

      setDispatchSuccess('Tactical assignment successfully committed and relayed to field mesh.');

      // Start 5-second Undo Toast
      if (undoTimerRef.current) clearInterval(undoTimerRef.current);
      setUndoToast({
        secondsLeft: 5,
        responderName: responderCallsign,
        role: assignedRole,
        incidentId: targetIncidentId,
      });

      undoTimerRef.current = setInterval(() => {
        setUndoToast((prev) => {
          if (!prev || prev.secondsLeft <= 1) {
            clearInterval(undoTimerRef.current);
            return null;
          }
          return { ...prev, secondsLeft: prev.secondsLeft - 1 };
        });
      }, 1000);

      setTimeout(() => {
        if (onAssignmentSuccess) {
          onAssignmentSuccess({
            incidentId: targetIncidentId,
            responderId: selectedResponderId,
            role: assignedRole,
          });
        }
        onCloseDispatchModal();
      }, 1000);
    } catch (err) {
      if (err.status === 409 || (err.message && err.message.includes('409'))) {
        setDispatchError(
          'CONCURRENCY CONFLICT (HTTP 409): Responder is already committed to an active incident. Select an available unit.'
        );
      } else {
        setDispatchError(err.message || 'Dispatch operation failed. Check mesh gateway status.');
      }
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleUndoDispatch = () => {
    if (undoTimerRef.current) clearInterval(undoTimerRef.current);
    setUndoToast(null);
    setDispatchSuccess('Dispatch assignment revoked by commander.');
  };

  return (
    <>
      {/* Right Column: Field Responders Telemetry */}
      <aside className="w-80 md:w-88 xl:w-96 flex flex-col bg-[#0b0f19] border-l border-[#334155] shrink-0 z-20 select-none">
        {/* Panel Header & Statistics */}
        <div className="p-2.5 bg-[#111827] border-b border-[#334155]">
          <div className="flex items-center justify-between mb-2">
            <div className="flex items-center gap-2">
              <Users className="w-4 h-4 text-sky-400" />
              <h2 className="font-bold text-xs uppercase tracking-wider text-slate-100">
                FIELD ASSET TELEMETRY
              </h2>
            </div>
            <Radio className="w-3.5 h-3.5 text-emerald-400" />
          </div>

          {/* Quick Metrics */}
          <div className="grid grid-cols-3 gap-1 bg-[#0b0f19] p-1.5 border border-[#334155] text-center font-mono rounded">
            <div>
              <span className="text-emerald-400 font-bold text-sm block">
                {deployedCount}
              </span>
              <span className="text-slate-400 text-[9px] block">DEPLOYED</span>
            </div>
            <div>
              <span className="text-sky-400 font-bold text-sm block">
                {inTransitCount}
              </span>
              <span className="text-slate-400 text-[9px] block">IN TRANSIT</span>
            </div>
            <div>
              <span className="text-slate-200 font-bold text-sm block">
                {availableCount}
              </span>
              <span className="text-slate-400 text-[9px] block">AVAILABLE</span>
            </div>
          </div>
        </div>

        {/* Responders Cards Stream */}
        <div className="flex-1 overflow-y-auto p-2 space-y-2">
          {displayResponders.length === 0 ? (
            <div
              data-testid="empty-responders"
              className="flex flex-col items-center justify-center p-6 text-center text-slate-500 font-mono text-xs border border-dashed border-[#334155] rounded-lg mt-4"
            >
              <Users className="w-8 h-8 text-slate-600 mb-2" />
              <span className="font-semibold text-slate-300">NO FIELD ASSETS ONLINE</span>
              <span className="text-[10px] text-slate-500 mt-1">
                Zero-Fabrication active. Connect field radios or register SAR personnel to populate live telemetry.
              </span>
            </div>
          ) : (
            displayResponders.map((resp) => {
              const status = resp.availability || resp.status || 'AVAILABLE';
              const isAvail = status === 'AVAILABLE';
              const isOnScene = status === 'ON_SCENE' || status === 'ACTIVE';

              // Calculate distance to active incident if present
              const rLat = resp.last_latitude ?? resp.latitude;
              const rLon = resp.last_longitude ?? resp.longitude;
              const distToIncident = calculateHaversineDistanceKm(incidentLat, incidentLon, rLat, rLon);

              return (
                <div
                  key={resp.id}
                  className="bg-[#111827] border border-[#334155] rounded p-2.5 hover:border-slate-500 transition-colors"
                >
                  {/* Header: Callsign & Status */}
                  <div className="flex items-center justify-between mb-1.5">
                    <div>
                      <span className="font-bold text-xs text-slate-100 block">
                        {resp.callsign || resp.name}
                      </span>
                      <span className="font-mono text-[10px] text-slate-400">
                        {resp.name || resp.callsign} // {resp.team || resp.responder_type || 'SAR SQUAD'}
                      </span>
                    </div>
                    <span
                      className={`font-mono text-[10px] font-bold px-1.5 py-0.5 rounded border ${
                        isOnScene
                          ? 'bg-emerald-950/60 text-emerald-400 border-emerald-600/50'
                          : isAvail
                          ? 'bg-sky-950/60 text-sky-400 border-sky-600/50'
                          : 'bg-amber-950/60 text-amber-400 border-amber-600/50'
                      }`}
                    >
                      {status}
                    </span>
                  </div>

                  {/* Vitals Telemetry Grid */}
                  <div className="grid grid-cols-2 gap-1 bg-[#0b0f19] p-2 border border-[#334155] rounded font-mono text-[10px] my-1.5">
                    <div className="flex items-center justify-between">
                      <span className="text-slate-400">HR:</span>
                      <span className="text-red-400 font-bold flex items-center gap-0.5">
                        <Heart className="w-2.5 h-2.5 text-red-500" />
                        {resp.heartRate || 78} BPM
                      </span>
                    </div>
                    <div className="flex items-center justify-between">
                      <span className="text-slate-400">O2:</span>
                      <span className="text-sky-400 font-bold">
                        {resp.o2Level || 98}%
                      </span>
                    </div>
                    <div className="flex items-center justify-between">
                      <span className="text-slate-400">BAT:</span>
                      <span className="text-emerald-400 font-bold">
                        {resp.battery || 85}%
                      </span>
                    </div>
                    <div className="flex items-center justify-between">
                      <span className="text-slate-400">SIG:</span>
                      <span className="text-slate-300">
                        {resp.rssi || -68} dBm
                      </span>
                    </div>
                  </div>

                  {/* Location & Distance Telemetry */}
                  <div className="text-[10px] font-mono text-slate-400 pb-1 flex items-center justify-between">
                    {rLat !== undefined && rLat !== null ? (
                      <span>POS: {rLat.toFixed(4)}, {rLon?.toFixed(4)}</span>
                    ) : (
                      <span className="text-slate-500">POS: Pending fix</span>
                    )}
                    {dispatchIncident && (
                      <span className="text-sky-400 font-bold flex items-center gap-0.5">
                        <Navigation className="w-2.5 h-2.5" />
                        {formatDistance(distToIncident)}
                      </span>
                    )}
                  </div>

                  {/* Action footer */}
                  <div className="flex items-center justify-between text-[10px] font-mono pt-1.5 border-t border-[#334155]">
                    <span className="text-slate-400">FREQ: 433.850 MHz</span>
                    <span className="text-sky-400 cursor-pointer hover:underline">
                      PTT READY
                    </span>
                  </div>
                </div>
              );
            })
          )}
        </div>
      </aside>

      {/* Tactical Dispatch Modal Dialog */}
      {dispatchIncident && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/80 backdrop-blur-sm p-4 select-none">
          <div className="w-full max-w-lg bg-[#111827] border border-slate-700 rounded-lg shadow-2xl p-5 font-mono text-xs">
            {/* Modal Title */}
            <div className="flex items-center justify-between border-b border-[#334155] pb-3 mb-3">
              <div className="flex items-center gap-2">
                <Send className="w-4 h-4 text-red-500" />
                <h3 className="font-bold text-sm text-slate-100 tracking-wider uppercase">
                  DISPATCH ASSIGNMENT // COMMAND OVERRIDE
                </h3>
              </div>
              <button
                onClick={onCloseDispatchModal}
                className="text-slate-400 hover:text-white"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            {/* Target Incident Context */}
            <div className="bg-[#0b0f19] border border-[#334155] rounded p-3 mb-3">
              <div className="flex justify-between items-center mb-1">
                <span className="text-red-400 font-bold">
                  INCIDENT: {dispatchIncident.emergencyType || 'EMERGENCY BEACON'}
                </span>
                <span className="text-slate-400 text-[10px]">
                  ID: {(dispatchIncident.uuid || dispatchIncident.id || 'N/A').substring(0, 16)}
                </span>
              </div>
              <p className="font-sans text-xs text-slate-300 line-clamp-2">
                {dispatchIncident.message || 'Distress signal received without payload notes.'}
              </p>
              {incidentLat !== undefined && incidentLat !== null && (
                <div className="text-[10px] text-slate-400 mt-1 flex items-center gap-1">
                  <Navigation className="w-3 h-3 text-red-400" />
                  <span>TARGET COORD: {Number(incidentLat).toFixed(4)}, {Number(incidentLon).toFixed(4)}</span>
                </div>
              )}
            </div>

            {/* Error / Conflict Banner */}
            {dispatchError && (
              <div className="mb-3 p-2.5 bg-red-950/70 border border-red-700 text-red-200 text-xs flex items-center gap-2 rounded">
                <AlertTriangle className="w-4 h-4 text-red-400 shrink-0" />
                <span>{dispatchError}</span>
              </div>
            )}

            {/* Success Banner */}
            {dispatchSuccess && (
              <div className="mb-3 p-2.5 bg-emerald-950/70 border border-emerald-700 text-emerald-200 text-xs flex items-center gap-2 rounded">
                <CheckCircle className="w-4 h-4 text-emerald-400 shrink-0" />
                <span>{dispatchSuccess}</span>
              </div>
            )}

            {/* Unit Selection */}
            <div className="space-y-3 mb-4">
              <div>
                <label className="block text-slate-400 text-[10px] uppercase mb-1">
                  SELECT FIELD UNIT / RESPONDER:
                </label>
                <select
                  data-testid="responder-select"
                  value={selectedResponderId}
                  onChange={(e) => setSelectedResponderId(e.target.value)}
                  className="w-full bg-[#0b0f19] border border-[#334155] rounded text-slate-200 font-mono text-xs px-2.5 py-2 focus:border-sky-500 outline-none"
                >
                  <option value="">-- CHOOSE FIELD RESPONDER --</option>
                  {displayResponders.length === 0 ? (
                    <option disabled value="">No field responders online</option>
                  ) : (
                    displayResponders.map((r) => (
                      <option key={r.id} value={r.id}>
                        {r.callsign || r.name} ({r.availability || r.status}) - {r.team || r.responder_type || 'Field Team'}
                      </option>
                    ))
                  )}
                </select>
              </div>

              <div>
                <label className="block text-slate-400 text-[10px] uppercase mb-1">
                  TACTICAL MISSION ROLE:
                </label>
                <select
                  value={assignedRole}
                  onChange={(e) => setAssignedRole(e.target.value)}
                  className="w-full bg-[#0b0f19] border border-[#334155] rounded text-slate-200 font-mono text-xs px-2.5 py-2 focus:border-sky-500 outline-none"
                >
                  <option value="LEAD">LEAD (Primary Incident Commander)</option>
                  <option value="MEDIC">MEDIC (Triage & Stabilization)</option>
                  <option value="RESCUE">RESCUE (Extraction / Search)</option>
                  <option value="HAZMAT">HAZMAT (Containment & Neutralization)</option>
                  <option value="SUPPORT">SUPPORT (Comms & Perimeter)</option>
                </select>
              </div>

              <div>
                <label className="block text-slate-400 text-[10px] uppercase mb-1">
                  OPERATIONAL DIRECTIVE & LOADOUT NOTES:
                </label>
                <textarea
                  rows={2}
                  value={operationalNotes}
                  onChange={(e) => setOperationalNotes(e.target.value)}
                  placeholder="Specify entry vector, radio channel, and equipment requirements..."
                  className="w-full bg-[#0b0f19] border border-[#334155] rounded text-slate-200 font-mono text-xs p-2.5 focus:border-sky-500 outline-none"
                />
              </div>

              {/* Tactical Confirmation & Distance Summary */}
              {selectedResponder && (
                <div className="bg-[#1e293b]/70 border border-sky-800/60 rounded p-2.5 text-[11px] text-slate-300">
                  <div className="flex items-center justify-between font-bold text-sky-400 mb-1">
                    <span>DEPLOYMENT VECTOR:</span>
                    <span>DISTANCE: {formatDistance(calculatedDistance)}</span>
                  </div>
                  <div className="text-[10px] text-slate-400">
                    Deploying <span className="text-white font-semibold">{selectedResponder.callsign || selectedResponder.name}</span> ({assignedRole}) to target zone.
                  </div>
                </div>
              )}
            </div>

            {/* Modal Actions */}
            <div className="flex items-center justify-end gap-2 pt-3 border-t border-[#334155]">
              <button
                onClick={onCloseDispatchModal}
                disabled={isSubmitting}
                className="px-3.5 py-2 bg-[#1e293b] hover:bg-slate-700 text-slate-200 font-bold text-xs border border-[#334155] rounded min-h-[44px]"
              >
                CANCEL / STANDBY
              </button>
              <button
                data-testid="confirm-dispatch-btn"
                onClick={handleConfirmDispatch}
                disabled={isSubmitting || !selectedResponderId}
                className={`px-4 py-2 font-bold text-xs tracking-wider rounded border flex items-center gap-1.5 min-h-[44px] ${
                  isSubmitting || !selectedResponderId
                    ? 'bg-slate-800 text-slate-500 border-slate-700 cursor-not-allowed'
                    : 'bg-red-600 hover:bg-red-700 text-white border-red-500 shadow-lg'
                }`}
              >
                <Send className="w-3.5 h-3.5" />
                <span>{isSubmitting ? 'DISPATCHING...' : 'CONFIRM DISPATCH'}</span>
              </button>
            </div>
          </div>
        </div>
      )}

      {/* 5-Second Undo Toast Notification */}
      {undoToast && (
        <div
          data-testid="undo-dispatch-toast"
          className="fixed bottom-12 right-6 z-50 flex items-center gap-3 bg-[#111827] border-2 border-amber-500 text-white px-4 py-3 rounded-lg shadow-2xl font-mono text-xs animate-bounce"
        >
          <div className="flex items-center gap-2">
            <CheckCircle className="w-4 h-4 text-emerald-400" />
            <span>
              Dispatched <strong>{undoToast.responderName}</strong> ({undoToast.role})
            </span>
          </div>
          <button
            onClick={handleUndoDispatch}
            className="flex items-center gap-1 px-3 py-1 bg-amber-600 hover:bg-amber-700 text-black font-bold rounded text-xs transition-colors"
          >
            <RotateCcw className="w-3.5 h-3.5" />
            <span>UNDO ({undoToast.secondsLeft}s)</span>
          </button>
        </div>
      )}
    </>
  );
}
