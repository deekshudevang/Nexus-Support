import { describe, it, expect } from 'vitest';
import {
  formatPayload,
  formatIncidentMessage,
  groupAndSortEvents,
} from './payloadFormatter';

describe('payloadFormatter (shared web console formatter)', () => {
  it('formats SOS JSON embedded inside message without returning raw JSON braces', () => {
    const rawSos = JSON.stringify({
      type: 'SOS',
      emergencyType: 'MEDICAL',
      severity: 9,
      message: 'Unconscious patient at sector 2',
      latitude: 28.6139,
      longitude: 77.209,
    });
    const text = formatIncidentMessage(rawSos);
    expect(text).toContain('Unconscious patient at sector 2');
    expect(text).not.toContain('{');
    expect(text).not.toContain('"emergencyType"');
  });

  it('formats incident.status_changed, assignment.dispatched, LOCATION_SYNC, ACK, HEARTBEAT, and CHAT', () => {
    const statusEv = formatPayload(
      { from_status: 'ACTIVE', to_status: 'DISPATCHED', reason: 'Unit assigned' },
      'incident.status_changed'
    );
    expect(statusEv.summary).toContain('ACTIVE');
    expect(statusEv.summary).toContain('DISPATCHED');
    expect(statusEv.summary).not.toContain('{');

    const assignEv = formatPayload(
      { callsign: 'MED-4', status: 'EN_ROUTE', notes: 'Taking ridge trail' },
      'assignment.dispatched'
    );
    expect(assignEv.summary).toContain('MED-4');
    expect(assignEv.summary).toContain('EN_ROUTE');

    const locEv = formatPayload(
      { type: 'LOCATION_SYNC', latitude: 12.9716, longitude: 77.5946 },
      'LOCATION_SYNC'
    );
    expect(locEv.summary).toContain('12.9716');

    const ackEv = formatPayload(
      { type: 'ACK', ackMessageId: 'msg-88881111', status: 'ACKNOWLEDGED' }
    );
    expect(ackEv.summary.toLowerCase()).toContain('acknowledg');

    const hbEv = formatPayload({ battery: 81, neighbors: ['a', 'b', 'c'] });
    expect(hbEv.summary).toContain('81%');
    expect(hbEv.summary).toContain('3');

    const chatEv = formatPayload('Road cleared near checkpoint');
    expect(chatEv.summary).toBe('Road cleared near checkpoint');
  });

  it('never leaks raw JSON for unrecognized objects or malformed JSON strings', () => {
    const unknown = formatPayload('{"mysteryKey":"secretValue","nested":{"a":1}}');
    expect(unknown.isUnsupported).toBe(true);
    expect(unknown.summary).not.toContain('{');
    expect(unknown.summary).not.toContain('mysteryKey');
    expect(unknown.rawJson).toContain('mysteryKey');

    const malformed = formatPayload('{"type":"SOS","broken":');
    expect(malformed.isUnsupported).toBe(true);
    expect(malformed.summary).not.toContain('{');
  });

  it('orders events deterministically by occurred_at and stream_seq and groups by incident', () => {
    const events = [
      { stream_seq: 12, aggregate_id: 'inc-2', occurred_at: 200, event_type: 'sos.received', payload: { message: 'Second' } },
      { stream_seq: 10, aggregate_id: 'inc-1', occurred_at: 100, event_type: 'sos.received', payload: { message: 'First' } },
      { stream_seq: 11, aggregate_id: 'inc-1', occurred_at: 150, event_type: 'incident.status_changed', payload: { from_status: 'ACTIVE', to_status: 'DISPATCHED' } },
    ];
    const { ordered, groups } = groupAndSortEvents(events, { order: 'ASC' });
    expect(ordered.map((e) => e.stream_seq)).toEqual([10, 11, 12]);
    expect(groups.get('inc-1')).toHaveLength(2);
    expect(groups.get('inc-2')).toHaveLength(1);
  });
});
