import React from 'react';
import { AlertTriangle, RotateCcw } from 'lucide-react';
import { withTranslation, type WithTranslation } from 'react-i18next';

interface ErrorBoundaryOwnProps {
  scope?: string;
  children: React.ReactNode;
  onReset?: () => void;
}

type ErrorBoundaryProps = ErrorBoundaryOwnProps & WithTranslation;

interface ErrorBoundaryState {
  hasError: boolean;
  errorMessage: string;
}

class ErrorBoundaryInner extends React.Component<ErrorBoundaryProps, ErrorBoundaryState> {
  constructor(props: ErrorBoundaryProps) {
    super(props);
    this.state = { hasError: false, errorMessage: '' };
  }

  static getDerivedStateFromError(error: Error): ErrorBoundaryState {
    return {
      hasError: true,
      errorMessage: error?.message || 'Unexpected rendering error',
    };
  }

  override componentDidCatch(_error: Error, _errorInfo: React.ErrorInfo): void {
    // Error details remain sanitized inside local fallback state
  }

  private handleReset = (): void => {
    this.setState({ hasError: false, errorMessage: '' });
    if (this.props.onReset) {
      this.props.onReset();
    }
  };

  override render(): React.ReactNode {
    if (!this.state.hasError) {
      return this.props.children;
    }

    const { t, scope = 'Console Panel' } = this.props;
    return (
      <div
        role="alert"
        data-testid="error-boundary-fallback"
        className="m-3 p-4 rounded border border-[var(--accent-sos)]/60 bg-[var(--bg-surface)] text-[var(--text-main)] flex flex-col gap-3"
      >
        <div className="flex items-center gap-2 text-sm font-bold font-mono text-[var(--accent-sos)]">
          <AlertTriangle className="w-4 h-4 shrink-0" aria-hidden="true" />
          <span>{t('resilience.boundary_title', { scope })}</span>
        </div>
        <p className="text-xs text-[var(--text-muted)] break-words">
          {this.state.errorMessage || t('resilience.boundary_desc')}
        </p>
        <div className="flex items-center gap-2 flex-wrap">
          <button
            type="button"
            data-testid="error-boundary-retry"
            onClick={this.handleReset}
            className="min-h-[40px] px-3 py-1.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:border-[var(--accent-cyan)] text-xs font-mono font-bold uppercase tracking-wider inline-flex items-center gap-1.5"
          >
            <RotateCcw className="w-3.5 h-3.5" aria-hidden="true" />
            <span>{t('resilience.retry_panel')}</span>
          </button>
          <button
            type="button"
            onClick={() => typeof window !== 'undefined' && window.location.reload()}
            className="min-h-[40px] px-3 py-1.5 rounded border border-[var(--border-tactical)] bg-transparent text-xs font-mono uppercase tracking-wider text-[var(--text-muted)] hover:text-[var(--text-main)]"
          >
            {t('resilience.reload_console')}
          </button>
        </div>
      </div>
    );
  }
}

const ErrorBoundary = withTranslation()(ErrorBoundaryInner);
export default ErrorBoundary;
