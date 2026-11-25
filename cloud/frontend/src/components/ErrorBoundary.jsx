import React from 'react';
import { AlertTriangle, RefreshCw } from 'lucide-react';

export default class ErrorBoundary extends React.Component {
  constructor(props) {
    super(props);
    this.state = { hasError: false, errorMessage: '' };
  }

  static getDerivedStateFromError(error) {
    return { hasError: true, errorMessage: error?.message || 'Unexpected rendering error' };
  }

  render() {
    if (this.state.hasError) {
      return (
        <div
          role="alert"
          className="flex flex-col items-center justify-center p-6 m-2 bg-[#111827] border border-[#dc2626] rounded text-center text-xs"
        >
          <AlertTriangle className="w-6 h-6 text-[#f87171] mb-2" />
          <p className="font-bold text-[#f8fafc] uppercase mb-1">
            {this.props.paneTitle || 'Pane'} Unavailable
          </p>
          <p className="text-[#94a3b8] mb-3 max-w-xs">{this.state.errorMessage}</p>
          <button
            type="button"
            onClick={() => this.setState({ hasError: false, errorMessage: '' })}
            className="min-h-[44px] px-4 py-2 bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded font-semibold flex items-center gap-1.5"
          >
            <RefreshCw className="w-3.5 h-3.5" />
            <span>Retry Pane</span>
          </button>
        </div>
      );
    }
    return this.props.children;
  }
}
