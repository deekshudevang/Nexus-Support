import React from 'react';

export default function PaneSkeleton({ rows = 4, label = 'Loading telemetry...' }) {
  return (
    <div
      role="status"
      aria-label={label}
      className="p-3 space-y-2.5 animate-pulse"
    >
      <span className="sr-only">{label}</span>
      {Array.from({ length: rows }).map((_, i) => (
        <div
          key={i}
          className="h-24 bg-[#111827] border border-[#334155] rounded p-3 flex flex-col justify-between"
        >
          <div className="flex justify-between">
            <div className="h-3 w-24 bg-[#1e293b] rounded" />
            <div className="h-3 w-12 bg-[#1e293b] rounded" />
          </div>
          <div className="h-3 w-3/4 bg-[#1e293b] rounded" />
          <div className="h-3 w-1/2 bg-[#1e293b] rounded" />
        </div>
      ))}
    </div>
  );
}
