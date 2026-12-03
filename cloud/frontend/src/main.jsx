import React from 'react'
import ReactDOM from 'react-dom/client'
import App from './App.jsx'
import { loadRuntimeConfig } from './api'

loadRuntimeConfig().finally(() => {
  ReactDOM.createRoot(document.getElementById('root')).render(
    <React.StrictMode>
      <App />
    </React.StrictMode>,
  )
})
