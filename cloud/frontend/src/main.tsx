import React from 'react';
import ReactDOM from 'react-dom/client';
import './i18n';
import App from './App.jsx';
import { loadRuntimeConfig } from './api';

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
