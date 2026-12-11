import React from 'react';
import ReactDOM from 'react-dom/client';
import './i18n';
import App from './App';
import { loadRuntimeConfig } from './api';
import { registerServiceWorker } from './utils/swRegistration';

registerServiceWorker().catch(() => undefined);

const rootEl = document.getElementById('root');
if (rootEl) {
  loadRuntimeConfig().finally(() => {
    ReactDOM.createRoot(rootEl).render(
      <React.StrictMode>
        <App />
      </React.StrictMode>
    );
  });
}
